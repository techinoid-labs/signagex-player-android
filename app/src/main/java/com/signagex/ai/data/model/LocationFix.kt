package com.signagex.ai.data.model

import java.io.Serializable

/**
 * SGX-050: A resolved player position.
 *
 * Only [latitude] and [longitude] reach the CMS — see
 * [com.signagex.ai.data.state.PlayerStateKeys]. The remaining fields are kept because they
 * are what makes a bad fix diagnosable in logs: "24.86, 67.00" tells you nothing on its own,
 * while "source=ip, city=Karachi" immediately explains a pin that sits 20 km from the screen.
 * They are also what a flat `location_source` key would be built from if the CMS ever wants
 * to distinguish a GPS fix from a city-level estimate.
 */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val source: String,
    val resolvedAt: Long,
    val accuracyMeters: Float? = null,
    val city: String? = null,
    val country: String? = null,
) : Serializable

/** How a [LocationFix] was obtained. Internal to the player; never published. */
object LocationSource {
    const val GPS = "gps"
    const val NETWORK = "network"
    const val PASSIVE = "passive"

    /** Derived from the public IP — city-level, typically tens of kilometres out. */
    const val IP = "ip"
}
