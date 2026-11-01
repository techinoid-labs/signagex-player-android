package com.signagex.ai.data

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.signagex.ai.domain.Setting
import com.signagex.ai.utils.TouchCircleView
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale

@SuppressLint("StaticFieldLeak")
object PlayerSettings {
    private lateinit var appContext: Context

    private lateinit var touchCircleView: TouchCircleView
    fun init(context: Context, touchCircleView: TouchCircleView) {
        this.appContext = context.applicationContext
        this.touchCircleView = touchCircleView
    }


    fun rebootPlayer() {
        val command = "reboot"
        val suPaths = listOf(
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su"
        )

        var success = false

        for (suPath in suPaths) {
            try {

                val processBuilder = ProcessBuilder(suPath, "-c", command)
                processBuilder.redirectErrorStream(true)

                val process = processBuilder.start()
                val inputStream = process.inputStream
                val reader = BufferedReader(InputStreamReader(inputStream))

                val output = StringBuilder()
                var line: String?

                while (reader.readLine().also { line = it } != null) {
                    output.append(line).append("\n")
                }
                val exitCode = process.waitFor()

                if (exitCode == 0) {
                    Log.d("RebootSU", "Reboot command executed successfully using $suPath.")
                    success = true
                    break
                } else {
                    Log.e(
                        "RebootSU", "Reboot command failed with exit code: $exitCode using $suPath."
                    )
                    Log.e("RebootSU", "Error output: $output")
                }
            } catch (e: IOException) {
                Log.e("RebootSU", "IOException occurred with $suPath", e)
            } catch (e: InterruptedException) {
                Log.e("RebootSU", "InterruptedException occurred with $suPath", e)
            }
        }

        if (!success) {
            Log.e("RebootSU", "Failed to execute reboot command with any known su path.")
        }
    }

    fun applySettings(settings: Setting, activity: android.app.Activity? = null) {
        settings.volume.let {
            Log.d(TAG, "volume $it")
            setVolume(it)
        }

        settings.brightness?.let { brightness ->
            brightness.value.let {
                Log.d(TAG, "brightness value $it")
                setBrightness(appContext, it)
            }
            brightness.mode?.let {
                Log.d(TAG, "brightness mode $it")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    setBrightnessMode(it)
                }
            }
            brightness.timeout?.let {
                Log.d(TAG, "brightness timeout $it")
                setBrightnessTimeout(it)
            }
        }
        settings.mute_audio.let {
            Log.d(TAG, "mute audio $it")
            handleAudioSettings(it, appContext)
        }

