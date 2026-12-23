package com.signagex.ai.data.pop

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.signagex.ai.adslot.model.MEDIA_TYPE_AD_SLOT
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.utils.Utils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Content proof of play (docs/PLAYER_PROOF_OF_PLAY_CONTRACT.md + PLAYER_PROOF_OF_PLAY_V2.md).
 *
 * Plays are counted into a persistent queue ([ContentPopQueue]: one entry per content + UTC day
 * + status + reason) and delivered every [PUBLISH_INTERVAL_MS]:
 *  - **REST first** (`POST player/content-proof-of-play`). An entry leaves the queue only on a
 *    201 (or a permanent per-entry error / a 400 that retrying cannot fix).
 *  - On 5xx / network errors the batch stays queued, the next attempt backs off (30 s … 15 min),
 *    and the batch is also published over **MQTT as a fallback**. The CMS de-duplicates by
 *    `client_event_id`, so an entry that later also lands over REST is not counted twice.
 *    An entry stays queued until REST confirms it (contract v3 §4.4), at most 30 days.
 *  - Signed with the screen's key when it has one ([PopKeyStore]), unsigned v1 otherwise.
 *
 * Excludes ad-slot media — ad-slot PoP is handled by
 * [com.signagex.ai.adslot.pop.ProofOfPlayRepository] via HTTP API.
 */
