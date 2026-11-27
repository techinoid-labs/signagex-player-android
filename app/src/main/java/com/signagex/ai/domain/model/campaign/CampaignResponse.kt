package com.signagex.ai.domain.model.campaign

import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.domain.model.common.Period
import java.io.Serializable

data class CampaignResponse(
    val action: String,
    val sender: String,
    val data: CampaignData,
) : Serializable

data class CampaignData(
    val success: Boolean,
    val message: String,
    val playerCampaigns: List<Campaign>,
) : Serializable

data class Campaign(
    val playback_type: String,
    val campaign_id: String,
    val campaign_name: String,
    val resolution: Resolution,
    val campaign_schedule: CampaignSchedule,
    val campaign_settings: CampaignSettings,
    val zones: List<CampaignZone>,
    val is_paused: Boolean,

    /**
     * SGX-056: the tags the CMS has on THIS player, echoed onto every campaign so the player
     * can answer its own `player_tag` restrictions. Gson used to drop it — the field simply
     * was not declared — which left [RestrictionEngine] with nothing to compare against.
     */
    val player_tags: List<String>? = null,

    /** The campaign's own tags, for `playbackInfo().campaign.tags` in web apps. */
    val campaign_tags: List<String>? = null,

    /**
     * How it was published ("How to play it"): `loop` (default, the normal rotation) or
     * `on_demand` — downloaded, but played only when the CMS fires it (play_on_demand).
     */
    val play_mode: String? = null,

    /**
     * The layout's real canvas: the space [zones] are stored in. [resolution] is the older value
     * and is landscape-shaped for every preset layout, portrait ones included. See ZoneCanvas.
     */
    val canvas: Resolution? = null,

    ) : Serializable {
    val isOnDemand: Boolean get() = play_mode.equals("on_demand", ignoreCase = true)
}

data class Resolution(
    val width: Int,
    val height: Int,
) : Serializable

data class CampaignSchedule(
    val always_play: Boolean,
    val period: Period?,
    val restrictions: List<Restriction>? = null,
) : Serializable

data class Restriction(
    val type: String, // "date" or "time"
    val operator: String, // "is-between", "not-on", "on", "is-before", "is-after"
    val values: List<String>, // Array of date/time strings
    /**
     * "NOT" when the CMS rule is "don't play when …" and the backend could not rewrite it
     * into the opposite operator (player_attribute, location, long date ranges — see the
     * backend's campaign-restriction-player.formatter.ts). The result is then negated.
     */
    val logic_operator: String? = null,
) : Serializable

data class CampaignSettings(
    val transition: String,
    val duration: String,
    val loop: Boolean,
) : Serializable

data class CampaignZone(
    val id: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val mediaItems: List<MediaItem>,
    /** Region name from the CMS (campaign region / composition object), for targeted triggers. */
    val name: String? = null,
) : Serializable

