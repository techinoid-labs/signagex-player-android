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
import java.io.File
import java.io.IOException

class ScreenCaptureManager(context: Context) {
    private var captureJob: Job? = null
    val isRunning: Boolean get() = captureJob?.isActive == true
    @Volatile var mode: RemoteViewMode = RemoteViewMode.LOW

    private val cacheDir: File = context.cacheDir


    private var onScreenshotCaptured: IScreenshotListener? = null
    fun setOnScreenshotCapturedListener(listener: IScreenshotListener) {
        this.onScreenshotCaptured = listener
    }

    interface IScreenshotListener {
        fun onCaptured(base64: String, capturedAt: Long)
    }

    fun start(intervalMillis: Long, onFailure: suspend (String) -> Unit) {
        captureJob?.cancel()
        captureJob = CoroutineScope(Dispatchers.IO).launch {
            var previous: Bitmap? = null
            var previousMode: RemoteViewMode? = null
            var lastSent = 0L
            try {
                while (isActive) {
                    val capturedAt = System.currentTimeMillis()
                    val bitmap = captureRootFrame()
                    val frameMode = mode
                    if (previousMode != frameMode || previous == null || !bitmap.sameAs(previous) || android.os.SystemClock.elapsedRealtime() - lastSent >= 2000) {
                        lastSent = android.os.SystemClock.elapsedRealtime()
                        convertBitmapToBase64(bitmap, frameMode)?.let { onScreenshotCaptured?.onCaptured(it, capturedAt) }
                    }
                    previous?.recycle()
                    previous = bitmap
                    previousMode = frameMode
                    delay(intervalMillis)
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                onFailure("Root screen capture timed out after 5 seconds")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e.message ?: "Root screen capture failed")
            } finally {
                previous?.recycle()
            }
        }
    }

    /**
     * One frame of the rendered screen through root `screencap` — what viewers see, video
     * planes included. Throws when the device is not rooted or the capture fails/times out.
     * Shared by remote view and proof-of-play screenshots.
     */
    suspend fun captureRootFrame(): Bitmap {
        val file = File.createTempFile("remote-capture-", ".png", cacheDir)
        return try {
            // No interactive stdin: a rejected su cannot leave us writing to a dead pipe.
            val path = "'" + file.absolutePath.replace("'", "'\"'\"'") + "'"
            val exit = CaptureProcess.run(
                ProcessBuilder("su", "-c", "screencap -p $path").start(), 5_000L
            )
            check(exit == 0) { "Root screencap exited with code $exit" }
            BitmapFactory.decodeFile(file.absolutePath)
                ?: error("Root screencap produced no valid image")
        } finally {
            file.delete()
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        onScreenshotCaptured = null
    }

    fun convertBitmapToBase64(bitmap: Bitmap, frameMode: RemoteViewMode = mode): String? {
        val (width, height) = frameMode.dimensions(bitmap.width, bitmap.height)
        val scaled = if (width == bitmap.width && height == bitmap.height) bitmap
            else Bitmap.createScaledBitmap(bitmap, width, height, true)
        return try {
            ByteArrayOutputStream().use { output ->
                if (!scaled.compress(JPEG, frameMode.jpegQuality, output)) return null
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        } catch (e: IOException) {
            android.util.Log.w("ScreenCaptureManager", "Remote view encoding failed", e)
            null
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
