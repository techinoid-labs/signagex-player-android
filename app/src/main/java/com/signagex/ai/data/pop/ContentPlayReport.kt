package com.signagex.ai.data.pop

import com.google.gson.annotations.SerializedName

/**
 * Represents a single content play event for proof-of-play reporting.
 * Published via MQTT as part of the "content_proof_of_play" action.
 *
 * Ad-slot content is excluded — ad-slot PoP is handled separately
 * by [com.signagex.ai.adslot.pop.ProofOfPlayRepository].
 */
data class ContentPlayReport(
    @SerializedName("content_id") val contentId: String,
    @SerializedName("item_id") val itemId: String?,
    @SerializedName("play_count") val playCount: Int,
    @SerializedName("played_at") val playedAt: String,
    @SerializedName("duration_seconds") val durationSeconds: Int,
    @SerializedName("playback_time") val playbackTime: Int,
    @SerializedName("status") val status: String,
    @SerializedName("playback_reason") val playbackReason: String,
    @SerializedName("client_event_id") val clientEventId: String,
) {
    companion object {
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"

        /** Ended early on purpose by a web app (`stopThisItem` / `stopCurrentCampaign`). */
        const val STATUS_PARTIAL = "partial"
        const val REASON_SCHEDULED = "scheduled"
        const val REASON_INTERACTIVITY = "interactivity"
    }
}
