package com.signagex.ai.info

import android.content.Context
import android.os.Build
import android.util.Log
import com.signagex.ai.data.model.LocationFix
import com.signagex.ai.data.model.LocationSource
import com.signagex.ai.utils.TlsCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * SGX-050: City-level location fallback for players with no usable GPS.
 *
 * The RK3399 / Fire TV signage boxes have no GNSS receiver and no Play Services, so
 * [LocationInfoCollector]'s on-device providers return nothing on them — which is why the
 * CMS "Location" column was empty even though the player has always sent the field.
 *
 * PRIVACY: resolving a location this way means the device's public IP is disclosed to a
 * third-party service, which reads it from the request source address. That is why:
 *   - the lookup is opt-out via [ENABLED],
 *   - the result is cached for [CACHE_TTL_MS] so a player performs roughly one lookup a day,
 *   - no device identifier, player code, or account data is ever sent — the request carries
 *     no body and no query parameters.
 * A fixed installation whose location is known should have it assigned in the CMS instead;
 * this exists for fleets where that is not practical.
 */
class IpGeolocationResolver(context: Context) {

    companion object {
        private const val TAG = "IpGeolocationResolver"
        private const val PREF_NAME = "signagex.ip.geo"

        private const val KEY_LATITUDE = "latitude"
        private const val KEY_LONGITUDE = "longitude"
        private const val KEY_CITY = "city"
        private const val KEY_COUNTRY = "country"
        private const val KEY_RESOLVED_AT = "resolved_at"

        /** Flip to false to stop the player from contacting the geolocation service. */
        const val ENABLED = true

        private const val ENDPOINT = "https://ipwho.is/"
        private const val CACHE_TTL_MS = 24L * 60 * 60 * 1000
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 10_000
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    /** The last resolved fix, if any. Cheap — never touches the network. */
    fun cached(): LocationFix? {
        val resolvedAt = prefs.getLong(KEY_RESOLVED_AT, 0L)
        if (resolvedAt <= 0L) return null

        // Doubles cannot be "absent" in SharedPreferences, so the timestamp above is the
        // presence check and these reads are guaranteed to have been written.
        return LocationFix(
            latitude = Double.fromBits(prefs.getLong(KEY_LATITUDE, 0L)),
            longitude = Double.fromBits(prefs.getLong(KEY_LONGITUDE, 0L)),
            source = LocationSource.IP,
            resolvedAt = resolvedAt,
            city = prefs.getString(KEY_CITY, null),
            country = prefs.getString(KEY_COUNTRY, null),
        )
    }

    private fun isStale(): Boolean =
        System.currentTimeMillis() - prefs.getLong(KEY_RESOLVED_AT, 0L) > CACHE_TTL_MS

    /**
     * Refreshes the cached fix when it is missing or older than a day.
     *
     * Blocking — call from an IO dispatcher, never from the collect path that builds the
     * `player_details` payload. Returns the fix in use (fresh or cached), or null when the
     * lookup is disabled and nothing was cached.
     */
    fun refreshIfStale(): LocationFix? {
        if (!ENABLED) return null
        if (!isStale()) return cached()

        val fetched = fetch()
        if (fetched == null) {
            // Keep serving the stale fix: a signage box does not move, so a day-old
            // city-level estimate is still better information than none.
            Log.w(TAG, "IP geolocation lookup failed; keeping cached fix")
            return cached()
        }

        prefs.edit()
            .putLong(KEY_LATITUDE, fetched.latitude.toRawBits())
            .putLong(KEY_LONGITUDE, fetched.longitude.toRawBits())
            .putString(KEY_CITY, fetched.city)
            .putString(KEY_COUNTRY, fetched.country)
            .putLong(KEY_RESOLVED_AT, fetched.resolvedAt)
            .apply()

        Log.i(TAG, "IP geolocation resolved: ${fetched.city}, ${fetched.country}")
        return fetched
    }

    private fun fetch(): LocationFix? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            // API 21–24 ships a CA store that predates the Let's Encrypt ISRG roots, so
            // the handshake fails without the bundled anchors. Same reason MqttClientHelper
            // needs TlsCompat.
            if (connection is HttpsURLConnection && Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
                (connection as HttpsURLConnection).sslSocketFactory = TlsCompat.socketFactory
            }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Geolocation endpoint returned HTTP ${connection.responseCode}")
                return null
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            parse(body)
        } catch (e: Exception) {
            Log.w(TAG, "IP geolocation request failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun parse(body: String): LocationFix? {
        val json = JSONObject(body)

        // ipwho.is answers HTTP 200 with {"success": false} on rate limits and bad requests,
        // so the status code alone is not enough to trust the payload.
        if (!json.optBoolean("success", false)) {
            Log.w(TAG, "Geolocation lookup unsuccessful: ${json.optString("message")}")
            return null
        }

        val latitude = json.optDouble("latitude", Double.NaN)
        val longitude = json.optDouble("longitude", Double.NaN)
        if (latitude.isNaN() || longitude.isNaN()) {
            Log.w(TAG, "Geolocation response carried no coordinates")
            return null
        }

        return LocationFix(
            latitude = latitude,
            longitude = longitude,
            source = LocationSource.IP,
            resolvedAt = System.currentTimeMillis(),
            city = json.optString("city").takeIf { it.isNotEmpty() },
            country = json.optString("country").takeIf { it.isNotEmpty() },
        )
    }
}
