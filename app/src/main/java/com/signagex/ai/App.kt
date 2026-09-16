package com.signagex.ai

import android.app.Application
import android.content.ComponentName
import com.signagex.ai.data.service.GestureDispatchService
import com.signagex.ai.utils.SecureSettingsHelper
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class App : Application() {

    override fun onCreate() {
        super.onCreate()

        // SGX-FTV: re-arm our accessibility service on every process start. Fire OS has no UI
        // to enable it, and the platform wipes the Settings.Secure entry whenever the package
        // is force-stopped, so without this remote control dies on the first crash or update
        // and needs a laptop on the customer's LAN. No-op unless WRITE_SECURE_SETTINGS was
        // granted once over ADB — see SecureSettingsHelper.
        SecureSettingsHelper.ensureAccessibilityServiceEnabled(
            this, ComponentName(this, GestureDispatchService::class.java)
        )
    }
}
