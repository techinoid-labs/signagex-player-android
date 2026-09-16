package com.signagex.ai.info

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.signagex.ai.data.model.LocationFix
import com.signagex.ai.data.model.LocationSource

/**
 * SGX-050: Resolves the player's position.
 *
 * The previous implementation could never succeed in production. It bailed out with
 * `if (context !is Activity)` and then used [com.google.android.gms.location.LocationServices],
 * while the only caller — `PlayerInformation.collectPlayerInformation()` — runs inside
 * MqttClientService, a Service. So `latitude`/`longitude` were published as null on every
 * single device, which is what left the CMS "Location" column empty.
 *
 * The rewrite:
 *   - uses the framework [LocationManager], so no Activity and no Play Services are needed
 *     (the RK3399 boxes have neither Play Services nor a GNSS receiver),
 *   - is synchronous and non-blocking: it reads last-known fixes, it never waits on a
 *     callback, so the old 5-second CountDownLatch on the publish path is gone,
 *   - falls back to the cached [IpGeolocationResolver] estimate for GPS-less hardware.
 */
class LocationInfoCollector(private val context: Context) {

    companion object {
        private const val TAG = "LocationInfoCollector"
    }

    private val ipGeolocationResolver = IpGeolocationResolver(context)

    /**
     * The best position available right now, or null when nothing is resolvable.
     *
     * Safe to call from any thread — no network, no blocking.
     */
    fun resolve(): LocationFix? = onDeviceFix() ?: ipGeolocationResolver.cached()

    /**
     * Refreshes the IP-derived fallback if it is stale. Blocking — IO dispatcher only.
     *
     * Kept separate from [resolve] so the network call can never end up on the payload
     * collection path.
     */
    fun refreshIpGeolocation(): LocationFix? = ipGeolocationResolver.refreshIfStale()

    /**
     * Last known fix from the framework providers.
     *
     * All providers are queried rather than just GPS: on a signage box the GPS provider is
     * usually absent while the network provider may still hold a fix. The freshest result
     * wins, with accuracy as the tie-breaker.
     */
    private fun onDeviceFix(): LocationFix? {
        if (!hasLocationPermission()) {
            Log.i(TAG, "Location permission not granted — skipping on-device providers")
            return null
        }

        val locationManager =
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (locationManager == null) {
            Log.w(TAG, "LocationManager unavailable")
            return null
        }

        var best: Location? = null
        for (provider in PROVIDERS) {
            val fix = try {
                // getProviders(true) is not consulted first: a provider can be listed and
                // still throw, and an unlisted provider can still hold a cached fix.
                locationManager.getLastKnownLocation(provider)
            } catch (e: SecurityException) {
                Log.w(TAG, "Denied access to provider '$provider': ${e.message}")
                null
            } catch (e: IllegalArgumentException) {
                // Provider not present on this hardware — normal on GPS-less boxes.
                null
            }

            if (fix != null && isBetter(fix, best)) best = fix
        }

        if (best == null) {
            Log.i(TAG, "No on-device location fix available")
            return null
        }

        return LocationFix(
            latitude = best.latitude,
            longitude = best.longitude,
            source = sourceOf(best.provider),
            // A last-known fix carries the time it was *obtained*, not read — that is the
            // honest value for the CMS, since the fix may be days old on a stationary box.
            resolvedAt = if (best.time > 0L) best.time else System.currentTimeMillis(),
            accuracyMeters = if (best.hasAccuracy()) best.accuracy else null,
        )
    }

    private fun isBetter(candidate: Location, current: Location?): Boolean {
        if (current == null) return true
        if (candidate.time != current.time) return candidate.time > current.time
        if (!candidate.hasAccuracy()) return false
        if (!current.hasAccuracy()) return true
        return candidate.accuracy < current.accuracy
    }

    private fun sourceOf(provider: String?): String = when (provider) {
        LocationManager.GPS_PROVIDER -> LocationSource.GPS
        LocationManager.NETWORK_PROVIDER -> LocationSource.NETWORK
        else -> LocationSource.PASSIVE
    }

    /**
     * Coarse permission is accepted as well as fine. A city-block-level fix is entirely
     * adequate for "where is this screen installed", and requiring FINE would have the
     * collector report nothing on a device granted only COARSE.
     */
    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Legacy callback API kept for existing callers.
     *
     * No longer requests a runtime permission: a Service has no way to show the dialog, and
     * the old attempt to do so from a non-Activity context was dead code. Signage devices
     * are provisioned with location granted over ADB (see app/installation).
     */
    @Deprecated("Use resolve() — it returns the source and accuracy too", ReplaceWith("resolve()"))
    fun getLocation(callback: (Double?, Double?) -> Unit) {
        val fix = resolve()
        callback(fix?.latitude, fix?.longitude)
    }
}

private val PROVIDERS = listOf(
    LocationManager.GPS_PROVIDER,
    LocationManager.NETWORK_PROVIDER,
    LocationManager.PASSIVE_PROVIDER,
)
