package com.signagex.ai.data.settings

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.signagex.ai.data.PlayerSettings
import com.signagex.ai.domain.Setting
import com.signagex.ai.ui.activity.LandingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Keeps the time-based parts of Player Configuration in force while the player runs:
 * working hours, scheduled brightness, the volume timeout, the scheduled reboot and the
 * download window. One 30-second tick drives all of them, so a change of clock, timezone or
 * settings is picked up within half a minute without any per-feature alarms.
 *
 * Owned by PlayerViewModel, which supplies what to do when working hours or the download
 * window change; everything device-level happens here.
 */
class PlayerConfigRuntime(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onWorkingHoursChanged: (WorkingHours.State) -> Unit,
    private val onDownloadWindowOpened: () -> Unit,
) {
    private var job: Job? = null

    @Volatile var workingHours: WorkingHours.State = WorkingHours.State.Open
        private set

    private var lastBrightness: Int? = UNSET
    private var downloadsWereAllowed: Boolean? = null
    private var volumeDriftSince: Long? = null
    private var brightnessDriftSince: Long? = null
    private val tickLock = Mutex()

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            // Pays for the one-off `su` permission grant off the main thread.
            PlayerSettings.canWriteSystemSettings()
            while (isActive) {
                try {
                    tick(Calendar.getInstance())
                } catch (e: Exception) {
                    Log.e(TAG, "config tick failed: ${e.message}", e)
                }
                delay(TICK_MS)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** New settings arrived: re-evaluate now rather than at the next tick. */
    fun onSettingsChanged() {
        lastBrightness = UNSET
        volumeDriftSince = null
        brightnessDriftSince = null
        scope.launch(Dispatchers.IO) { tick(Calendar.getInstance()) }
    }

    private suspend fun tick(now: Calendar) = tickLock.withLock {
        val setting = PlayerConfig.current
        evaluateWorkingHours(setting, now)
        applyBrightness(setting, now)
        enforceVolumeTimeout(setting)
        enforceBrightnessTimeout(setting)
        checkRebootSchedule(setting, now)
        checkDownloadWindow()
    }

    private suspend fun evaluateWorkingHours(setting: Setting, now: Calendar) {
        val next = WorkingHours.evaluate(setting.working_schedule, now)
        if (next == workingHours) return
        Log.i(TAG, "working hours: $workingHours -> $next")
        workingHours = next
        withContext(Dispatchers.Main) { onWorkingHoursChanged(next) }
    }

    /** Off-hours display_off/black screens own the brightness; otherwise the configured level. */
    private fun applyBrightness(setting: Setting, now: Calendar) {
        val closed = workingHours as? WorkingHours.State.Closed
        val level = if (closed?.mode == WorkingHours.Mode.DISPLAY_OFF) 0 else brightnessFor(setting, now)
        if (level == lastBrightness) return
        lastBrightness = level
        PlayerSettings.setBrightnessLevel(level)
    }

    private fun enforceVolumeTimeout(setting: Setting) {
        val target = PlayerSettings.targetVolumePercent(setting) ?: return
        val timeoutMinutes = setting.volume_timeout ?: 0
        if (timeoutMinutes <= 0 || PlayerSettings.isVolumeAt(target)) {
            volumeDriftSince = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        val since = volumeDriftSince ?: now.also { volumeDriftSince = it }
        if (now - since >= timeoutMinutes * 60_000L) {
            Log.i(TAG, "volume was changed on the device $timeoutMinutes min ago — restoring $target%")
            PlayerSettings.setVolume(target)
            volumeDriftSince = null
        }
    }

    /**
     * Brightness → "Restore brightness after N minutes" (manual mode): a change made on the
     * device returns to the configured level. Only checkable where the system level is
     * writable — elsewhere the player window's own level already wins.
     */
    private fun enforceBrightnessTimeout(setting: Setting) {
        val level = brightnessTimeoutTarget(setting, workingHours)
        val minutes = setting.brightness?.timeout ?: 0
        if (level == null || !PlayerSettings.canWriteSystemSettings() || PlayerSettings.isBrightnessAt(level)) {
            brightnessDriftSince = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        val since = brightnessDriftSince ?: now.also { brightnessDriftSince = it }
        if (now - since >= minutes * 60_000L) {
            Log.i(TAG, "brightness was changed on the device $minutes min ago — restoring $level%")
            PlayerSettings.setBrightnessLevel(level)
            brightnessDriftSince = null
        }
    }

    private fun checkRebootSchedule(setting: Setting, now: Calendar) {
        if (!RebootSchedule.isDue(setting.reboot, now)) return
        // A box that reboots at 03:00 and is back within the minute must not reboot again.
        if (SystemClock.elapsedRealtime() < MIN_UPTIME_BEFORE_REBOOT_MS) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(now.time)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_REBOOT, null) == stamp) return
        prefs.edit().putString(KEY_LAST_REBOOT, stamp).commit()

        Log.i(TAG, "scheduled reboot (${setting.reboot?.day} ${setting.reboot?.time})")
        if (!PlayerSettings.rebootPlayer()) restartApp()
    }

    /** Without root the device cannot reboot; restarting the player is the next best thing. */
    private fun restartApp() {
        Log.i(TAG, "no root — restarting the player app instead")
        restartApp(context)
    }

    private suspend fun checkDownloadWindow() {
        val allowed = PlayerConfig.downloadsAllowed(context)
        val was = downloadsWereAllowed
        downloadsWereAllowed = allowed
        // Also when content is held (HeldPlaylist) and downloads are allowed without a
        // transition: a publish held before a restart, with the window open at boot.
        val held = !com.signagex.ai.data.repository.SharedPrefsHelper(context)
            .getString(com.signagex.ai.data.state.HeldPlaylist.PREF_HELD_PLAYLIST).isNullOrEmpty()
        if (allowed && (was == false || held)) {
            Log.i(TAG, "downloads allowed — applying held content / resuming deferred downloads")
            withContext(Dispatchers.Main) { onDownloadWindowOpened() }
        }
    }

    companion object {
        private const val TAG = "PlayerConfigRuntime"
        private const val TICK_MS = 30_000L
        private const val MIN_UPTIME_BEFORE_REBOOT_MS = 5 * 60_000L
        private const val PREFS = "signagex.player.config.runtime"
        private const val KEY_LAST_REBOOT = "last_scheduled_reboot"
        private const val RESTART_REQUEST_CODE = 4711

        /** Restarts the player app in about two seconds (the CMS reboot without root, too). */
        fun restartApp(context: Context) {
            val intent = Intent(context, LandingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val flags = PendingIntent.FLAG_CANCEL_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            // Android 14+ blocks an activity start from a PendingIntent unless its creator opts in
            // (BAL hardening), so without this the alarm fired but the player never came back.
            val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                android.app.ActivityOptions.makeBasic()
                    .setPendingIntentCreatorBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                    .toBundle()
            } else {
                null
            }
            val pending = PendingIntent.getActivity(context, RESTART_REQUEST_CODE, intent, flags, options)
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.set(AlarmManager.RTC, System.currentTimeMillis() + 2_000L, pending)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        /** Distinct from every real level and from null ("leave the device alone"). */
        private const val UNSET = Int.MIN_VALUE

        /**
         * The level the brightness timeout restores, or null when it does not apply: no
         * manual level or no timeout, a brightness schedule, or the screen is off for the night
         * (display_off). It used to relight a display_off screen after N minutes (S16): the
         * tick set 0, the timeout saw "not the configured level" and restored it.
         */
        fun brightnessTimeoutTarget(setting: Setting, workingHours: WorkingHours.State): Int? {
            val brightness = setting.brightness ?: return null
            val level = brightness.value ?: return null
            if (brightness.mode.equals("schedule", ignoreCase = true) || (brightness.timeout ?: 0) <= 0) return null
            if ((workingHours as? WorkingHours.State.Closed)?.mode == WorkingHours.Mode.DISPLAY_OFF) return null
            return level
        }

        /** The brightness for [now]: a scheduled range's level, else the default. */
        fun brightnessFor(setting: Setting, now: Calendar): Int? {
            val brightness = setting.brightness ?: return null
            if (brightness.mode?.equals("schedule", ignoreCase = true) == true) {
                brightness.schedule.orEmpty().firstOrNull { slot ->
                    val from = ScheduleWindow.parseTime(slot.from) ?: return@firstOrNull false
                    val to = ScheduleWindow.parseTime(slot.to) ?: return@firstOrNull false
                    ScheduleWindow.isInside(ScheduleWindow.Range(BooleanArray(7) { true }, from, to), now)
                }?.value?.let { return it.coerceIn(0, 100) }
            }
            return brightness.value?.coerceIn(0, 100)
        }
    }
}

/** When a scheduled reboot falls due: `daily` or a weekday name, at "HH:mm". */
object RebootSchedule {
    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")

    fun isDue(reboot: com.signagex.ai.domain.Reboot?, now: Calendar): Boolean {
        val day = reboot?.day?.trim()?.lowercase() ?: return false
        if (day == "none" || day.isEmpty()) return false
        val minute = ScheduleWindow.parseTime(reboot.time) ?: return false
        val today = WEEKDAYS[now.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY]
        if (day != "daily" && day != today) return false
        return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) == minute
    }
}
