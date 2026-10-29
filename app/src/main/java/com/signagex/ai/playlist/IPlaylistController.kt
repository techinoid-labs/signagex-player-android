package com.signagex.ai.playlist

interface IPlaylistController {
    fun nextMedia()

    /**
     * A web app asked to end the item it is playing as (`signage.stopThisItem`): [delayMs]
     * from now, or at the item's normal end if that comes first.
     */
    fun stopCurrentItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean) {}

    /** A web app asked to end the whole campaign now (`signage.stopCurrentCampaign`). */
    fun stopCurrentCampaign() {}
}
