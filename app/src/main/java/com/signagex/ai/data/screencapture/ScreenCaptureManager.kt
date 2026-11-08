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

/**
 * The largest image (as base64) that still fits the broker's 1 MB packet once
 * it is wrapped and encrypted (x4/3 again, plus a little JSON).
 */
internal const val MAX_FRAME_BASE64 = 700_000
/** Lowest JPEG quality used to make a frame fit; below it the frame is sent as is (and skipped if too big). */
internal const val MIN_FIT_QUALITY = 40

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
            // A frame is published base64 inside an encrypted, base64 envelope
            // (~1.8x the JPEG), and the broker drops the connection on a packet
            // over 1 MB. A detailed 1920 px High frame at quality 80 can pass
            // that, so it is re-encoded at the SAME resolution with a lower JPEG
            // quality until it fits: High stays full-size and sharp.
            var quality = frameMode.jpegQuality
            var encoded: String
            while (true) {
                encoded = ByteArrayOutputStream().use { output ->
                    if (!scaled.compress(JPEG, quality, output)) return null
                    Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                }
                if (encoded.length <= MAX_FRAME_BASE64 || quality <= MIN_FIT_QUALITY) break
                quality -= 8
            }
            encoded
        } catch (e: IOException) {
            android.util.Log.w("ScreenCaptureManager", "Remote view encoding failed", e)
            null
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
