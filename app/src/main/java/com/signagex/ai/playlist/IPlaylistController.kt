package com.signagex.ai.playlist

import com.signagex.ai.domain.model.common.MediaItem

interface IPlaylistController {
    fun nextMedia()

    /**
     * The item on screen could not be shown ([errorMessage]: missing or broken file, decoder
     * error). Zones report it as a failed play with the reason; others treat it as [nextMedia].
     * [media] is the item that failed; a zone ignores it when another item is on screen by now.
     */
    fun mediaFailed(errorMessage: String, media: MediaItem? = null) {
        nextMedia()
    }

    /**
     * A web app asked to end the item it is playing as (`signage.stopThisItem`): [delayMs]
     * from now, or at the item's normal end if that comes first.
     */
    fun stopCurrentItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean) {}

    /** A web app asked to end the whole campaign now (`signage.stopCurrentCampaign`). */
    fun stopCurrentCampaign() {}
}
