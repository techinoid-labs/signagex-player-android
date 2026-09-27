package com.signagex.ai.domain

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import java.io.Serializable


data class PlayerModel(
    val player_code: String,
    val platform: String,
    val paired: Boolean = false,
    val mac_addresses: String,
    val settings: Setting,
    val player_name: String,
    val update_playlist: String,

    /**
     * What `POST player/connection` told the player to do: `action_setup_player` (pair, or —
     * when [paired] is true — resume) or `action_stop_player`.
     *
     * Branch on [paired] first, never on this alone: `action_setup_player` comes back BOTH for
     * an unknown device that must show a pairing code AND for a healthy provisioned screen
     * that should just carry on playing. The action only distinguishes "unknown device" from
     * "deliberately stopped", which is exactly the case [reason] explains.
     */
    val action: String? = null,

    /**
     * Why the backend stopped this screen, present only with `action_stop_player`. See
     * [com.signagex.ai.domain.StopReason] — an unrecognised value is a generic stop, never an
     * error, because the backend adds new reasons without a coordinated player release.
     */
    val reason: String? = null,

    /**
     * Organisation block from `player/connection` (and from the MQTT `setup_player`
     * message, which stores its raw payload under the same pref).
     *
     * Kept as a raw [JsonObject] on purpose: the CMS decides which organisation fields it
     * sends, and Gson would silently drop every key not declared here. As a JsonObject the
     * whole block survives both parsing and the toJson() round-trip into
     * SharedPrefsHelper.PREF_DEVICE_DETAILS, so [com.signagex.ai.domain.OrganizationDetails]
     * can render whatever arrived. `alternate` covers the spelling the API may use.
     */
    @SerializedName(
        value = "organization",
        alternate = ["organisation", "org", "organization_details", "organisation_details"],
    )
    val organization: JsonObject? = null,

    /**
     * SGX-056: the CMS's own record for this screen, as returned by `player/connection`.
     *
     * This is where the player's identity actually lives — [PlayerDetails.tags] and
     * [PlayerDetails.name] are what `player_tag` / `player_name` restrictions are matched
     * against. The top-level [player_name] is not always sent (it is null on a paired
     * RK3399 box in the field, while `data.name` holds "Android LHR Bottom Right"), so the
     * restriction engine reads this block first and falls back to [player_name].
     */
    val data: PlayerDetails? = null,
)

/** Only the fields the player needs; the CMS sends many more and Gson drops them. */
data class PlayerDetails(
    val id: String? = null,
    val name: String? = null,
    val tags: List<String>? = null,
    val osversion: String? = null,
    /** IANA id the CMS holds for this screen. Null when the operator never set one. */
    val timezone: String? = null,
) : Serializable

data class Setting(
    val volume: Int,
    val reboot: Reboot?,
    val brightness: Brightness?,
    val screen_rotation: String?,
    val mute_audio: Boolean,
    val touch_feedback: Boolean,
    val network_reset: Boolean,
    val keep_screen_powered_on: String?,
    val hide_no_campaign_messages: Boolean

)

data class DefaultSettings(
    val duration: String,
    val transition: String,
    val volume: String,
    val other_media_default_volume: String,
) : Serializable

data class Reboot(
    val day: String?,
    val time: String?
)

data class Brightness(
    val value: Int,
    val mode: String?,
    val timeout: Int?
)
