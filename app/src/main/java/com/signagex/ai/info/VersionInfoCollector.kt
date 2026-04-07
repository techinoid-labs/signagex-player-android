package com.signagex.ai.info

import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.WebView

class VersionInfoCollector(private val context: Context) {

    companion object {
        private const val TAG = "VersionInfoCollector"
        private const val DEFAULT_WEBVIEW_VERSION = "1.2.3"
        private val WEBVIEW_PACKAGE_NAMES = listOf(
            "com.google.android.webview",
            "com.android.webview",
            "com.android.chrome"
        )
    }

    fun getAndroidVersion(): String = Build.VERSION.RELEASE

    fun getWebViewVersion(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage()?.versionName ?: "Unknown"
        } else {
            getWebViewVersionLegacy()
        }
    }

    private fun getWebViewVersionLegacy(): String {
        for (packageName in WEBVIEW_PACKAGE_NAMES) {
            try {
                val packageInfo = context.packageManager.getPackageInfo(packageName, 0)
                return packageInfo.versionName ?: DEFAULT_WEBVIEW_VERSION
            } catch (e: Exception) {
                Log.d(TAG, "Failed to get WebView version from $packageName", e)
            }
        }
        return DEFAULT_WEBVIEW_VERSION
    }

    fun getPlayerVersion(): String {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            "Version: ${packageInfo.versionName}"
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get player version", e)
            "Version info not available"
        }
    }

    fun getSystemVersion(): String {
        return "Android Version: ${Build.VERSION.RELEASE} (SDK: ${Build.VERSION.SDK_INT})"
    }
}
