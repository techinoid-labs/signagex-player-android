package com.signagex.ai.playlist

import com.signagex.ai.domain.model.common.MediaItem

/**
 * Items paused in the CMS playlist editor (`settings.is_paused`) do not play (P16). The backend
 * normally leaves them out; this covers payloads that still carry them. If every item of a
 * zone is paused the list is kept as it is (the backend pauses the whole playlist in that
 * case), so a zone never goes blank because of this filter. Same rule as the Windows player.
 */
object PausedItems {

    fun isPaused(item: MediaItem): Boolean = item.settings?.is_paused == true

    /** True when [items] has something to play once paused items are skipped. */
    fun anyPlaying(items: List<MediaItem>): Boolean = items.any { !isPaused(it) }

    /** Skip [item]? Only when the zone has an item that is not paused. */
    fun skip(item: MediaItem, zoneHasPlaying: Boolean): Boolean = zoneHasPlaying && isPaused(item)

    /** How many items take turns in the zone (all of them when every one is paused). */
    fun playingCount(items: List<MediaItem>): Int =
        items.count { !isPaused(it) }.takeIf { it > 0 } ?: items.size
}
