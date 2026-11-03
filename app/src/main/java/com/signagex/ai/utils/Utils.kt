package com.signagex.ai.utils

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Build
import android.view.View
import android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
import android.webkit.MimeTypeMap
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.util.Locale
import java.util.UUID

object Utils {

    private const val PREF_DEVICE_UUID = "device.uuid"
    private const val PREF_NAME_UUID = "norwin.sole.local.memory"

    /**
     * Returns a persistent device UUID. If the device has no valid MAC address (e.g. Fire TV Stick),
     * this UUID can be used as the device identifier in device details.
     * The same UUID is returned for the lifetime of the app install (stored in SharedPreferences).
     */
    fun getOrCreateDeviceUuid(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME_UUID, Context.MODE_PRIVATE)
        var uuid = prefs.getString(PREF_DEVICE_UUID, null)
        if (uuid.isNullOrBlank()) {
            uuid = UUID.randomUUID().toString()
            prefs.edit().putString(PREF_DEVICE_UUID, uuid).apply()
        }
        return uuid
    }

    fun isInternetAvailable(context: Context): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = connectivityManager.activeNetwork
            val networkCapabilities = connectivityManager.getNetworkCapabilities(network)
            networkCapabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } else {
            val activeNetwork: NetworkInfo? = connectivityManager.activeNetworkInfo
            activeNetwork?.isConnectedOrConnecting == true
        }
    }

    fun isFireTVDevice(context: Context): Boolean {
        return Build.MANUFACTURER.equals("Amazon", ignoreCase = true) &&
                context.packageManager.hasSystemFeature("amazon.hardware.fire_tv")
    }

    /**
     * SGX-FTV: true when the PROJECT_MEDIA app-op is pre-granted to this package.
     *
     * SystemUI's screen-capture consent activity short-circuits to RESULT_OK when the op
     * is MODE_ALLOWED, so the dialog never appears. Unattended players (Fire TV Stick has
     * no touchscreen, so nobody can tap "Start now") are provisioned once over ADB:
     *   adb shell appops set com.signagex.ai PROJECT_MEDIA allow
     * The op is stored in /data/system/appops.xml and survives reboots and app updates.
     */
    @Suppress("DEPRECATION")
    /**
     * Screen capture (remote view, proof screenshots) without the "Start recording or casting?"
     * prompt. Android asks on every new capture session unless the PROJECT_MEDIA app-op is
     * allowed; on rooted signage boxes we allow it once ourselves, and from then on the platform
     * approves every session silently. Without root nothing changes (the prompt stays).
     * Blocking (runs su) — call off the main thread.
     */
    fun ensureProjectMediaGranted(context: Context): Boolean {
        if (isProjectMediaPreGranted(context)) return true
        val granted = com.signagex.ai.data.ShellExecutor.run("appops set ${context.packageName} PROJECT_MEDIA allow") &&
            isProjectMediaPreGranted(context)
        android.util.Log.i("Utils", "PROJECT_MEDIA app-op via root: ${if (granted) "allowed" else "unavailable"}")
        return granted
    }

    fun isProjectMediaPreGranted(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            appOps.checkOpNoThrow(
                "android:project_media", android.os.Process.myUid(), context.packageName
            ) == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            false
        }
    }


}
