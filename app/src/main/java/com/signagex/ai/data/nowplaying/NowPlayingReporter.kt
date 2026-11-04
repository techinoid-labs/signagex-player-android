package com.signagex.ai.data.nowplaying

import android.util.Log
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Publishes [NowPlaying] straight to MQTT (never through the log queue, which batches) every
 * time what is on screen changes:
 *  - [layoutShown] when PlayerActivity puts a layout up (loop campaign, interactivity, on-demand);
 *  - [itemShown] when the layout's main zone moves to one of its items;
 *  - [screenShown] for the no-content and off-hours screens.
 *
 * Not retained: the CMS keeps its own playback message retained on this topic and a retained
 * report would replace it (see ContentProofOfPlayPublisher). The CMS asks for the current state
 * with `request_now_playing` instead, and the backend stores the last report.
 */
@Singleton
class NowPlayingReporter @Inject constructor(
    private val mqtt: MqttClientHelper,
    private val prefs: SharedPrefsHelper,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val throttle = NowPlaying.Throttle()

    @Volatile private var layout: Layout? = null
    @Volatile private var current: NowPlaying.State? = null
    private var pendingLayoutJob: Job? = null

    private data class Layout(
        val key: String,
        val name: String?,
        val reason: String,
        val durationS: Int?,
        val zoneCount: Int,
    )

    /**
     * A layout went on screen. When its main zone will report its first item in a moment
     * ([mainZoneReports]), the layout itself is only published if that does not happen soon,
     * so the CMS gets one message per change rather than two.
     */
    @Synchronized
    fun layoutShown(campaign: Campaign, reason: String, mainZoneReports: Boolean) {
        val key = NowPlaying.keyFor(campaign.campaign_id, campaign.playback_type)
        val l = Layout(
            key = key,
            name = campaign.campaign_name,
            reason = reason,
            durationS = campaign.campaign_settings?.duration?.toIntOrNull()?.takeIf { it > 0 },
            zoneCount = campaign.zones.size,
        )
        layout = l
        val first = campaign.zones.firstOrNull()?.mediaItems?.firstOrNull()
        val state = NowPlaying.State(
            key = key,
            name = l.name,
            reason = reason,
            mediaUrl = first?.urlOrNull(),
            mediaType = first?.typeOrNull(),
            startedAt = System.currentTimeMillis(),
            durationS = l.durationS,
            zoneCount = l.zoneCount,
        )
        current = state
        pendingLayoutJob?.cancel()
        if (!mainZoneReports) {
            send(state)
            return
        }
        pendingLayoutJob = scope.launch {
            delay(LAYOUT_FALLBACK_MS)
            if (current === state) send(state)
        }
    }

    /** The layout's main zone started [item], the [index]th of its media items. */
    @Synchronized
    fun itemShown(layoutCampaignId: String?, index: Int, item: MediaItem, durationS: Int?) {
        val l = layout ?: return
        // A zone of a layout already replaced finishing late must not overwrite the new one.
        val id = layoutCampaignId.orEmpty()
        if (id.isNotEmpty() && l.key != id && l.key != NowPlaying.INTERACTIVITY_PREFIX + id) return
        pendingLayoutJob?.cancel()
        val state = NowPlaying.State(
            key = l.key,
            name = l.name,
            reason = l.reason,
            childIndex = index,
            childId = item.item_id ?: (item.id as String?),
            childName = null,
            mediaUrl = item.urlOrNull(),
            mediaType = item.typeOrNull(),
            startedAt = System.currentTimeMillis(),
            durationS = durationS ?: l.durationS,
            zoneCount = l.zoneCount,
        )
        current = state
        send(state)
    }

    /** A full-screen state with no content: off hours, nothing to play. */
    @Synchronized
    fun screenShown(key: String, reason: String) {
        pendingLayoutJob?.cancel()
        layout = null
        val state = NowPlaying.State(key = key, name = null, reason = reason, startedAt = System.currentTimeMillis())
        current = state
        send(state)
    }

    /** `request_now_playing` from the CMS: the current state again, unthrottled. */
    fun republish() {
        current?.let { send(it, force = true) }
    }

    private fun send(state: NowPlaying.State, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && !throttle.shouldSend(state.key, state.childIndex, now)) return
        val topic = prefs.getString(PREF_DEVICE_CODE)
        if (topic.isNullOrEmpty()) return
        // Main thread: the Paho Android client's service binding is not safe to call
        // from IO threads (publishes there failed intermittently on the device).
        scope.launch(Dispatchers.Main) {
            try {
                val payload = NowPlaying.build(state, System.currentTimeMillis()).toString()
                mqtt.publish(topic, payload, retained = false)
                Log.i(TAG, "now_playing: ${state.key} child=${state.childIndex}")
            } catch (e: Exception) {
                Log.w(TAG, "now_playing publish failed: ${e.message}")
            }
        }
    }

    // Gson leaves "non-null" fields null when the payload omits them.
    private fun MediaItem.urlOrNull(): String? = (mediaUrl as String?)?.takeIf { it.isNotBlank() }
    private fun MediaItem.typeOrNull(): String? = (mediaType as String?)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    companion object {
        private const val TAG = "NowPlayingReporter"
        /** How long a layout waits for its main zone's first item before reporting itself. */
        private const val LAYOUT_FALLBACK_MS = 1_500L
    }
}
