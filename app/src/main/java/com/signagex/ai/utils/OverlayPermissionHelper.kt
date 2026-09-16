package com.signagex.ai.utils

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataOutputStream

/**
 * Handles the "draw over other apps" (SYSTEM_ALERT_WINDOW) permission.
 *
 * On rooted devices (signage boxes usually are) the permission is granted silently via
 * `appops` in a root shell, so the player needs zero manual setup. On non-rooted devices
 * this is a no-op and the caller falls back to the normal user-facing settings screen.
 */
object OverlayPermissionHelper {

    private const val TAG = "OverlayPermission"

    /** Whether SYSTEM_ALERT_WINDOW is currently granted (always true below API 23). */
    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    /**
     * Try to grant the overlay permission silently using root.
     *
     * @return true only if the permission is actually granted afterwards (device rooted
     *         and the appops command succeeded). Returns false on non-rooted devices, so
     *         the caller can fall back to [android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION].
     */
    suspend fun grantWithRootIfPossible(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (hasPermission(context)) return@withContext true

        // SYSTEM_ALERT_WINDOW is an app-op, not a runtime permission, so it must be set
        // via `appops` — `pm grant` does not work for it.
        val granted = runAsRoot("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        granted && hasPermission(context)
    }

    /** Runs one command in a root shell. Returns true only if `su` was available and exited 0. */
    private fun runAsRoot(command: String): Boolean {
        var process: Process? = null
        return try {
            process = Runtime.getRuntime().exec("su")
            DataOutputStream(process.outputStream).use { os ->
                os.writeBytes("$command\n")
                os.writeBytes("exit\n")
                os.flush()
            }
            val exitCode = process.waitFor()
            Log.d(TAG, "root command exit=$exitCode: $command")
            exitCode == 0
        } catch (e: Exception) {
            // Most commonly IOException because `su` is absent → device is not rooted.
            Log.i(TAG, "root shell unavailable (device likely not rooted): ${e.message}")
            false
        } finally {
            try { process?.inputStream?.close() } catch (_: Exception) {}
            try { process?.errorStream?.close() } catch (_: Exception) {}
            try { process?.outputStream?.close() } catch (_: Exception) {}
        }
    }
}
