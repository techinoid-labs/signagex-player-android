package com.signagex.ai.ui.activity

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
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.signagex.ai.R
import com.signagex.ai.data.service.MqttClientService.Companion.isAccessibilityServiceEnabled
import com.signagex.ai.ui.player.PlayerActivity
import com.signagex.ai.utils.RootUtil
import com.signagex.ai.utils.Utils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@AndroidEntryPoint
class LandingActivity : AppCompatActivity() {
    private val asyncScope = CoroutineScope(Dispatchers.IO + Job())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.splalsh_screen)
        setFullScreenMode()
    }

    @RequiresApi(Build.VERSION_CODES.M)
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
            asyncScope.launch {
                val status = RootUtil.requestRoot()
                if (!status) {
                    val canAccessAccessibility =
                        !isAccessibilityServiceEnabled(this@LandingActivity)
                    if (canAccessAccessibility) accessibilityPopup()
                    else openMainActivity()
                } else openMainActivity()
            }
        } else {
            Log.i("LandingActivity", "checking overlay permissions")
            requestOverlayPermission(this)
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

    private fun requestOverlayPermission(context: Context) {
        if (!hasOverlayPermission(context)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            intent.data = Uri.parse("package:${context.packageName}")
            startActivityForResult(intent, REQUEST_CODE_OVERLAY_PERMISSION)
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
                setMessage("Please allow the app to capture screenshot, If you cancel you will not use screenshots feature.")
                setPositiveButton("Allow") { dialog, _ ->
                    dialog.dismiss()
                    val intent = Intent(ACTION_ACCESSIBILITY_SETTINGS)
                    try {
                        startActivityForResult(intent, 0)
                    } catch (e: Exception) {
                    }
                }
            }.create()
            dialog.show()

        })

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
