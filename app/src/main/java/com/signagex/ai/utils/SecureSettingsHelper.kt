package com.signagex.ai.utils

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * SGX-FTV: lets the player switch its own accessibility service on.
 *
 * Fire OS ships NO user interface for third-party accessibility services — Settings >
 * Accessibility only lists Amazon's own (VoiceView, Screen Magnifier, Text Banner), and
 * `android.settings.ACCESSIBILITY_DETAILS_SETTINGS` resolves to a CTS stub activity. So on
 * a Fire TV Stick the service can only be enabled by writing Settings.Secure, which needs
 * WRITE_SECURE_SETTINGS — a `development` permission, i.e. one that ADB can hand out:
 *
 *   adb shell pm grant com.signagex.ai android.permission.WRITE_SECURE_SETTINGS
 *
 * That grant is persistent: it survives reboots AND `pm install -r` app updates (verified on
 * Fire OS 7.7.1.5). Settings.Secure.enabled_accessibility_services is NOT that durable — the
 * platform wipes our entry whenever the package is fully stopped (`am force-stop`, a crash
 * kill, install flows that force-stop first). That is why this class exists: re-arming the
 * service on every process start keeps remote control alive on a device nobody can reach with
 * a laptop.
 */
object SecureSettingsHelper {
    private const val TAG = "SecureSettingsHelper"

    fun hasWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * Adds [service] to the enabled accessibility services if missing. Returns true when the
     * service is enabled (already, or by this call).
     */
    fun ensureAccessibilityServiceEnabled(context: Context, service: ComponentName): Boolean {
        if (!hasWriteSecureSettings(context)) {
            Log.i(TAG, "WRITE_SECURE_SETTINGS not granted — cannot self-enable accessibility")
            return false
        }

        return try {
            val flat = service.flattenToString()
            val current = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()

            val alreadyEnabled = current.split(':').any { entry ->
                val component = ComponentName.unflattenFromString(entry)
                component != null &&
                        component.packageName == service.packageName &&
                        component.className == service.className
            }

            if (!alreadyEnabled) {
                val updated = if (current.isBlank()) flat else "$current:$flat"
                Settings.Secure.putString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updated,
                )
                Log.i(TAG, "self-enabled accessibility service: $flat")
            }

            // Without the master switch the list above is ignored.
            Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (e: Exception) {
            Log.e(TAG, "could not self-enable accessibility service", e)
            false
        }
    }
}
