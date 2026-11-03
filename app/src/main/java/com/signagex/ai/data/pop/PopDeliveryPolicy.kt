package com.signagex.ai.data.pop

import com.google.gson.Gson
import com.google.gson.JsonObject

/** What to do with a batch after `POST /player/content-proof-of-play` answered. */
sealed class PopRestOutcome {
    /** The CMS processed the batch: drop [doneIds]; [retryIds] hit a temporary error. */
    data class Processed(val doneIds: Set<String>, val retryIds: Set<String>) : PopRestOutcome()

    /** A 400 that retrying cannot fix (validation, unknown player). Drop and log. */
    data object Drop : PopRestOutcome()

    /** 401 (`bad_signature`, `signature_required`, `stale_signature`): keep, re-check the key. */
    data object Unauthorized : PopRestOutcome()

    /** 5xx, 429, network error, anything unexpected: keep and back off. */
    data object Retry : PopRestOutcome()
}

/**
 * The delivery rules of contract §7 and v2 §2, kept free of Android/Retrofit for tests.
 */
object PopDeliveryPolicy {
    const val FIRST_BACKOFF_MS = 30_000L
    const val MAX_BACKOFF_MS = 15 * 60_000L

    /** 30 s, 1 m, 2 m, 4 m, 8 m, then 15 m for every further consecutive failure. */
    fun backoffMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return 0L
        val shift = (consecutiveFailures - 1).coerceAtMost(10)
        return (FIRST_BACKOFF_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
    }

    /**
     * @param sentIds the batch's `client_event_id`s in the order they were sent; the CMS returns
     *        one result per entry in the same order (every entry has its own id, so none merge).
     */
    fun classify(httpCode: Int?, body: String?, sentIds: List<String>): PopRestOutcome {
        if (httpCode == null) return PopRestOutcome.Retry
        return when {
            httpCode in 200..299 ->
                perEntry(body, sentIds) ?: PopRestOutcome.Processed(sentIds.toSet(), emptySet())
            httpCode == 400 -> perEntry(body, sentIds) ?: PopRestOutcome.Drop
            httpCode == 401 -> PopRestOutcome.Unauthorized
            else -> PopRestOutcome.Retry
        }
    }

    /** Null when the body has no usable `results[]`. */
    private fun perEntry(body: String?, sentIds: List<String>): PopRestOutcome.Processed? {
        val results = try {
            Gson().fromJson(body, JsonObject::class.java)?.getAsJsonArray("results")
        } catch (_: Exception) {
            null
        } ?: return null
        if (results.size() != sentIds.size) return null

        val done = HashSet<String>()
        val retry = HashSet<String>()
        sentIds.forEachIndexed { i, id ->
            val result = results[i]
            val error = if (result != null && result.isJsonObject) {
                result.asJsonObject.get("error")?.takeIf { !it.isJsonNull }?.asString
            } else null
            if (error == null || isPermanentError(error)) done += id else retry += id
        }
        return PopRestOutcome.Processed(done, retry)
    }

    /** Per-entry errors that a retry cannot fix (contract §7): drop the entry. */
    fun isPermanentError(error: String): Boolean {
        val e = error.lowercase()
        return e.startsWith("content not found") || e.contains("content_id is required")
    }
}
