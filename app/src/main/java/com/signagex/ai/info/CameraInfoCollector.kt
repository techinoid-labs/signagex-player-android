package com.signagex.ai.info

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

class CameraInfoCollector(private val context: Context) {

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    fun getCameraDetails(callback: (String) -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

        cameraManager.registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                callback("Camera $cameraId is available")
            }

            override fun onCameraUnavailable(cameraId: String) {
                callback("Camera $cameraId is unavailable")
            }
        }, handler)
    }
}
