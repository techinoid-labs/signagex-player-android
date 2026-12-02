package com.signagex.ai.data.restriction

import com.signagex.ai.domain.ManualLocation

/**
 * Where this screen is, for `location` rules (S01). Player Configuration → Location: a place
 * picked in the CMS (`manual_location`) replaces the device's own position, and its name
 * replaces the CMS location name; with nothing picked (null), the device's own is used. Same
 * precedence as the backend (screen-facts.ts screenLocation) and the Windows player.
 *
 * The App SDK's `getCurrentPosition()` and `player_details` keep reporting the device's own
 * position: only the rules use the picked place.
 */
object LocationRulePosition {

    /** The picked coordinates, or null when none are set (or they are unusable, or 0,0). */
    fun manualCoordinates(location: ManualLocation?): Pair<Double, Double>? {
        val lat = location?.latitude ?: return null
        val lng = location.longitude ?: return null
        if (!lat.isFinite() || !lng.isFinite()) return null
        if (kotlin.math.abs(lat) > 90 || kotlin.math.abs(lng) > 180) return null
        if (lat == 0.0 && lng == 0.0) return null
        return lat to lng
    }

    /** The coordinates location rules use: the picked place, else [device] (fix, CMS, IP). */
    fun coordinates(location: ManualLocation?, device: () -> Pair<Double, Double>?): Pair<Double, Double>? =
        manualCoordinates(location) ?: device()

    /** The place name location rules use: the picked one, else the CMS location name. */
    fun name(location: ManualLocation?, cmsLocationName: String?): String? =
        location?.name?.trim()?.takeIf { it.isNotEmpty() } ?: cmsLocationName
}
