package com.signagex.ai.data.screencapture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat.JPEG
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

class ScreenCaptureManager(context: Context) {
    private var captureJob: Job? = null

    private val cacheDir: File? = context.getExternalFilesDir(null)
    private val screenshotFile: File = File(cacheDir, "screenshot.png")

    private var lastBitmap: Bitmap? = null

    private var onScreenshotCaptured: IScreenshotListener? = null
    fun setOnScreenshotCapturedListener(listener: IScreenshotListener) {
        this.onScreenshotCaptured = listener
    }

    interface IScreenshotListener {
        fun onCaptured(base64: String)
    }

    fun start(intervalMillis: Long) {
        captureJob?.cancel()
        lastBitmap = null

        captureJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                takeScreenshot(screenshotFile)
                delay(intervalMillis)
            }
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        onScreenshotCaptured = null
        lastBitmap = null
    }

    private fun takeScreenshot(screenshotFile: File) {
        try {
            val process = Runtime.getRuntime().exec("su")
            val outputStream = DataOutputStream(process.outputStream)

            outputStream.writeBytes("screencap -p ${screenshotFile.absolutePath}\n")
            outputStream.writeBytes("exit\n")

            outputStream.flush()
            process.waitFor()

            if (screenshotFile.exists() && screenshotFile.length() > 0) {
                val bitmap = BitmapFactory.decodeFile(screenshotFile.absolutePath) ?: return

                if (hasBitmapChanged(currentBitmap = bitmap)) {
                    val base64 = convertBitmapToBase64(bitmap)
                    base64?.let { onScreenshotCaptured?.onCaptured(base64) }
                }

                this.lastBitmap = bitmap
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun convertBitmapToBase64(bitmap: Bitmap, quality: Int = 80): String? {
        val arrayOutputStream = ByteArrayOutputStream()

        try {
            // Ensure quality is within valid range (0-100)
            val validQuality = quality.coerceIn(0, 100)
            bitmap.compress(JPEG, validQuality, arrayOutputStream)
            val base64 = Base64.encodeToString(arrayOutputStream.toByteArray(), Base64.DEFAULT)
            arrayOutputStream.close()
            return base64
        } catch (e: IOException) {
            e.printStackTrace()
            return null
        }
    }

    private fun hasBitmapChanged(currentBitmap: Bitmap): Boolean {
        return lastBitmap?.let { !it.sameAs(currentBitmap) } ?: true
    }

}


