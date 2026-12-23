package com.signagex.ai.data.pop

import com.google.gson.annotations.SerializedName

/**
 * One `contents[]` entry of a `content_proof_of_play` message, exactly as it goes on the wire
 * (docs/PLAYER_PROOF_OF_PLAY_CONTRACT.md §4, PLAYER_PROOF_OF_PLAY_V2.md §2).
 *
 * Only fields the CMS declares may appear here: REST validation rejects the whole request on an
 * unknown property, which is why the old `item_id` / `duration_seconds` duplicates are gone
 * (`content_id` already IS the item_id). Null fields are left out by Gson.
 *
 * Ad-slot content is excluded — ad-slot PoP is handled separately
 * by [com.signagex.ai.adslot.pop.ProofOfPlayRepository].
 */
data class ContentPlayReport(
    @SerializedName("content_id") val contentId: String,
    @SerializedName("play_count") val playCount: Int,
    /** ISO-8601 UTC of the LAST play in this entry. */
    @SerializedName("played_at") val playedAt: String,
    @SerializedName("playback_time") val playbackTime: Int,
    @SerializedName("status") val status: String,
    @SerializedName("playback_reason") val playbackReason: String,
    @SerializedName("client_event_id") val clientEventId: String,
    @SerializedName("user_touched") val userTouched: Boolean? = null,
    @SerializedName("campaign_id") val campaignId: String? = null,
    @SerializedName("zone_id") val zoneId: Int? = null,
    @SerializedName("zone_name") val zoneName: String? = null,
    /** Contract v3: `web_app` for web apps and Photo Walls; left out for library media. */
    @SerializedName("entity_type") val entityType: String? = null,
    /** Contract v3: the playlist the item played from (a playlist in a campaign zone). */
    @SerializedName("source_playlist_id") val sourcePlaylistId: String? = null,
    /** Partial plays only: how much of the turn (or 300 s slice) was on screen, 1-99. */
    @SerializedName("completion_percent") val completionPercent: Int? = null,
    /** Failed plays only: why the item could not be shown. */
    @SerializedName("error_message") val errorMessage: String? = null,
) {
    companion object {
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"

        /** Cut short (layout change, schedule, app hidden) or ended early by a web app. */
        const val STATUS_PARTIAL = "partial"

        const val REASON_SCHEDULED = "scheduled"
        const val REASON_INTERACTIVITY = "interactivity"
        const val REASON_TRIGGER = "trigger"
        const val REASON_GEOFENCE = "geofence"
        const val REASON_FALLBACK = "fallback"
        const val REASON_ON_DEMAND = "on_demand"
        const val REASON_API = "api"

        private val CONTRACT_REASONS = setOf(
            REASON_SCHEDULED, REASON_INTERACTIVITY, REASON_TRIGGER, REASON_GEOFENCE,
            REASON_FALLBACK, REASON_ON_DEMAND, REASON_API,
        )

        /**
         * Maps any internal reason onto the set the CMS accepts. Interactivity activation sources
         * (`touch_region`, `key_press`, `queue`, …) are all `interactivity`; anything unknown is
         * normal loop playback, which is the contract's "when unsure" default.
         */
        fun normalizeReason(reason: String?): String {
            val r = reason?.trim()?.lowercase().orEmpty()
            if (r in CONTRACT_REASONS) return r
            return when (r) {
                "touch", "touch_region", "key_press", "queue", "create_interactivity" -> REASON_INTERACTIVITY
                "on-demand", "ondemand", "run_interactivity" -> REASON_ON_DEMAND
                else -> REASON_SCHEDULED
            }
        }
    }
}
