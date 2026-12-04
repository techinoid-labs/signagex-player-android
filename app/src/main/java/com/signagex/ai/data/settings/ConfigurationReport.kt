package com.signagex.ai.data.settings

import com.signagex.ai.domain.Setting
import com.signagex.ai.domain.WorkingSchedule
import org.json.JSONObject

/**
 * What the CMS shows under Player Configuration → "Settings confirmation"
 * (backend recordConfigurationResult / playerConfigurationStatus, the same contract the Linux
 * player uses):
 *
 * - [capabilities] goes out with `player_details`: which settings this device can apply.
 * - [applied] is the `settings_applied` message for one configuration revision, so the CMS can
 *   say "Settings applied" or point at what this screen could not do.
 *
 * Sent by the player screen once it has applied the settings (PlayerViewModel), not when the
 * message is received: it used to be an echo at receipt, so a screen that never applied them
 * (player not open) still said "applied". [Facts] carries what only applying can tell.
 */
object ConfigurationReport {

    /** One setting's result: `applied`, `pending`, `failed` or `unsupported`, with a plain note. */
    data class Outcome(val status: String, val message: String = "")

    /** What the player found while applying (see [applied]). */
    data class Facts(
        /**
         * The device brightness could be written (Modify system settings, or root): the level
         * holds outside the player and "restore brightness after" can run. Otherwise only the
         * player's own window is dimmed.
         */
        val systemBrightness: Boolean = true,
        /** working_schedule in content mode: whether the off-hours file is on the screen. */
        val offHoursContent: Outcome? = null,
    )

    /**
     * Whether [schedule] shows content outside hours: a custom schedule with a usable range
     * in `content` mode (the same reading as WorkingHours.evaluate).
     */
    fun usesOffHoursContent(schedule: WorkingSchedule?): Boolean {
        schedule ?: return false
        if (!schedule.off_hours?.mode.equals("content", ignoreCase = true)) return false
        val ranges = ScheduleWindow.parse(schedule.schedule)
        val custom = when (schedule.type?.trim()?.lowercase()) {
            "always" -> false
            "custom" -> true
            else -> ranges.isNotEmpty()
        }
        return custom && ranges.isNotEmpty()
    }

    /** The off-hours content result once the player tried to have the file on disk. */
    fun offHoursContentResult(schedule: WorkingSchedule?, fileOnDisk: Boolean, downloadsAllowed: Boolean): Outcome = when {
        schedule?.off_hours?.content?.url.isNullOrBlank() ->
            Outcome("failed", "No off-hours content was sent: the screen is black outside working hours.")
        fileOnDisk -> Outcome("applied")
        !downloadsAllowed -> Outcome(
            "pending",
            "The off-hours content downloads once downloads are allowed (Connectivity); " +
                "until then the screen is black outside working hours.",
        )
        else -> Outcome(
            "failed",
            "The off-hours content could not be downloaded: the screen is black outside working " +
                "hours. The player tries again when it closes.",
        )
    }

    /** Applied by Android itself; only skipped on Fire TV, which locks them down. */
    private val DEVICE_LEVEL = listOf("volume", "volume_timeout", "mute_audio", "brightness", "screen_rotation", "touch_feedback")

    private val APP_LEVEL = listOf(
        "launch_on_boot", "hide_no_campaign_messages", "use_html5_webview", "safe_video_mode",
        "disable_transitions", "logo", "working_schedule", "content_update_interval", "reboot",
        "manual_location",
    )

    fun capabilities(fireTv: Boolean, rooted: Boolean): JSONObject {
        val settings = JSONObject()
        DEVICE_LEVEL.forEach { settings.put(it, if (fireTv) "unsupported" else "supported") }
        APP_LEVEL.forEach { settings.put(it, "supported") }
        settings.put("apply_app_updates", if (rooted) "supported" else "unsupported")
        return JSONObject().put("settings", settings).put("schedule_timezone", true)
    }

    /** Null when the settings carry no revision (a backend without confirmations). */
    fun applied(setting: Setting, fireTv: Boolean, rooted: Boolean, facts: Facts = Facts()): JSONObject? {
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
            "manual_location" to setting.manual_location,
        ).filterValues { it != null }.keys
        val displayOff = setting.working_schedule?.off_hours?.mode == "display_off"

        for (key in present) when {
            fireTv && key in DEVICE_LEVEL -> put(key, "unsupported", "Fire TV does not allow apps to change this.")
            key == "apply_app_updates" && setting.apply_app_updates == true && !rooted ->
                put(key, "unsupported", "Silent installs need a rooted device.")
            key == "reboot" && setting.reboot?.day?.lowercase() !in listOf(null, "", "none") && !rooted ->
                put(key, "applied", "No root: the player app restarts instead of the device.")
            key == "working_schedule" && facts.offHoursContent != null ->
                put(key, facts.offHoursContent.status, facts.offHoursContent.message)
            key == "working_schedule" && displayOff && !rooted ->
                put(key, "applied", "No root: a black screen at minimum brightness instead of display off.")
            key == "working_schedule" && displayOff ->
                put(key, "applied", "The display is sent to sleep with a key event; a display that ignores it stays lit, black at minimum brightness.")
            key == "brightness" && !facts.systemBrightness -> put(
                key, "applied",
                "Only the player's own window is dimmed: Android does not let this app change the device brightness " +
                    "(Modify system settings), so the level does not hold outside the player" +
                    (if ((setting.brightness?.timeout ?: 0) > 0) " and \"restore brightness after\" cannot run." else "."),
            )
            key == "manual_location" -> put(key, "applied", manualLocationNote(setting.manual_location))
            key == "safe_video_mode" -> put(key, "applied", "Takes effect from the next video.")
            else -> put(key, "applied")
        }
        return JSONObject()
            .put("action", "settings_applied")
            .put("sender", "android")
            .put("revision", revision)
            .put("results", results)
    }

    private fun manualLocationNote(location: com.signagex.ai.domain.ManualLocation?): String = when {
        com.signagex.ai.data.restriction.LocationRulePosition.manualCoordinates(location) != null ->
            "Location rules use the picked place instead of the device's own position."
        !location?.name.isNullOrBlank() -> "Location rules use the picked place name."
        else -> ""
    }
}
