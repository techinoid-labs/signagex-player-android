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


    /**
     * Reboots the device through root. Returns false when there is no usable su.
     *
     * It used to run `su -c reboot` against a list of su paths; AOSP's su rejects `-c`, so on
     * boxes like the RK3588 every path failed. Goes through ShellExecutor now, like the CMS
     * "Reboot Player" command (`action_reboot`) already did.
     */
    fun rebootPlayer(): Boolean {
        val ok = com.signagex.ai.data.ShellExecutor.run("reboot")
        if (!ok) Log.e("RebootSU", "reboot failed: no usable su on this device")
        return ok
    }

    /** The player window, for window-level brightness. Weak: the activity can be recreated. */
    private var activityRef: java.lang.ref.WeakReference<Activity>? = null

    /** Once per process: the root grant either worked or this box has no root. */
    @Volatile private var writeSettingsGrantTried = false

    /**
     * Applies the device-level part of Player Configuration. Fields that are null were never
     * set in the CMS and leave the device as it is.
     *
     * Brightness and screen-timeout writes used to raise the system "Modify system settings"
     * screen whenever the permission was missing — on top of the content, on every settings
     * message, on a screen nobody stands in front of. The permission is now granted silently
     * through root where possible, and brightness is ALSO applied to the player window, which
     * needs no permission at all and is what the viewer sees anyway.
     *
     * Scheduled brightness is re-evaluated every tick by PlayerConfigRuntime, which calls
     * [setBrightnessLevel] with the level for the current time.
     */
    fun applySettings(settings: Setting, activity: Activity? = null) {
        activity?.let { activityRef = java.lang.ref.WeakReference(it) }

        applyAudio(settings)


        settings.touch_feedback?.let { showTouches ->
            touchCircleView.setTouchFeedbackEnabled(showTouches)
            Log.d(TAG, "touch feedback: $showTouches")
        }
        if (settings.network_reset == true) resetAllNetworks(true, appContext)

        // SGX-012: applyScreenPowerMode requires an Activity to set window flags.
        settings.keep_screen_powered_on?.takeIf { it.isNotBlank() }?.let { mode ->
            val window = activity ?: activityRef?.get()
            if (window != null) applyScreenPowerMode(window, mode)
            else Log.w(TAG, "ScreenPowerMode skipped: Activity reference not provided")
        }
    }

    /**
     * Mute wins; otherwise the configured volume. Unmuting used to force 50% of the maximum,
     * so a configured volume never survived its own settings message.
     */
    fun applyAudio(settings: Setting) {
        targetVolumePercent(settings)?.let { setVolume(it) }
    }

    /** What the music stream should be, 0-100, or null to leave it alone. */
    fun targetVolumePercent(settings: Setting): Int? = when {
        settings.mute_audio == true -> 0
        else -> settings.volume?.coerceIn(0, 100)
    }

    /** True when the stream is at the level [percent] maps to (volume steps are coarse). */
    fun isVolumeAt(percent: Int): Boolean {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == volumeIndex(percent, max)
    }

    private fun volumeIndex(percent: Int, max: Int) = Math.round(max * (percent.coerceIn(0, 100) / 100f))

    fun setVolume(volumeLevel: Int) {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val newVolume = volumeIndex(volumeLevel, maxVolume)
            // SGX-061: no flags — FLAG_SHOW_UI pops the system slider over the content.
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolume, 0)
            Log.d(TAG, "Volume set to: $newVolume/$maxVolume (requested $volumeLevel%)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set volume: ${e.message}")
        }
    }

    /**
     * Sets brightness to [percent] (0-100), or hands it back to the system when null.
     *
     * The window attribute always applies and needs no permission. The system setting is
     * written as well when this app may write settings, so the level also holds behind other
     * apps and survives the player restarting. Must not be called on the main thread: the
     * first call may run `su` for the permission grant.
     */
    fun setBrightnessLevel(percent: Int?) {
        val activity = activityRef?.get()
        activity?.runOnUiThread {
            val attrs = activity.window.attributes
            attrs.screenBrightness = percent?.let { (it.coerceIn(0, 100) / 100f).coerceAtLeast(0.01f) }
                ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = attrs
        }
        if (percent == null) return
        if (!canWriteSystemSettings()) {
            Log.i(TAG, "brightness $percent% applied to the player window only (no WRITE_SETTINGS)")
            return
        }
        try {
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                percent.coerceIn(0, 100) * 255 / 100,
            )
            Log.d(TAG, "system brightness set to $percent%")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set system brightness", e)
        }
    }

    /**
     * True when the system brightness is at [percent], or cannot be read (nothing to restore).
     * Used by the brightness timeout: a change made on the device returns to the configured level.
     */
    fun isBrightnessAt(percent: Int): Boolean = try {
        val current = Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        kotlin.math.abs(current - percent.coerceIn(0, 100) * 255 / 100) <= 3
    } catch (_: Exception) {
        true
    }

    /**
     * WRITE_SETTINGS without asking anyone: already granted, or granted through root. Never
     * opens the system permission screen — see [applySettings].
     */
    fun canWriteSystemSettings(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        if (Settings.System.canWrite(appContext)) return true
        if (writeSettingsGrantTried) return false
        writeSettingsGrantTried = true
        return try {
            com.signagex.ai.data.ShellExecutor.execute("appops set ${appContext.packageName} WRITE_SETTINGS allow")
            Settings.System.canWrite(appContext).also { Log.i(TAG, "root WRITE_SETTINGS grant: $it") }
        } catch (e: Exception) {
            Log.i(TAG, "no root for WRITE_SETTINGS: ${e.message}")
            false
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