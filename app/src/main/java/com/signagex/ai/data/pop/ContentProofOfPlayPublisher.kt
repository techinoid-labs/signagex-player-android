package com.signagex.ai.data.pop

import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.adslot.model.MEDIA_TYPE_AD_SLOT
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Publishes content proof-of-play reports via MQTT.
 *
 * Excludes ad-slot media — ad-slot PoP is handled by
 * [com.signagex.ai.adslot.pop.ProofOfPlayRepository] via HTTP API.
 *
 * Reports are published to the player's MQTT topic with
 * action = "content_proof_of_play".
 */
@Singleton
class ContentProofOfPlayPublisher @Inject constructor(
    private val mqttClientHelper: MqttClientHelper,
    private val sharedPrefsHelper: SharedPrefsHelper,
) {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    init {
        startPeriodicPublisher()
    }

    /**
     * Reports a completed content play.
     * Silently skips ad-slot content.
     */
    fun reportCompletedPlay(tracker: ContentPlayTracker) {
        if (isAdSlot(tracker)) return
        recordPlay(tracker, ContentPlayReport.STATUS_COMPLETED)
    }

    /**
     * Reports a content play a web app cut short (`status: "partial"`).
     * Silently skips ad-slot content.
     */
    fun reportPartialPlay(tracker: ContentPlayTracker) {
        if (isAdSlot(tracker)) return
        recordPlay(tracker, ContentPlayReport.STATUS_PARTIAL)
    }

    /**
     * Reports a failed content play.
     * Silently skips ad-slot content.
     */
    fun reportFailedPlay(tracker: ContentPlayTracker) {
        if (isAdSlot(tracker)) return
        recordPlay(tracker, ContentPlayReport.STATUS_FAILED)
    }

    /**
     * Resets play counts. Kept for signature compatibility.
     */
    fun resetPlayCounts() {
        // No-op: SharedPreferences handles accumulation dynamically per content_id
    }

    private fun isAdSlot(tracker: ContentPlayTracker): Boolean {
        return tracker.mediaItem.mediaType == MEDIA_TYPE_AD_SLOT
    }

    private fun recordPlay(tracker: ContentPlayTracker, status: String) {
        val contentId = tracker.mediaItem.item_id ?: tracker.mediaItem.id
        val itemId = tracker.mediaItem.item_id
        val elapsed = tracker.getElapsedSeconds()

        synchronized(lock) {
            val pending = getPendingReports().toMutableList()
            val existingIndex = pending.indexOfFirst { it.contentId == contentId && it.status == status }

            if (existingIndex != -1) {
                val existing = pending[existingIndex]
                pending[existingIndex] = existing.copy(
                    playCount = existing.playCount + 1,
                    durationSeconds = existing.durationSeconds + elapsed,
                    playbackTime = existing.playbackTime + elapsed
                )
            } else {
                pending.add(
                    ContentPlayReport(
                        contentId = contentId,
                        itemId = itemId,
                        playCount = 1,
                        playedAt = tracker.getPlayedAtIso(),
                        durationSeconds = elapsed,
                        playbackTime = elapsed,
                        status = status,
                        playbackReason = tracker.playbackReason,
                        clientEventId = UUID.randomUUID().toString(),
                    )
                )
            }
            savePendingReports(pending)
        }
        Log.d(TAG, "Recorded play locally: content_id=$contentId, status=$status, elapsed=${elapsed}s")
    }

    private fun getPendingReports(): List<ContentPlayReport> = synchronized(lock) {
        val json = sharedPrefsHelper.getString(PREF_PENDING_REPORTS)
        if (json.isNullOrBlank()) return emptyList()
        return try {
            gson.fromJson(json, Array<ContentPlayReport>::class.java).toList()
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing pending reports", e)
            emptyList()
        }
    }

    private fun savePendingReports(reports: List<ContentPlayReport>) = synchronized(lock) {
        val json = gson.toJson(reports.toTypedArray())
        sharedPrefsHelper.putString(PREF_PENDING_REPORTS, json)
    }

    private fun startPeriodicPublisher() {
        scope.launch {
            while (true) {
                delay(PUBLISH_INTERVAL_MS)
                try {
                    publishPendingReports()
                } catch (e: Exception) {
                    Log.e(TAG, "Error in periodic publisher loop", e)
                }
            }
        }
    }

    private fun publishPendingReports() {
        val topic = sharedPrefsHelper.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
        if (topic.isNullOrBlank()) {
            Log.w(TAG, "Cannot publish content PoP: player_code missing")
            return
        }

        if (!mqttClientHelper.isConnected()) {
            Log.d(TAG, "MQTT not connected. Skipping periodic publish.")
            return
        }

        val pending = getPendingReports()
        if (pending.isEmpty()) return

        Log.d(TAG, "Periodic publish: sending ${pending.size} pending reports")
        val payload = buildPayload(pending)
        Log.d(TAG, "publishPendingReports payload $payload")

        mqttClientHelper.publish(topic, payload,
            onSuccess = {
                scope.launch {
                    val sentIds = pending.map { it.clientEventId }.toSet()
                    updatePendingAfterSuccess(sentIds)
                    Log.i(TAG, "Successfully published ${pending.size} PoP reports")
                }
            },
            onFailed = {
                Log.e(TAG, "Failed to publish PoP reports via MQTT. Retaining in pending queue.")
            }
        )
    }

    private fun updatePendingAfterSuccess(sentIds: Set<String>) = synchronized(lock) {
        val current = getPendingReports().toMutableList()
        current.removeAll { it.clientEventId in sentIds }
        savePendingReports(current)
    }

    private fun buildPayload(reports: List<ContentPlayReport>): String {
        val envelope = mapOf(
            "action" to "content_proof_of_play",
            "sender" to "android",
            "contents" to reports,
        )
        return gson.toJson(envelope)
    }

    companion object {
        private const val TAG = "ContentPoP"
        private const val PREF_PENDING_REPORTS = "pop.pending.reports"
        private const val PUBLISH_INTERVAL_MS = 120000L // 2 minutes
    }
}
