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
    data object Skipped : AdSlotPlayDecision()
    data class Allowed(val play: ResolvedAdPlay) : AdSlotPlayDecision()
}
