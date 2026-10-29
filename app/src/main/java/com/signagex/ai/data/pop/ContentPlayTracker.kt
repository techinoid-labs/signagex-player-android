package com.signagex.ai.data.pop

import com.signagex.ai.domain.model.common.MediaItem
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Tracks the start/end of a single content play to compute duration and playback time.
 * One instance per play — create when content starts, finalize when content ends.
 */
class ContentPlayTracker(
    val mediaItem: MediaItem,
    val playbackReason: String = ContentPlayReport.REASON_SCHEDULED,
) {
    val startTimeMs: Long = System.currentTimeMillis()

    /** Set when a web app ended this play early and asked for it to be reported as partial. */
    var partial: Boolean = false

    /**
     * Returns the wall-clock seconds this content was displayed.
     */
    fun getElapsedSeconds(): Int {
        return ((System.currentTimeMillis() - startTimeMs) / 1000).toInt()
    }

    /**
     * Returns the configured duration from media settings, or the elapsed time as fallback.
     */
    fun getConfiguredDurationSeconds(): Int {
        return mediaItem.settings?.duration ?: getElapsedSeconds()
    }

    /**
     * Returns the ISO 8601 UTC timestamp of when this play started.
     */
    fun getPlayedAtIso(): String {
        return ISO_UTC_FORMAT.format(startTimeMs)
    }

    companion object {
        private val ISO_UTC_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }
}
