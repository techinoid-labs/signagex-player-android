package com.signagex.ai.data.state

import org.json.JSONObject

/**
 * Whether the screen's position goes to the CMS as `player_state` (December contract C11): only
 * while connected and only when it differs from the position last reported, so a reconnect with
 * the same cached fix sends nothing. Location rules read coordinates from this message.
 */
object PositionReport {

    /** The usable coordinates in a `player_state` payload, or null. */
    fun position(state: JSONObject): Pair<Double, Double>? {
        val lat = (state.opt(PlayerStateKeys.LATITUDE) as? Number)?.toDouble() ?: return null
        val lng = (state.opt(PlayerStateKeys.LONGITUDE) as? Number)?.toDouble() ?: return null
        if (!lat.isFinite() || !lng.isFinite() || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lng) > 180) return null
        if (lat == 0.0 && lng == 0.0) return null
        return lat to lng
    }

    fun shouldReport(connected: Boolean, current: Pair<Double, Double>?, lastReported: Pair<Double, Double>?): Boolean =
        connected && current != null && current != lastReported
}
