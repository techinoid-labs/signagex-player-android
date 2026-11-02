package com.signagex.ai.info

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.signagex.ai.data.model.DeviceResolution

class DeviceInfoCollector(private val context: Context) {

    fun getDeviceModel(): String? {
        val manufacturer = Build.MANUFACTURER
        val model = Build.MODEL

        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            capitalizeString(model)
        } else {
            "${capitalizeString(manufacturer)} $model"
        }
    }

    private fun capitalizeString(str: String?): String {
        return str?.takeIf { it.isNotEmpty() }?.let {
            it.first().uppercaseChar() + it.substring(1)
        } ?: ""
    }

    fun getDeviceResolution(): DeviceResolution {
        val displayMetrics = DisplayMetrics()
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(displayMetrics)

        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels
        val densityDpi = displayMetrics.densityDpi
        val navigationBarHeight = getNavigationBarHeight()
        val statusBarHeight = getStatusBarHeight()

        // uncomment later
        val width = screenWidth
        val height = screenHeight /*+ navigationBarHeight + statusBarHeight*/

        return DeviceResolution(
            width,
            height,
            densityDpi = densityDpi
        )
    }

    private fun getNavigationBarHeight(): Int {
        val resources = context.resources
        val resourceId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }

    private fun getStatusBarHeight(): Int {
        val resources = context.resources
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }
}
