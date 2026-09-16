package com.signagex.ai.adslot.playback

import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.domain.model.common.MediaItem
import java.io.Serializable

data class ResolvedAdPlay(
    val originalMediaId: String,
    val slot: AdSlotPayload,
    val resolvedMedia: MediaItem,
    val zoneId: Int,
    val zoneName: String,
    val layoutCampaignId: String?,
    val daypart: String,
    val durationSeconds: Int,
) : Serializable

sealed class AdSlotPlayDecision {
    data object NotAdSlot : AdSlotPlayDecision()

    /**
     * SGX-054: [reason] is required.
     *
     * A skipped ad slot leaves its zone blank, so "why" is the only thing anyone debugging a
     * black zone actually needs — and it used to be absent: ZoneFragment logged a bare
     * "ad slot skipped" and the real cause sat under a different tag, which cost a full
     * on-device investigation to pin down.
     */
    data class Skipped(val reason: String) : AdSlotPlayDecision()

    data class Allowed(val play: ResolvedAdPlay) : AdSlotPlayDecision()
}

/** Why an ad slot did not play. Kept short — these go into logcat and player logs. */
object AdSlotSkipReason {
    const val MISSING_PAYLOAD = "missing_ad_slot_payload"
    const val OUT_OF_SCHEDULE = "out_of_schedule"

    /** The slot is scheduled to play but carries no media — the zone stays empty. */
    const val NO_PLAYABLE_ITEM = "no_playable_item"
}
