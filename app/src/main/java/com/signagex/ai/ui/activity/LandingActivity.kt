package com.signagex.ai.ui.activity

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.signagex.ai.R
import com.signagex.ai.data.service.MqttClientService.Companion.isAccessibilityServiceEnabled
import com.signagex.ai.ui.player.PlayerActivity
import com.signagex.ai.utils.OverlayPermissionHelper
import com.signagex.ai.utils.RootUtil
import com.signagex.ai.utils.Utils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class LandingActivity : AppCompatActivity() {
    private val asyncScope = CoroutineScope(Dispatchers.IO + Job())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.splalsh_screen)
        com.signagex.ai.data.settings.BrandingLogo.apply(findViewById(R.id.brandLogo))
        // Turn the screen on and keep it awake from the very first activity, so the
        // display is never asleep during the splash → player transition on boxes with a
        // very short screen_off_timeout.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        setFullScreenMode()
    }

    override fun onResume() {
        super.onResume()

        // SGX-020: Use the shared Utils.isFireTVDevice() instead of the duplicate local method
        if (Utils.isFireTVDevice(this)) {
            Log.i("LandingActivity", "firestick detected ...")
            openMainActivity()
            return
        }

        if (hasOverlayPermission(this)) {
            Log.i("LandingActivity", "overlay permissions already have")
            continueAfterOverlayPermission()
        } else {
            // Rooted devices: grant the overlay permission silently via su. Non-rooted
            // devices fall back to the user-facing settings screen (unchanged behaviour).
            Log.i("LandingActivity", "overlay permission missing — attempting root grant")
            asyncScope.launch {
                val grantedViaRoot =
                    OverlayPermissionHelper.grantWithRootIfPossible(this@LandingActivity)
                withContext(Dispatchers.Main) {
                    if (grantedViaRoot) {
                        Log.i("LandingActivity", "overlay permission granted via root shell")
                        continueAfterOverlayPermission()
                    } else {
                        Log.i("LandingActivity", "device not rooted — asking the user for overlay")
                        overlayPermissionPopup()
                    }
                }
            }
        }
    }

    /** Root check drives whether accessibility (used for screenshots on non-rooted devices) is needed. */
    private fun continueAfterOverlayPermission() {
        asyncScope.launch {
            val status = RootUtil.requestRoot()
            if (!status) {
                val canAccessAccessibility = !isAccessibilityServiceEnabled(this@LandingActivity)
                if (canAccessAccessibility) accessibilityPopup()
                else openMainActivity()
            } else openMainActivity()
        }
    }

    // SGX-020: Removed duplicate isFireTVDevice() — use Utils.isFireTVDevice() instead

    private fun openMainActivity() {
        Handler(Looper.getMainLooper()).postDelayed({
            val intent = Intent(this, PlayerActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)

            finish()
        }, 3000)

    }

    private fun hasOverlayPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    private val REQUEST_CODE_OVERLAY_PERMISSION = 1001

    private var overlayDialog: AlertDialog? = null

    /**
     * Explains the overlay permission before throwing the user at the system settings screen.
     *
     * Only reached on a NON-rooted device: a rooted box has already had the app-op set
     * silently by [OverlayPermissionHelper.grantWithRootIfPossible] and never sees this.
     * The settings screen on its own is confusing — it opens on a bare toggle with no hint
     * of who asked or why — so the flow is popup first, then settings on the user's tap.
     *
     * onResume() re-runs this whole check every time the activity comes back (including the
     * return trip from settings), so the dialog is guarded on being already up; without that
     * the user would stack a new dialog on top of the old one on every resume.
     */
    private fun overlayPermissionPopup() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || hasOverlayPermission(this)) return
        if (overlayDialog?.isShowing == true) return

        runOnUiThread {
            overlayDialog = AlertDialog.Builder(this).apply {
                setTitle("Display Over Other Apps")
                setMessage(
                    "SignageX needs the \"Display over other apps\" permission to keep your " +
                            "content on screen.\n\nTap Allow, then switch SignageX on in the " +
                            "settings screen that opens."
                )
                // The player cannot run without it, so there is no dismiss path that leads
                // anywhere — back/outside taps would just leave a blank splash behind.
                setCancelable(false)
                setPositiveButton("Allow") { dialog, _ ->
                    dialog.dismiss()
                    openOverlaySettings()
                }
            }.create()
            overlayDialog?.show()
        }
    }

    private fun openOverlaySettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || hasOverlayPermission(this)) return

        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        intent.data = Uri.parse("package:$packageName")
        try {
            startActivityForResult(intent, REQUEST_CODE_OVERLAY_PERMISSION)
        } catch (e: ActivityNotFoundException) {
            // Stripped ROMs on some signage boxes ship no overlay settings activity at all.
            // Throwing here used to take the splash down; provisioning has to cover it instead.
            Log.e(
                "LandingActivity",
                "no overlay settings screen on this ROM — grant it over ADB: " +
                        "appops set $packageName SYSTEM_ALERT_WINDOW allow",
                e
            )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setFullScreenMode()
        }
    }

    private fun accessibilityPopup() {
        runOnUiThread(Runnable {
            val dialog = AlertDialog.Builder(this).apply {
                setTitle("Accessibility Permission")
                setMessage("Allow accessibility for remote-control and screenshot features, or continue to playback without it.")
                setPositiveButton("Allow") { dialog, _ ->
                    dialog.dismiss()
                    val intent = Intent(ACTION_ACCESSIBILITY_SETTINGS)
                    try {
                        startActivityForResult(intent, 0)
                    } catch (e: ActivityNotFoundException) {
                        Log.w("LandingActivity", "Accessibility settings unavailable; continuing playback", e)
                        openMainActivity()
                    }
                }
                setNegativeButton("Continue playback") { dialog, _ ->
                    dialog.dismiss()
                    openMainActivity()
                }
                setOnCancelListener { openMainActivity() }
            }.create()
            dialog.show()

        })

    }

    override fun onDestroy() {
        overlayDialog?.dismiss()
        overlayDialog = null
        super.onDestroy()
    }

    private fun setFullScreenMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            or View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }
}
