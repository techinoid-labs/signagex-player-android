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
 * @param expectedSeconds the length of one play: the item's turn in its zone, or one showing
 *        of an item alone in its zone; null when it is alone and stays until the layout changes
 *        (decision D1: reported in 300 s slices). See [PlayRules.singleItemTiming].
 */
class ContentPlayTracker(
    val mediaItem: MediaItem,
    val playbackReason: String = ContentPlayReport.REASON_SCHEDULED,
    val campaignId: String? = null,
    val zoneId: Int? = null,
    val zoneName: String? = null,
    val expectedSeconds: Int? = null,
    val startTimeMs: Long = System.currentTimeMillis(),
) {
    /** Set when a web app ended this play early and asked for it to be reported as partial. */
    var partial: Boolean = false

    /** What this play is reported as; null when the item has no proof of play. */
    val target: PopTarget? = PopTarget.resolve(
        mediaType = mediaItem.mediaType,
        mediaUrl = mediaItem.mediaUrl,
        itemId = mediaItem.item_id,
        campaignId = campaignId,
    )

    val isVideo: Boolean get() = PlayRules.isVideoType(mediaItem.mediaType)

    /** The playlist the item played from, when the CMS said so (contract v3). */
    val sourcePlaylistId: String? get() = mediaItem.source_playlist_id?.trim()?.takeIf { it.isNotEmpty() }

    fun getElapsedMs(nowMs: Long = System.currentTimeMillis()): Long =
        (nowMs - startTimeMs).coerceAtLeast(0)

    /**
     * Returns the wall-clock seconds this content was displayed.
     */
    fun getElapsedSeconds(): Int = (getElapsedMs() / 1000).toInt()

    /** True when someone touched the screen while this item was up. */
    fun wasTouched(): Boolean = UserInteractionMonitor.interactedSince(startTimeMs)

    /**
     * Returns the ISO 8601 UTC timestamp of when this play started.
     */
    fun getPlayedAtIso(): String = ContentPopQueue.isoUtc(startTimeMs)

    /** The next showing (or 300 s slice) of the same item still on screen, starting [nowMs]. */
    fun nextSlice(nowMs: Long = System.currentTimeMillis()): ContentPlayTracker = ContentPlayTracker(
        mediaItem = mediaItem,
        playbackReason = playbackReason,
        campaignId = campaignId,
        zoneId = zoneId,
        zoneName = zoneName,
        expectedSeconds = expectedSeconds,
        startTimeMs = nowMs,
    )
}
