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
    /** The location name set on this screen in the CMS, for `location` restrictions. */
    val locationName: String? = null,
    /** IANA id the CMS holds for this screen. Null when the operator never set one. */
    val timezone: String? = null,
) : Serializable

/**
 * Player Configuration, as the CMS stores it (players/utils/player-settings.util.ts on the
 * backend validates the same shapes).
 *
 * Every field is nullable on purpose: null means "the CMS never set this", which is not the
 * same as 0/false. Non-null Kotlin types made Gson fill absent fields with 0 and false, so a
 * screen whose volume had never been configured was muted by its own pairing response.
 */
data class Setting(
    val volume: Int? = null,
    val volume_timeout: Int? = null,
    val mute_audio: Boolean? = null,
    val reboot: Reboot? = null,
    val brightness: Brightness? = null,
    val screen_rotation: String? = null,
    val touch_feedback: Boolean? = null,
    val network_reset: Boolean? = null,
    val keep_screen_powered_on: String? = null,
    val hide_no_campaign_messages: Boolean? = null,
    val launch_on_boot: Boolean? = null,
    val apply_app_updates: Boolean? = null,
    val use_html5_webview: Boolean? = null,
    val safe_video_mode: Boolean? = null,
    val disable_transitions: Boolean? = null,
    val logo: Logo? = null,
    val working_schedule: WorkingSchedule? = null,
    val content_update_interval: ContentUpdateInterval? = null,
    /** Bumped by the backend on every save; echoed back in `settings_applied`. */
    val configuration_revision: Int? = null,
    /** A location typed in by hand in the CMS: `{name, latitude, longitude}`. */
    val manual_location: ManualLocation? = null,
)

data class ManualLocation(
    val name: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
) : Serializable

/**
 * One time range. [days] is a Sunday-first string of seven 0/1 flags ("0111110" is Monday to
 * Friday) and arrives either bare or as a one-element list, so it is kept as raw JSON and
 * read through [com.signagex.ai.data.settings.ScheduleWindow].
 */
data class ScheduleSlot(
    val days: com.google.gson.JsonElement? = null,
    val from: String? = null,
    val to: String? = null,
)

data class WorkingSchedule(
    /** `always` or `custom`. Absent on documents saved before the type was stored. */
    val type: String? = null,
    val schedule: List<ScheduleSlot>? = null,
    val off_hours: OffHours? = null,
)

data class OffHours(
    /** `display_off`, `black_screen`, `message`, `content` or `continue`. */
    val mode: String? = null,
    val message: String? = null,
    val content_id: String? = null,
    /** Resolved by the backend: what to loop when [mode] is `content`. */
    val content: OffHoursContent? = null,
)

data class OffHoursContent(
    val id: String? = null,
    val name: String? = null,
    val kind: String? = null,
    val url: String? = null,
)

data class ContentUpdateInterval(
    /** Seconds between content checks, or "realtime". MQTT pushes stay realtime regardless. */
    val interval: String? = null,
    /** `none` / empty (any network), `wifi` or `wired`. */
    val download_restrictions: String? = null,
    val data_saving_mode: Boolean? = null,
    /** Download windows. Empty means downloads may run at any time. */
    val schedule: List<ScheduleSlot>? = null,
)

data class Logo(
    val url: String? = null,
    val remove: Boolean? = null,
)

data class DefaultSettings(
    val duration: String,
    val transition: String,
    val volume: String,
    val other_media_default_volume: String,
) : Serializable

/** [day] is `none`, `daily` or a weekday name; [time] is "HH:mm" local time. */
data class Reboot(
    val day: String? = null,
    val time: String? = null,
)

data class Brightness(
    /** 0-100. Null: leave the device's brightness alone. */
    val value: Int? = null,
    /** `manual` or `schedule`. */
    val mode: String? = null,
    /** Minutes before a brightness change made on the device returns to [value]; manual only. */
    val timeout: Int? = null,
    val schedule: List<BrightnessSlot>? = null,
)

data class BrightnessSlot(
    val from: String? = null,
    val to: String? = null,
    val value: Int? = null,
)
