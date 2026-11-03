package com.signagex.ai.data.pop

import com.signagex.ai.domain.model.common.MediaItem

/**
 * Tracks the start/end of a single content play to compute duration and playback time.
 * One instance per play — create when content starts, finalize when content ends.
 *
 * @param playbackReason any internal reason; mapped onto the contract set when queued.
 * @param campaignId the published campaign / playlist / `content_<id>` the item came from, when
 *        known. Null for interactivity content (its id is an interactivity, not a campaign).
 * @param zoneId the payload zone's numeric `id`.
 */
class ContentPlayTracker(
    val mediaItem: MediaItem,
    val playbackReason: String = ContentPlayReport.REASON_SCHEDULED,
    val campaignId: String? = null,
    val zoneId: Int? = null,
    val zoneName: String? = null,
) {
    val startTimeMs: Long = System.currentTimeMillis()

    /** Set when a web app ended this play early and asked for it to be reported as partial. */
    var partial: Boolean = false

    /**
     * Returns the wall-clock seconds this content was displayed.
     */
    fun getElapsedSeconds(): Int {
        return ((System.currentTimeMillis() - startTimeMs) / 1000).toInt().coerceAtLeast(0)
    }

    /**
     * Returns the configured duration from media settings, or the elapsed time as fallback.
     */
    fun getConfiguredDurationSeconds(): Int {
        return mediaItem.settings?.duration ?: getElapsedSeconds()
    }

    /** True when someone touched the screen while this item was up. */
    fun wasTouched(): Boolean = UserInteractionMonitor.interactedSince(startTimeMs)

    /**
     * Returns the ISO 8601 UTC timestamp of when this play started.
     */
    fun getPlayedAtIso(): String = ContentPopQueue.isoUtc(startTimeMs)
}
