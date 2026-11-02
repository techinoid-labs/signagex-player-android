package com.signagex.ai.data.settings

import com.signagex.ai.domain.Setting
import org.json.JSONObject

/**
 * What the CMS shows under Player Configuration → "Settings confirmation"
 * (backend recordConfigurationResult / playerConfigurationStatus, the same contract the Linux
 * player uses):
 *
 * - [capabilities] goes out with `player_details`: which settings this device can apply.
 * - [applied] is the `settings_applied` message for one configuration revision, so the CMS can
 *   say "Settings applied" or point at what this screen could not do.
 */
object ConfigurationReport {

    /** Applied by Android itself; only skipped on Fire TV, which locks them down. */
    private val DEVICE_LEVEL = listOf("volume", "volume_timeout", "mute_audio", "brightness", "screen_rotation", "touch_feedback")

    private val APP_LEVEL = listOf(
        "launch_on_boot", "hide_no_campaign_messages", "use_html5_webview", "safe_video_mode",
        "disable_transitions", "logo", "working_schedule", "content_update_interval", "reboot",
    )

    fun capabilities(fireTv: Boolean, rooted: Boolean): JSONObject {
        val settings = JSONObject()
        DEVICE_LEVEL.forEach { settings.put(it, if (fireTv) "unsupported" else "supported") }
        APP_LEVEL.forEach { settings.put(it, "supported") }
        settings.put("apply_app_updates", if (rooted) "supported" else "unsupported")
        return JSONObject().put("settings", settings).put("schedule_timezone", true)
    }

    /** Null when the settings carry no revision (a backend without confirmations). */
    fun applied(setting: Setting, fireTv: Boolean, rooted: Boolean): JSONObject? {
        val revision = setting.configuration_revision?.takeIf { it > 0 } ?: return null
        val results = JSONObject()
        fun put(key: String, status: String, message: String = "") =
            results.put(key, JSONObject().put("status", status).put("message", message))

        val present = mapOf(
            "volume" to setting.volume, "volume_timeout" to setting.volume_timeout,
            "mute_audio" to setting.mute_audio, "brightness" to setting.brightness,
            "screen_rotation" to setting.screen_rotation, "touch_feedback" to setting.touch_feedback,
            "launch_on_boot" to setting.launch_on_boot, "hide_no_campaign_messages" to setting.hide_no_campaign_messages,
            "use_html5_webview" to setting.use_html5_webview, "safe_video_mode" to setting.safe_video_mode,
            "disable_transitions" to setting.disable_transitions, "logo" to setting.logo,
            "working_schedule" to setting.working_schedule, "content_update_interval" to setting.content_update_interval,
            "reboot" to setting.reboot, "apply_app_updates" to setting.apply_app_updates,
        ).filterValues { it != null }.keys

        for (key in present) when {
            fireTv && key in DEVICE_LEVEL -> put(key, "unsupported", "Fire TV does not allow apps to change this.")
            key == "apply_app_updates" && setting.apply_app_updates == true && !rooted ->
                put(key, "unsupported", "Silent installs need a rooted device.")
            key == "reboot" && setting.reboot?.day?.lowercase() !in listOf(null, "", "none") && !rooted ->
                put(key, "applied", "No root: the player app restarts instead of the device.")
            key == "working_schedule" && setting.working_schedule?.off_hours?.mode == "display_off" && !rooted ->
                put(key, "applied", "No root: a black screen at minimum brightness instead of display off.")
            key == "safe_video_mode" -> put(key, "applied", "Takes effect from the next video.")
            else -> put(key, "applied")
        }
        return JSONObject()
            .put("action", "settings_applied")
            .put("sender", "android")
            .put("revision", revision)
            .put("results", results)
    }
}
