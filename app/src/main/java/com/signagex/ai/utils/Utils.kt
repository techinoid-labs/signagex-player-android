package com.signagex.ai.utils

import android.app.Activity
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


}