@Singleton
class ContentProofOfPlayPublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mqttClientHelper: MqttClientHelper,
    private val sharedPrefsHelper: SharedPrefsHelper,
    private val popKeyStore: PopKeyStore,
) {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards [queue] and its persisted copy. Never held across network calls. */
    private val lock = Any()
    private var queue: ContentPopQueue? = null

    /** Consecutive REST failures; drives the backoff. Only touched by the publisher loop. */
    private var consecutiveFailures = 0

    init {
        startPeriodicPublisher()
    }

    /**
     * Reports a play that ended ([ending]): `completed` when it had its full time, `partial`
     * with `completion_percent` when it was cut short, nothing when it was on screen for less
     * than the minimum (contract v3 §4.1, D1). Silently skips ad-slot content.
     */
    fun reportEnded(tracker: ContentPlayTracker, ending: PlayRules.Ending, nowMs: Long = System.currentTimeMillis()) {
        if (isAdSlot(tracker)) return
        val elapsedMs = tracker.getElapsedMs(nowMs)
        when (val outcome = PlayRules.decide(ending, elapsedMs, tracker.expectedSeconds, tracker.isVideo, tracker.partial)) {
            PlayRules.Outcome.Completed -> recordPlay(tracker, ContentPlayReport.STATUS_COMPLETED, elapsedMs)
            is PlayRules.Outcome.Partial ->
                recordPlay(tracker, ContentPlayReport.STATUS_PARTIAL, elapsedMs, percent = outcome.percent)
            PlayRules.Outcome.Nothing ->
                Log.d(TAG, "${tracker.mediaItem.id} was on screen ${elapsedMs}ms — too short to be a play")
        }
    }

    /**
     * Reports a play that could not happen: the file is missing or broken, the decoder failed,
     * or this player has no renderer for it. Silently skips ad-slot content.
     */
    fun reportFailedPlay(tracker: ContentPlayTracker, errorMessage: String) {
        if (isAdSlot(tracker)) return
        recordPlay(
            tracker, ContentPlayReport.STATUS_FAILED, tracker.getElapsedMs(),
            errorMessage = errorMessage.take(MAX_ERROR_LENGTH),
        )
    }

    /**
     * Resets play counts. Kept for signature compatibility.
     */
    fun resetPlayCounts() {
        // No-op: the queue accumulates per content + UTC day + status + reason.
    }

    private fun isAdSlot(tracker: ContentPlayTracker): Boolean {
        return tracker.mediaItem.mediaType == MEDIA_TYPE_AD_SLOT
    }

    private fun recordPlay(
        tracker: ContentPlayTracker,
        status: String,
        elapsedMs: Long,
        percent: Int? = null,
        errorMessage: String? = null,
    ) {
        // Signage under a kiosk campaign is not seen by anyone: not a play.
        if (com.signagex.ai.data.kiosk.KioskCoverage.coveredDuring(tracker.startTimeMs)) {
            Log.d(TAG, "${tracker.mediaItem.id} was covered by a kiosk campaign — not reported")
            return
        }
        // Library media is reported by its `item_id` (contract §2); web apps and Photo Walls by
        // their instance id with `entity_type: web_app` (v3 §7). Anything else (text,
        // compositions) has no proof of play and would come back as "Content not found".
        val target = tracker.target
        if (target == null) {
            Log.d(TAG, "Nothing to report for ${tracker.mediaItem.id} (${tracker.mediaItem.mediaType})")
            return
        }
        val contentId = target.contentId
        val elapsed = (elapsedMs / 1000).toInt()
        val play = PlayRecord(
            contentId = contentId,
            playedAtMs = tracker.startTimeMs,
            playbackSeconds = elapsed,
            status = status,
            playbackReason = tracker.playbackReason,
            userTouched = tracker.wasTouched(),
            campaignId = tracker.campaignId?.takeIf { it.isNotBlank() },
            zoneId = tracker.zoneId,
            zoneName = tracker.zoneName,
            entityType = target.entityType,
            sourcePlaylistId = tracker.sourcePlaylistId,
            completionPercent = percent,
            errorMessage = errorMessage,
        )

        synchronized(lock) {
            val q = queueLocked()
            q.record(play) { UUID.randomUUID().toString() }
            persistLocked(q)
        }
        Log.d(
            TAG,
            "Recorded play locally: content_id=$contentId, entity=${target.entityType ?: "media"}, " +
                "status=$status, percent=$percent, reason=${play.playbackReason}, " +
                "touched=${play.userTouched}, elapsed=${elapsed}s, error=$errorMessage",
        )
    }

    // ---- persistence ---------------------------------------------------------------------

    private fun queueLocked(): ContentPopQueue {
        queue?.let { return it }
        val loaded = ContentPopQueue(loadPersisted() + migrateLegacy())
        queue = loaded
        return loaded
    }

    private fun loadPersisted(): List<PendingContentPlay> {
        val json = sharedPrefsHelper.getString(PREF_QUEUE)
        if (json.isNullOrBlank()) return emptyList()
        return try {
            gson.fromJson(json, Array<PendingContentPlay>::class.java)
                ?.filter { isUsable(it) }
                .orEmpty()
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing pending reports", e)
            emptyList()
        }
    }

    /** Gson ignores Kotlin nullability, so a damaged row can hold nulls in non-null fields. */
    @Suppress("SENSELESS_COMPARISON")
    private fun isUsable(e: PendingContentPlay): Boolean =
        e.contentId != null && e.clientEventId != null && e.utcDay != null &&
            e.status != null && e.playbackReason != null

    /**
     * The queue of earlier builds (`pop.pending.reports`). Those entries were merged across days
     * and may already have reached the CMS, so they keep their id and are sealed as they are.
     */
    private fun migrateLegacy(): List<PendingContentPlay> {
        val json = sharedPrefsHelper.getString(PREF_LEGACY_REPORTS)
        if (json.isNullOrBlank()) return emptyList()
        val migrated = try {
            gson.fromJson(json, Array<LegacyReport>::class.java).orEmpty().mapNotNull { old ->
                val contentId = old.contentId ?: return@mapNotNull null
                val id = old.clientEventId ?: return@mapNotNull null
                val playedAt = ContentPopQueue.parseIsoUtc(old.playedAt) ?: System.currentTimeMillis()
                PendingContentPlay(
                    contentId = contentId,
                    utcDay = ContentPopQueue.utcDay(playedAt),
                    status = old.status ?: ContentPlayReport.STATUS_COMPLETED,
                    playbackReason = ContentPlayReport.normalizeReason(old.playbackReason),
                    playCount = (old.playCount ?: 1).coerceAtLeast(1),
                    playbackTime = (old.playbackTime ?: 0).coerceAtLeast(0),
                    lastPlayedAtMs = playedAt,
                    clientEventId = id,
                    sealed = true,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error migrating legacy pending reports", e)
            emptyList()
        }
        sharedPrefsHelper.putString(PREF_LEGACY_REPORTS, "")
        if (migrated.isNotEmpty()) Log.i(TAG, "Migrated ${migrated.size} legacy PoP entries")
        return migrated
    }

    private fun persistLocked(q: ContentPopQueue) {
        sharedPrefsHelper.putString(PREF_QUEUE, gson.toJson(q.snapshot().toTypedArray()))
    }

    private inline fun <T> withQueue(block: (ContentPopQueue) -> T): T = synchronized(lock) {
        val q = queueLocked()
        val result = block(q)
        persistLocked(q)
        result
    }

    // ---- delivery ------------------------------------------------------------------------

    private fun startPeriodicPublisher() {
        scope.launch {
            var nextDelay = PUBLISH_INTERVAL_MS
            while (true) {
                delay(nextDelay)
                nextDelay = try {
                    publishPendingReports()
                } catch (e: Exception) {
                    Log.e(TAG, "Error in periodic publisher loop", e)
                    PUBLISH_INTERVAL_MS
                }
            }
        }
    }

    /** One delivery round. Returns how long to wait before the next one. */
    private suspend fun publishPendingReports(): Long {
        val playerCode = sharedPrefsHelper.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
        if (playerCode.isNullOrBlank()) {
            Log.w(TAG, "Cannot publish content PoP: player_code missing")
            return PUBLISH_INTERVAL_MS
        }

        val pruned = withQueue { it.prune(System.currentTimeMillis()) }
        if (pruned > 0) Log.i(TAG, "Dropped $pruned PoP entries older than 30 days")
        if (synchronized(lock) { queueLocked().isEmpty() }) {
            consecutiveFailures = 0
            return PUBLISH_INTERVAL_MS
        }

        // Offline: nothing can go anywhere. Not attempting also leaves open entries unsealed,
        // so a long outage keeps one entry per content + day instead of one per attempt.
        if (!Utils.isInternetAvailable(context)) {
            Log.d(TAG, "No network — PoP stays queued")
            return PUBLISH_INTERVAL_MS
        }

        repeat(MAX_BATCHES_PER_ROUND) { round ->
            if (round > 0) delay(BATCH_GAP_MS) // CMS rate limit: 3 requests/s per IP
            val batch = withQueue { it.takeBatch(MAX_BATCH_SIZE) }
            if (batch.isEmpty()) return PUBLISH_INTERVAL_MS

            val key = popKeyStore.ensureKey(playerCode)
            val reports = batch.map { it.toReport() }
            val ids = batch.map { it.clientEventId }
            val outcome = postRest(playerCode, reports, key, ids)

            when (outcome) {
                is PopRestOutcome.Processed -> {
                    consecutiveFailures = 0
                    withQueue { it.remove(outcome.doneIds) }
                    Log.i(
                        TAG,
                        "PoP REST: ${outcome.doneIds.size} entries confirmed, " +
                            "${outcome.retryIds.size} kept for retry (signed=${key != null})",
                    )
                    if (outcome.retryIds.isNotEmpty()) return PUBLISH_INTERVAL_MS
                }

                PopRestOutcome.Drop -> {
                    consecutiveFailures = 0
                    withQueue { it.remove(ids.toSet()) }
                    Log.e(TAG, "PoP REST rejected the batch (400) — dropped ${ids.size} entries")
                }

                PopRestOutcome.Unauthorized -> {
                    consecutiveFailures++
                    popKeyStore.onUnauthorized()
                    val wait = PopDeliveryPolicy.backoffMs(consecutiveFailures)
                    Log.w(TAG, "PoP REST 401 (signed=${key != null}) — kept ${ids.size} entries, retry in ${wait / 1000}s")
                    return wait
                }

                PopRestOutcome.Retry -> {
                    consecutiveFailures++
                    publishMqttFallback(playerCode, batch, key)
                    val wait = PopDeliveryPolicy.backoffMs(consecutiveFailures)
                    Log.w(TAG, "PoP REST unavailable — kept ${ids.size} entries, retry in ${wait / 1000}s")
                    return wait
                }
            }
        }
        return PUBLISH_INTERVAL_MS
    }

    private fun postRest(
        playerCode: String,
        reports: List<ContentPlayReport>,
        key: String?,
        ids: List<String>,
    ): PopRestOutcome {
        val body = PopEnvelope.restBody(playerCode, reports, key, nowSeconds())
        return try {
            val response = Repository.apiService
                .reportContentProofOfPlay(body.toRequestBody(JSON))
                .execute()
            val text = if (response.isSuccessful) response.body()?.string() else response.errorBody()?.string()
            if (!response.isSuccessful) {
                Log.w(TAG, "PoP REST HTTP ${response.code()}: ${text?.take(300)}")
            }
            PopDeliveryPolicy.classify(response.code(), text, ids)
        } catch (e: Exception) {
            Log.w(TAG, "PoP REST error: ${e.message}")
            PopRestOutcome.Retry
        }
    }

    /**
     * Fallback only. QoS 1, **retain = false**: a retained PoP message would replace the CMS's
     * retained playback message on this topic (contract §1.6). Entries stay queued for REST.
     */
    private fun publishMqttFallback(playerCode: String, batch: List<PendingContentPlay>, key: String?) {
        if (!mqttClientHelper.isConnected()) return
        val due = synchronized(lock) { queueLocked().dueForMqtt(batch, System.currentTimeMillis()) }
        if (due.isEmpty()) return
        val payload = PopEnvelope.mqttMessage(playerCode, due.map { it.toReport() }, key, nowSeconds())
        val ids = due.mapTo(HashSet()) { it.clientEventId }
        mqttClientHelper.publish(
            playerCode, payload,
            onSuccess = {
                scope.launch {
                    withQueue { it.markMqttSent(ids, System.currentTimeMillis()) }
                    Log.i(TAG, "PoP MQTT fallback published ${ids.size} entries (kept for REST)")
                }
            },
            onFailed = {
                Log.e(TAG, "PoP MQTT fallback publish failed; entries stay queued")
            },
            retained = false,
        )
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    /** Shape of the queue written by builds before PoP v2. */
    private data class LegacyReport(
        @SerializedName("content_id") val contentId: String?,
        @SerializedName("play_count") val playCount: Int?,
        @SerializedName("played_at") val playedAt: String?,
        @SerializedName("playback_time") val playbackTime: Int?,
        @SerializedName("status") val status: String?,
        @SerializedName("playback_reason") val playbackReason: String?,
        @SerializedName("client_event_id") val clientEventId: String?,
    )

    companion object {
        private const val TAG = "ContentPoP"
        private const val PREF_QUEUE = "pop.pending.v2"
        private const val PREF_LEGACY_REPORTS = "pop.pending.reports"
        private const val PUBLISH_INTERVAL_MS = 120000L // 2 minutes
        private const val MAX_BATCH_SIZE = 200
        private const val MAX_BATCHES_PER_ROUND = 10
        private const val BATCH_GAP_MS = 500L
        private const val MAX_ERROR_LENGTH = 200
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
