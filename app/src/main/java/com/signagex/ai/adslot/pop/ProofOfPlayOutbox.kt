package com.signagex.ai.adslot.pop

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where queued ad plays are kept between app runs. */
interface ProofOfPlayStore {
    fun load(): List<ProofOfPlayRequest>
    fun save(requests: List<ProofOfPlayRequest>)
}

/** What happened to one send. */
enum class SendOutcome {
    /** Stored by the CMS (or answered "ignored"/"duplicate"): done. */
    SENT,

    /** Refused for good (validation, unknown ad): retrying cannot fix it, drop it. */
    DROP,

    /** Network error, 5xx, 429, auth: keep it and try again later. */
    RETRY,
}

/**
 * The ad proof-of-play queue.
 *
 * Every play is written to the store BEFORE it is sent, so a crash, a reboot or a lost
 * network never loses it. One lock covers every read-modify-write of the store: the old
 * queue let two flushes (one per zone) read the same list and overwrite each other's
 * writes, which dropped plays, and it re-added a failed resend to the list it was about to
 * overwrite, which doubled them. Sends happen in order and stop at the first temporary
 * failure, so a dead network costs one timeout, not one per queued play.
 *
 * A resend of a play the CMS already stored is harmless: each play carries a
 * `client_event_id` and the CMS answers a repeat without storing it twice.
 *
 * Pure Kotlin (no Android types) so it can be unit tested.
 */
class ProofOfPlayOutbox(
    private val store: ProofOfPlayStore,
    private val maxPending: Int = MAX_PENDING,
) {
    private val lock = Mutex()

    suspend fun enqueue(request: ProofOfPlayRequest) = lock.withLock {
        val all = store.load() + request
        // Offline for days: keep the newest plays, drop the oldest.
        store.save(if (all.size > maxPending) all.takeLast(maxPending) else all)
    }

    /**
     * Sends the queued plays in order. Sent and dropped ones leave the queue; at the first
     * temporary failure the rest stay for the next try.
     *
     * @return how many plays are still queued
     */
    suspend fun drain(send: suspend (ProofOfPlayRequest) -> SendOutcome): Int = lock.withLock {
        val pending = store.load()
        if (pending.isEmpty()) return@withLock 0
        var stopAt = pending.size
        for ((i, request) in pending.withIndex()) {
            if (send(request) == SendOutcome.RETRY) {
                stopAt = i
                break
            }
        }
        val remaining = pending.subList(stopAt, pending.size).toList()
        store.save(remaining)
        remaining.size
    }

    suspend fun size(): Int = lock.withLock { store.load().size }

    companion object {
        const val MAX_PENDING = 5_000

        /** The CMS answers 2xx for stored, duplicate and ignored plays. */
        fun classify(httpCode: Int?): SendOutcome = when {
            httpCode == null -> SendOutcome.RETRY
            httpCode in 200..299 -> SendOutcome.SENT
            // Validation errors and missing records: the same body would fail forever.
            httpCode == 400 || httpCode == 404 || httpCode == 409 || httpCode == 410 ||
                httpCode == 413 || httpCode == 422 -> SendOutcome.DROP
            else -> SendOutcome.RETRY
        }
    }
}
