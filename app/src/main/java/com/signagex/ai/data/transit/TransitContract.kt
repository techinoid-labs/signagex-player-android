package com.signagex.ai.data.transit

import android.net.Uri

/**
 * Contract for demoTDM's transit Content Provider (signage.transit.demo/.TransitProvider).
 *
 * Every value here mirrors signage.transit.demo.domain.Constants exactly. demoTDM is a
 * third-party app we do not control and must not change, so these must match its shipped
 * build verbatim — including the spelling quirks called out below.
 *
 * The provider is declared android:exported="true" with no read permission, so no
 * <uses-permission> is required; only the <queries> entry in AndroidManifest.xml, which
 * Android 11+ package visibility needs in order to resolve the authority at all.
 */
object TransitContract {

    /** demoTDM's provider authority. */
    const val AUTHORITY = "transit.provider"

    /** demoTDM's Constants.CONTENT_TRANSIT_URL. Note there is no path segment. */
    val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")

    /**
     * Key for the transit data object.
     *
     * demoTDM's query() takes the key as the `selection` argument — not as a projection
     * column and not as a path segment, both of which return an empty cursor. The row it
     * returns carries a single column named after the key.
     */
    const val KEY_TRANSIT_OBJECT = "transit_object"

    /**
     * Passenger request keys, held in the same provider. The player does not read these
     * today; they are recorded so the mapping back to demoTDM stays discoverable.
     *
     * Two deliberate oddities, both reproduced exactly as demoTDM ships them: BICYCLE_REQUEST
     * is spelled "sigange", and LIFT_REQUEST separates "lift" and "request" with a dot where
     * the other two use an underscore. Neither is a typo on our side, and correcting either
     * would break the lookup.
     */
    const val KEY_STOP_REQUEST = "signage.transit.stop_request"
    const val KEY_LIFT_REQUEST = "signage.transit.lift.request"
    const val KEY_BICYCLE_REQUEST = "sigange.transit.bicycle_request"
}