        settings.touch_feedback.let { showTouches ->
            Log.d(TAG, "show touches: $showTouches")
            touchCircleView.setTouchFeedbackEnabled(showTouches)
            Log.d(TAG, "touchCircleView setTouchFeedbackEnabled: $showTouches")
        }
        settings.network_reset.let {
            Log.d(TAG, "network reset $it")
            resetAllNetworks(it, appContext)
        }
        settings.keep_screen_powered_on.let {
            if (!it.isNullOrBlank()) {
                // SGX-012: applyScreenPowerMode requires an Activity to set window flags.
                // Pass the calling Activity if available, otherwise log and skip.
                if (activity != null) {
                    applyScreenPowerMode(activity, it)
                    Log.d(TAG, "ScreenPowerMode $it")
                } else {
                    Log.w(TAG, "ScreenPowerMode skipped: Activity reference not provided")
                }
            }
            // Missing optional settings preserve the current window policy.

        }
        settings.hide_no_campaign_messages?.let {
            Log.d(TAG, "hide helpful notify $it")
        }


    }
    private fun setVolume(volumeLevel: Int) {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val newVolume = (maxVolume * (volumeLevel / 100.0)).toInt()

            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolume, 0)
            Log.d(TAG, "Volume set to: $newVolume (Requested Level: $volumeLevel%)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set volume: ${e.message}")
        }
    }

    private fun convertBrightness(value: Int): Int {
        return (value.coerceIn(0, 100) * 255 / 100).toInt()
    }

    fun setBrightness(context: Context, brightnessPercentage: Int) {
        val BRIGHTNESS_MIN = 0
        val BRIGHTNESS_MAX = 255

        // Clamp the brightness percentage between 0 and 100
        val clampedPercentage = brightnessPercentage.coerceIn(0, 100)

        // Convert the percentage to a brightness value (0 to 255)
        val brightnessValue = ((BRIGHTNESS_MAX - BRIGHTNESS_MIN) * clampedPercentage / 100).toInt()

        Log.d(TAG, "Original Percentage: $brightnessPercentage")
        Log.d(TAG, "Clamped Percentage: $clampedPercentage")
        Log.d(TAG, "Converted Brightness Value: $brightnessValue")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.System.canWrite(context)) {
                try {
                    // Set the brightness value
                    Settings.System.putInt(
                        context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightnessValue
                    )

                    // Retrieve the current brightness value
                    val currentBrightness = Settings.System.getInt(
                        context.contentResolver, Settings.System.SCREEN_BRIGHTNESS
                    )
                    Log.d(TAG, "System Brightness Value Set: $currentBrightness")

                    // Notify the user about adaptive brightness
                    notifyUserIfAdaptiveBrightness(context)

                } catch (e: Exception) {
                    Log.e(TAG, "Failed to set brightness", e)
                }
            } else {
                Log.e(TAG, "WRITE_SETTINGS permission not granted")
                promptForWriteSettingsPermission(context)
            }
        } else {
            try {
                // For Android versions below 9 (Pie)
                Settings.System.putInt(
                    context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightnessValue
                )
                val currentBrightness = Settings.System.getInt(
                    context.contentResolver, Settings.System.SCREEN_BRIGHTNESS
                )
                Log.d(TAG, "System Brightness Value Set: $currentBrightness")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to set brightness", e)
            }
        }
    }

    private fun promptForWriteSettingsPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        } else {
            Log.e(TAG, "WRITE_SETTINGS permission is not applicable for this version.")
        }
    }

    private fun notifyUserIfAdaptiveBrightness(context: Context) {
        // Inform the user if adaptive brightness might be overriding the settings
        Log.d(TAG, "Consider informing the user to check if adaptive brightness is enabled.")
        // Implement a UI notification or dialog to guide the user to check adaptive brightness settings
    }
    @RequiresApi(Build.VERSION_CODES.M)
    fun setBrightnessMode(mode: String) {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.System.canWrite(appContext)) {
                applyBrightnessMode(mode)
            } else {
                Log.e(TAG, "WRITE_SETTINGS permission not granted")
                checkAndRequestWriteSettingsPermission(appContext)
            }
        } else {
            applyBrightnessMode(mode)
        }
    }

    private fun applyBrightnessMode(mode: String) {
        val modeValue = when (mode.lowercase(Locale.getDefault())) {
            "hardware" -> Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            "software" -> Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            else -> {
                Log.e(TAG, "Invalid mode specified, defaulting to manual")
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            }
        }
        try {
            Settings.System.putInt(
                appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, modeValue
            )
            Log.d(
                TAG,
                "Brightness mode set to ${if (modeValue == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) "automatic" else "manual"}"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set brightness mode", e)
        }
    }

    fun setBrightnessTimeout(timeout: Int) {
        // For Android 6.0 and above, check if WRITE_SETTINGS permission is granted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.System.canWrite(appContext)) {
                applyBrightnessTimeout(timeout)
            } else {
                Log.e(TAG, "WRITE_SETTINGS permission not granted")

                checkAndRequestWriteSettingsPermission(appContext)
            }
        } else {
            // For versions below Android 6.0, permission isn't required, apply directly
            applyBrightnessTimeout(timeout)
        }
    }

    private fun applyBrightnessTimeout(timeout: Int) {
        try {
            Settings.System.putInt(
                appContext.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, timeout
            )
            Log.d(TAG, "Screen brightness timeout set to $timeout milliseconds")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set screen brightness timeout", e)
        }
    }

    fun rotateView(value: Int, frameLayout: View, windowManager: WindowManager) {
        if (value == -1) return

        val rot = value.toFloat()
        val displayMetrics = DisplayMetrics()
        windowManager.defaultDisplay.getMetrics(displayMetrics)

        val width = displayMetrics.widthPixels
        val height = displayMetrics.heightPixels + getNavigationBarHeight(windowManager)

        if (rot == 90f || rot == 270f) {

            val lp = FrameLayout.LayoutParams(height, width)
            frameLayout.layoutParams = lp
            frameLayout.rotation = rot

            frameLayout.translationX = (width - height) / 2f
            frameLayout.translationY = (height - width) / 2f
        } else {

            val lp = FrameLayout.LayoutParams(width, height)
            frameLayout.layoutParams = lp
            frameLayout.rotation = rot
            frameLayout.translationX = 0f
            frameLayout.translationY = 0f
        }
    }
    fun getNavigationBarHeight(windowManager: WindowManager): Int {
        val displayMetrics = DisplayMetrics()
        windowManager.defaultDisplay.getMetrics(displayMetrics)

        val realMetrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(realMetrics)

        return realMetrics.heightPixels - displayMetrics.heightPixels
    }

    fun checkAndRequestWriteSettingsPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(context)) {
            return true
        } else {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
            intent.data = Uri.parse("package:" + context.packageName)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (e: android.content.ActivityNotFoundException) {
                Log.w(TAG, "System settings permission screen unavailable; continuing playback", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "System settings permission screen restricted; continuing playback", e)
            }
            return false
        }
    }





    fun handleAudioSettings(mute: Boolean, context: Context) {
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

            if (mute) {
                // SGX-061: no flags. FLAG_SHOW_UI pops the system volume slider over the
                // content, and applySettings() runs on every campaign assign, so the panel
                // appeared on screen each time a campaign changed. The volume still changes —
                // it just does it silently, which is what a signage player wants.
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                Log.d(TAG, "Audio muted")
            } else {
                // SGX-011: Actually restore the volume when unmuting.
                // Restores to 50% of max volume as a sensible default.
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val restoredVolume = (maxVolume * 0.5).toInt()
                // SGX-061: no flags — see the mute branch above.
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoredVolume, 0)
                Log.d(TAG, "Audio unmuted. Volume restored to: $restoredVolume (50% of max $maxVolume)")
            }
            val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            Log.d(TAG, "Current volume level: $currentVolume")
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "Error handling audio settings", e)
        }
    }

    fun resetAllNetworks(networkReset: Boolean, context: Context) {
        if (networkReset) {
            resetWifi(context)
            if (isDeviceRooted()) {
                resetMobileData()
            }

            if (isEthernetConnected(context)) {
                resetEthernet()
            }
        }
    }

    private fun resetWifi(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val intent = Intent(Settings.ACTION_WIFI_SETTINGS)
            context.startActivity(intent)
        } else {
            val wifiManager =
                context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            try {
                if (ContextCompat.checkSelfPermission(
                        context, android.Manifest.permission.CHANGE_WIFI_STATE
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    wifiManager.isWifiEnabled = false
                    Thread.sleep(1000)
                    wifiManager.isWifiEnabled = true
                } else {
                    ActivityCompat.requestPermissions(
                        context as Activity,
                        arrayOf(android.Manifest.permission.CHANGE_WIFI_STATE),
                        REQUEST_CODE_CHANGE_WIFI_STATE
                    )
                }
            } catch (e: InterruptedException) {
                e.printStackTrace()
            }
        }
    }

    private fun resetMobileData() {
        try {
            val process = Runtime.getRuntime().exec("su")
            val os = DataOutputStream(process.outputStream)
            os.writeBytes("svc data disable\n")
            os.flush()
            process.waitFor()
            Thread.sleep(1000)
            os.writeBytes("svc data enable\n")
            os.flush()
            process.waitFor()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun isDeviceRooted(): Boolean {
        val paths = arrayOf("/system/app/Superuser.apk", "/system/xbin/su")
        return paths.any { File(it).exists() }
    }

    @Suppress("DEPRECATION")
    private fun isEthernetConnected(context: Context): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // getActiveNetwork()/getNetworkCapabilities() require API 23 (Android 6). Guard
        // so this doesn't throw NoSuchMethodError on API 22 (Android 5.1).
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val activeNetwork = connectivityManager.activeNetwork ?: return false
            val networkCapabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
            networkCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        } else {
            connectivityManager.activeNetworkInfo?.type == ConnectivityManager.TYPE_ETHERNET
        }
    }

    private fun resetEthernet() {
        try {
            val process = Runtime.getRuntime().exec("su")
            val os = DataOutputStream(process.outputStream)
            os.writeBytes("svc ethernet disable\n")
            os.flush()
            process.waitFor()
            Thread.sleep(1000)
            os.writeBytes("svc ethernet enable\n")
            os.flush()
            process.waitFor()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    enum class ScreenPowerMode {
        ALWAYS, WHEN_CONNECTED_TO_POWER, NEVER
    }

    // SGX-012: Accept an explicit Activity reference so FLAG_KEEP_SCREEN_ON can be applied
    // to the window. Previously used `context as? Activity` which always returned null when
    // called from a Service/ViewModel with applicationContext.
    fun applyScreenPowerMode(activity: Activity, mode: String?) {
        // An omitted policy must not override KEEP_SCREEN_ON or an explicit CMS mode.
        if (mode.isNullOrBlank()) return

        val window = activity.window

        when (mode) {
            ScreenPowerMode.ALWAYS.toString() -> {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            ScreenPowerMode.WHEN_CONNECTED_TO_POWER.toString() -> {
                if (isConnectedToPower(activity)) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            ScreenPowerMode.NEVER.toString() -> {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            else -> {
                Log.e(TAG, "Invalid ScreenPowerMode value: $mode")
            }
        }
    }


    fun isConnectedToPower(context: Context): Boolean {
        val battery = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    private const val TAG = "PlayerSettings"
    private const val REQUEST_CODE_CHANGE_WIFI_STATE = 101
    private const val REQUEST_CODE_WRITE_SETTINGS = 200
    private const val SPECIFIC_NOTIFICATION_ID = 1001

}