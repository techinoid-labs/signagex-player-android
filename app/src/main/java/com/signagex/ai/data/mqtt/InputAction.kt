package com.signagex.ai.data.mqtt

import org.json.JSONObject

enum class InputAction(val command: String?) {
    PRESS_BACK("input keyevent 4"), PRESS_HOME("input keyevent 3"),

    SCREEN_ROTATE("settings put system accelerometer_rotation 1"),
    SEND_TEXT(null), SCROLL(null),

    ACTION_REBOOT("reboot"), ACTION_DELETE(null),

    /** CMS Events tab "Request debug log": upload this player's log. */
    ACTION_SEND_LOGS(null),
    ACTION_SETUP_PLAYER(null),

    /** CMS "Run now" for an on-demand interactivity. Carries `data.interactivity_id`. */
    RUN_INTERACTIVITY(null),

    /** Play / stop content published "On demand" (Campaign.play_mode). */
    PLAY_ON_DEMAND(null), STOP_ON_DEMAND(null),

    /** Proof-of-play screenshot now. Carries `data.request_id`, `data.campaign_id`. */
    CAPTURE_PROOF_SCREENSHOT(null),

    /** Proof-of-play screenshot timer. Carries `data.interval_minutes`, `data.until`, `data.campaign_id`. */
    PROOF_SCREENSHOT_SCHEDULE(null),

    START_REMOTE_VIEW(null), STOP_REMOTE_VIEW(null), HIGH_RES(null), LOW_RES(null),
    CLICK(null), UNKNOWN(null);

    companion object {
        fun fromString(action: String): InputAction {
            return entries.find { it.name.equals(action, ignoreCase = true) } ?: UNKNOWN
        }

        fun getText(jsonObject: JSONObject): String {
            val text = jsonObject.getString("message")
            return com.signagex.ai.data.remote.RemoteInput.rootText(text)
        }

        /**
         * The trigger id out of a `run_interactivity` message, or null when the CMS sent one
         * without it. Shape: `{"action":"run_interactivity","data":{"interactivity_id":"..."}}`.
         */
        fun getInteractivityId(jsonObject: JSONObject): String? =
            jsonObject.optJSONObject("data")
                ?.optString("interactivity_id")
                ?.takeIf { it.isNotEmpty() }

        fun getClick(jsonObject: JSONObject): String {
            val x = jsonObject.optDouble("x", -1.0)
            val y = jsonObject.optDouble("y", -1.0)
            return "input tap $x $y"
        }

        fun getScroll(jsonObject: JSONObject): String {
            val hold = jsonObject.getJSONObject("hold")
            val release = jsonObject.getJSONObject("release")

            val startX = hold.optDouble("x", -1.0)
            val startY = hold.optDouble("y", -1.0)

            val endX = release.optDouble("x", -1.0)
            val endY = release.optDouble("y", -1.0)

            return "input swipe $startX $startY $endX $endY"
        }
    }
}
