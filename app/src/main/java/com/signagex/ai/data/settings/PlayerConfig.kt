package com.signagex.ai.data.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.signagex.ai.domain.Setting
import java.util.Calendar

/**
 * The Player Configuration currently in force, readable from anywhere in the process.
 *
 * Settings reach the player inside `player/connection` and MQTT `action_setup_player`, and
 * PlayerViewModel applies them; but several consumers are far from that path — the boot
 * receiver, every video and web view, the transition helper, the download sweep and the
 * telemetry timers. They read the flags here instead of each re-parsing the cached JSON.
 *
 * The two values needed before any payload is parsed (whether to open on boot, and the logo
 * for the start-up screens) are also persisted, so they are right on a cold boot with no
 * network.
 */
object PlayerConfig {
    private const val PREFS = "signagex.player.config"
    private const val KEY_LAUNCH_ON_BOOT = "launch_on_boot"
    private const val KEY_LOGO_URL = "logo_url"

    @Volatile var current: Setting = Setting()
        private set

    /** Set by MqttClientService: settings received (the auto-update switch acts on it at once). */
    @Volatile var onUpdate: ((Setting) -> Unit)? = null

    /**
     * Set by MqttClientService to publish `settings_applied`. Called by the player screen once
     * it has APPLIED a configuration, with what it found while applying — never at receipt.
     */
    @Volatile var onApplied: ((Setting, ConfigurationReport.Facts) -> Unit)? = null

    fun update(context: Context, setting: Setting?) {
        val next = setting ?: Setting()
        current = next
        onUpdate?.invoke(next)
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            // Absent means "never configured": the player has always opened on boot.
            putBoolean(KEY_LAUNCH_ON_BOOT, next.launch_on_boot ?: true)
            val logo = next.logo
            if (logo?.remove == true || logo?.url.isNullOrBlank()) remove(KEY_LOGO_URL)
            else putString(KEY_LOGO_URL, logo?.url)
        }.apply()
    }

    fun launchOnBoot(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LAUNCH_ON_BOOT, true)

    /** The custom logo, or null for the built-in SignageX one. Only http(s) URLs are used. */
    fun logoUrl(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LOGO_URL, null)
            ?.takeIf { it.startsWith("http", ignoreCase = true) }

    val disableTransitions: Boolean get() = current.disable_transitions == true
    val safeVideoMode: Boolean get() = current.safe_video_mode == true
    val legacyWebView: Boolean get() = current.use_html5_webview == true
    val hideHelpfulMessages: Boolean get() = current.hide_no_campaign_messages == true
    val dataSaving: Boolean get() = current.content_update_interval?.data_saving_mode == true

    /**
     * Seconds between content checks, or null for realtime only. Stored in seconds (the contract
     * shared with the Linux player); never more often than once a minute.
     */
    val syncIntervalSeconds: Int?
        get() = current.content_update_interval?.interval?.trim()?.toIntOrNull()
            ?.takeIf { it > 0 }?.coerceAtLeast(60)

    /**
     * Whether new content may be downloaded right now: the network restriction and the
     * download schedule from Connectivity. No schedule means any time.
     */
    fun downloadsAllowed(context: Context, now: Calendar = Calendar.getInstance()): Boolean {
        val cui = current.content_update_interval ?: return true
        // Data savings mode pauses new downloads; cached content keeps playing.
        if (cui.data_saving_mode == true) return false
        val ranges = ScheduleWindow.parse(cui.schedule)
        if (ranges.isNotEmpty() && !ScheduleWindow.isInsideAny(ranges, now)) return false
        return when (cui.download_restrictions?.trim()?.lowercase()) {
            "wifi" -> activeTransport(context) == NetworkCapabilities.TRANSPORT_WIFI
            "wired" -> activeTransport(context) == NetworkCapabilities.TRANSPORT_ETHERNET
            else -> true
        }
    }

    @Suppress("DEPRECATION")
    private fun activeTransport(context: Context): Int? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return null) ?: return null
            return listOf(
                NetworkCapabilities.TRANSPORT_ETHERNET,
                NetworkCapabilities.TRANSPORT_WIFI,
                NetworkCapabilities.TRANSPORT_CELLULAR,
            ).firstOrNull { caps.hasTransport(it) }
        }
        return when (cm.activeNetworkInfo?.type) {
            ConnectivityManager.TYPE_ETHERNET -> NetworkCapabilities.TRANSPORT_ETHERNET
            ConnectivityManager.TYPE_WIFI -> NetworkCapabilities.TRANSPORT_WIFI
            ConnectivityManager.TYPE_MOBILE -> NetworkCapabilities.TRANSPORT_CELLULAR
            else -> null
        }
    }
}
