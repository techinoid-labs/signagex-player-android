package com.signagex.ai.utils

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.signagex.ai.data.ShellExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * SGX-050: obtains the location runtime permission on a device nobody is standing in front of.
 *
 * ACCESS_FINE/COARSE_LOCATION are declared in the manifest, but on API 23+ a declared
 * permission is not a granted one — and nothing in the app ever requested them. The old
 * LocationInfoCollector had a `requestPermissions()` call, but it was unreachable: it ran only
 * when the context was an Activity, while the sole caller is MqttClientService. So the player
 * has never had location access, which is why the CMS "Location" column was empty.
 *
 * Asking for it is not as simple as showing the dialog. A signage player has no keyboard, no
 * mouse and usually no touchscreen, so an unanswerable dialog would sit on top of the playlist
 * indefinitely — the same trap [com.signagex.ai.ui.player.PlayerActivity] already avoids for the
 * screen-capture consent. The grant is therefore attempted in order of least disruption:
 *
 *   1. already granted, or pre-M where the grant happens at install time — nothing to do;
 *   2. `pm grant` over root — silent, permanent, and these boxes are commonly rooted;
 *   3. the system dialog — ONLY on a device that can actually answer it, and only once;
 *   4. nothing, and [com.signagex.ai.info.IpGeolocationResolver] provides a city-level estimate.
 *
 * Provisioned fleets should not rely on any of this: granting it over ADB at provisioning time
 * is deterministic. See docs/mqtt-player-state-contract.md.
 */
object LocationPermissionHelper {

    private const val TAG = "LocationPermission"
    private const val PREF_NAME = "signagex.location.permission"
    private const val KEY_DIALOG_SHOWN = "dialog_shown"

    const val REQUEST_CODE = 4050

    private val PERMISSIONS = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    /**
     * True when either location permission is held.
     *
     * Coarse counts: a city-block-level fix answers "where is this screen installed" perfectly
     * well, and treating COARSE-only as ungranted would make the player report nothing on a
     * device that can in fact locate itself.
     */
    fun isGranted(context: Context): Boolean = PERMISSIONS.any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Tries to obtain the permission without human interaction.
     *
     * Suspending because the root check spawns `su` and waits on it. Returns true when the
     * permission is held afterwards. Never throws — a failure here must not affect playback.
     */
    suspend fun ensureGrantedSilently(context: Context): Boolean {
        if (isGranted(context)) return true

        // Pre-M grants happen at install time, so an ungranted permission on API < 23 means
        // the user actively revoked it via a custom ROM's permission manager. Nothing to do.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Log.i(TAG, "pre-M device without the grant — cannot be requested at runtime")
            return false
        }

        return grantViaRoot(context)
    }

    /**
     * Shows the system dialog, but only on a device that can answer it.
     *
     * Called after [ensureGrantedSilently] has failed. The dialog is shown at most once per
     * install: a signage player that has already declined (or that silently swallowed the
     * dialog) must not be re-prompted on every launch, since each prompt steals the foreground
     * from the playlist.
     *
     * @return true when the dialog was actually raised, so the caller can arm a watchdog for
     *         it. The touchscreen check below is a heuristic — a panel-less box can still
     *         report FEATURE_TOUCHSCREEN — so the caller must be able to take the dialog down.
     */
    fun requestFromUserIfPossible(activity: Activity): Boolean {
        if (isGranted(activity)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false

        if (!canAnswerDialog(activity)) {
            Log.i(
                TAG,
                "no input device to answer the permission dialog — " +
                    "grant it over ADB: pm grant ${activity.packageName} " +
                    Manifest.permission.ACCESS_FINE_LOCATION,
            )
            return false
        }

        val prefs = activity.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DIALOG_SHOWN, false)) {
            Log.i(TAG, "permission dialog already shown once — not re-prompting")
            return false
        }
        prefs.edit().putBoolean(KEY_DIALOG_SHOWN, true).apply()

        Log.i(TAG, "requesting location permission from the user")
        ActivityCompat.requestPermissions(activity, PERMISSIONS, REQUEST_CODE)
        return true
    }

    /**
     * Whether a human could plausibly tap "Allow".
     *
     * Fire TV is excluded outright — it has no touchscreen, and its remote cannot reliably
     * focus a permission dialog that was never designed for a D-pad. Everything else is gated
     * on the touchscreen feature.
     */
    private fun canAnswerDialog(context: Context): Boolean {
        if (Utils.isFireTVDevice(context)) return false
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    /**
     * `pm grant` over root.
     *
     * The preferred path on signage hardware: silent, survives reboots, and needs no input
     * device. Only FINE is granted — it implies COARSE.
     */
    private suspend fun grantViaRoot(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!RootUtil.requestRoot()) {
                Log.i(TAG, "no root — cannot grant location permission silently")
                return@withContext false
            }

            ShellExecutor.execute(
                "pm grant ${context.packageName} ${Manifest.permission.ACCESS_FINE_LOCATION}"
            )

            // pm grant reports nothing useful through this shell wrapper, so the grant is
            // verified by re-reading it rather than assumed from a zero exit code.
            val granted = isGranted(context)
            if (granted) {
                Log.i(TAG, "location permission granted via root")
            } else {
                Log.w(TAG, "pm grant ran but the permission is still not held")
            }
            granted
        } catch (e: Throwable) {
            // Runtime.exec("su") throws IOException on devices with no su binary, and the
            // player must survive that unremarkably.
            Log.i(TAG, "root grant attempt failed: ${e.message}")
            false
        }
    }
}
