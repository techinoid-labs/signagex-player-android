package com.signagex.ai

import android.app.Application
import android.content.ComponentName
import android.util.Log
import com.signagex.ai.data.downloader.DownloadManagerHelper
import com.signagex.ai.data.service.GestureDispatchService
import com.signagex.ai.utils.SecureSettingsHelper
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        com.signagex.ai.data.diagnostics.IncidentReporter.install(this)
        com.signagex.ai.data.diagnostics.ConnectivityHistory.install(this)

        // SGX-FTV: re-arm our accessibility service on every process start. Fire OS has no UI
        // to enable it, and the platform wipes the Settings.Secure entry whenever the package
        // is force-stopped, so without this remote control dies on the first crash or update
        // and needs a laptop on the customer's LAN. No-op unless WRITE_SECURE_SETTINGS was
        // granted once over ADB — see SecureSettingsHelper.
        SecureSettingsHelper.ensureAccessibilityServiceEnabled(
            this, ComponentName(this, GestureDispatchService::class.java)
        )

        // SGX-057: a download that finished while the app was dead has no receiver and no
        // poller to rename it, so its file would stay at its `.part` path and the campaign
        // would render an empty zone. Catch those on the way up, and bin sidecars the system
        // no longer has a row for.
        Thread {
            try {
                DownloadManagerHelper.sweepCompletedDownloads(this)
                DownloadManagerHelper.cleanupOrphanedParts(this)
            } catch (e: Exception) {
                Log.e("App", "Startup download sweep failed: ${e.message}", e)
            }
        }.start()
    }
}
