package com.signagex.ai.data.pop

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import androidx.annotation.RequiresApi
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.screencapture.ScreenCaptureManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Proof-of-play screenshots (docs/PLAYER_PROOF_OF_PLAY_V2.md §4): on request
 * (`capture_proof_screenshot`) and on a persisted timer (`proof_screenshot_schedule`).
 *
 * Capture order, chosen for unattended kiosks where nobody can confirm a MediaProjection
 * consent dialog:
 *  1. root `screencap` via [ScreenCaptureManager.captureRootFrame] — the rendered screen;
 *  2. PixelCopy of the player window (API 26+) — no permission needed, and video renders into a
 *     TextureView here, so it is part of the window;
 *  3. drawing the window's view tree (API < 26) — video may come out black.
 *
 * Every failure is logged and swallowed: a screenshot must never disturb playback.
 */
@Singleton
class ProofScreenshotManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharedPrefsHelper: SharedPrefsHelper,
    private val popKeyStore: PopKeyStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val captureManager = ScreenCaptureManager(context)
    private val captureMutex = Mutex()
    private val scheduleLock = Any()
    private var scheduleJob: Job? = null

    @Volatile
    private var rootUnavailable = false

    @Volatile
    private var resumedActivity: WeakReference<Activity>? = null

    init {
        (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    resumedActivity = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivity?.get() === activity) resumedActivity = null
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            }
        )
    }

    /** `capture_proof_screenshot`: one capture now, answered with [requestId]. */
    fun captureOnRequest(requestId: String?, campaignId: String?) {
        scope.launch { captureAndUpload(REASON_REQUESTED, requestId, campaignId) }
    }

    /**
     * `proof_screenshot_schedule`. [intervalMinutes] 0 stops the timer. The schedule is
     * persisted and resumed by [restoreSchedule] after a restart, until [untilIso] passes.
     */
    fun applySchedule(intervalMinutes: Int, untilIso: String?, campaignId: String?) {
        if (intervalMinutes <= 0) {
            Log.i(TAG, "Proof screenshot schedule stopped")
            prefs.edit().remove(KEY_SCHEDULE).apply()
            cancelSchedule()
            return
        }
        val untilMs = ContentPopQueue.parseIsoUtc(untilIso)
        if (untilIso != null && untilMs == null) {
            Log.w(TAG, "Proof screenshot schedule: unreadable until '$untilIso' — running until stopped")
        }
        val schedule = Schedule(intervalMinutes.coerceAtLeast(MIN_INTERVAL_MINUTES), untilMs, campaignId)
        prefs.edit().putString(KEY_SCHEDULE, gson.toJson(schedule)).apply()
        startSchedule(schedule)
    }

    /** Resumes a persisted schedule; call once at service start. */
    fun restoreSchedule() {
        val schedule = try {
            gson.fromJson(prefs.getString(KEY_SCHEDULE, null), Schedule::class.java)
        } catch (e: Exception) {
            null
        } ?: return
        startSchedule(schedule)
    }

    private fun startSchedule(schedule: Schedule) {
        synchronized(scheduleLock) {
            scheduleJob?.cancel()
            if (isExpired(schedule)) {
                Log.i(TAG, "Proof screenshot schedule already ended")
                prefs.edit().remove(KEY_SCHEDULE).apply()
                return
            }
            Log.i(TAG, "Proof screenshots every ${schedule.intervalMinutes} min until ${schedule.untilMs}")
            scheduleJob = scope.launch {
                while (isActive) {
                    delay(schedule.intervalMinutes * 60_000L)
                    if (isExpired(schedule)) {
                        prefs.edit().remove(KEY_SCHEDULE).apply()
                        Log.i(TAG, "Proof screenshot schedule ended")
                        break
                    }
                    captureAndUpload(REASON_INTERVAL, null, schedule.campaignId)
                }
            }
        }
    }

    private fun cancelSchedule() = synchronized(scheduleLock) {
        scheduleJob?.cancel()
        scheduleJob = null
    }

    private fun isExpired(s: Schedule): Boolean {
        val until = s.untilMs ?: return false
        return System.currentTimeMillis() >= until
    }

    private suspend fun captureAndUpload(reason: String, requestId: String?, campaignId: String?) {
        try {
            captureMutex.withLock {
                val playerCode = sharedPrefsHelper.getString(SharedPrefsHelper.PREF_DEVICE_CODE)
                if (playerCode.isNullOrBlank()) {
                    Log.w(TAG, "Proof screenshot skipped: player_code missing")
                    return
                }
                val bitmap = captureScreen() ?: run {
                    Log.w(TAG, "Proof screenshot: no capture method worked ($reason)")
                    return
                }
                val jpeg: ByteArray? = try {
                    encodeJpeg(bitmap)
                } finally {
                    bitmap.recycle()
                }
                if (jpeg == null) {
                    Log.w(TAG, "Proof screenshot: could not encode under ${MAX_BYTES / 1024} KB")
                    return
                }
                upload(playerCode, jpeg, reason, requestId, campaignId)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Proof screenshot failed ($reason)", t)
        }
    }

    // ---- capture --------------------------------------------------------------------------

    private suspend fun captureScreen(): Bitmap? {
        if (!rootUnavailable) {
            try {
                return captureManager.captureRootFrame()
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "Root screencap timed out; using the window instead")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                rootUnavailable = true
                Log.i(TAG, "Root screencap unavailable (${e.message}); using the window")
            }
        }
        val activity = resumedActivity?.get() ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pixelCopy(activity)
        } else {
            drawWindow(activity)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun pixelCopy(activity: Activity): Bitmap? = withContext(Dispatchers.Main) {
        val window = activity.window ?: return@withContext null
        val decor = window.decorView
        if (decor.width <= 0 || decor.height <= 0) return@withContext null
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val ok = withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                try {
                    PixelCopy.request(window, bitmap, { result ->
                        if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                    }, Handler(Looper.getMainLooper()))
                } catch (e: Exception) {
                    Log.w(TAG, "PixelCopy failed: ${e.message}")
                    if (cont.isActive) cont.resume(false)
                }
            }
        } == true
        // Not recycled on failure: after a timeout PixelCopy may still be writing into it.
        if (ok) bitmap else null
    }

    private suspend fun drawWindow(activity: Activity): Bitmap? = withContext(Dispatchers.Main) {
        val decor = activity.window?.decorView ?: return@withContext null
        if (decor.width <= 0 || decor.height <= 0) return@withContext null
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        bitmap
    }

    /** ≤ [MAX_EDGE] px on the long side, JPEG ≤ [MAX_BYTES]; null when it cannot get there. */
    private fun encodeJpeg(source: Bitmap): ByteArray? {
        val longSide = maxOf(source.width, source.height)
        val scaled = if (longSide > MAX_EDGE) {
            val f = MAX_EDGE.toFloat() / longSide
            Bitmap.createScaledBitmap(
                source,
                (source.width * f).toInt().coerceAtLeast(1),
                (source.height * f).toInt().coerceAtLeast(1),
                true,
            )
        } else source
        try {
            var quality = 85
            while (quality >= 40) {
                val bytes = ByteArrayOutputStream().use { out ->
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
                    out.toByteArray()
                }
                if (bytes.size <= MAX_BYTES) return bytes
                quality -= 15
            }
            return null
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }

    // ---- upload ---------------------------------------------------------------------------

    private suspend fun upload(
        playerCode: String,
        jpeg: ByteArray,
        reason: String,
        requestId: String?,
        campaignId: String?,
    ) {
        val imageSha = PopSigning.sha256Hex(jpeg)
        for (attempt in 1..MAX_ATTEMPTS) {
            val key = popKeyStore.ensureKey(playerCode)
            val ts = System.currentTimeMillis() / 1000
            val parts = mutableListOf(
                MultipartBody.Part.createFormData("player_code", playerCode),
                MultipartBody.Part.createFormData("reason", reason),
            )
            if (key != null) {
                parts += MultipartBody.Part.createFormData("ts", ts.toString())
                parts += MultipartBody.Part.createFormData(
                    "signature", PopSigning.sign(key, ts, playerCode, imageSha),
                )
            }
            requestId?.let { parts += MultipartBody.Part.createFormData("request_id", it) }
            campaignId?.let { parts += MultipartBody.Part.createFormData("campaign_id", it) }
            parts += MultipartBody.Part.createFormData(
                "image", "proof.jpg", jpeg.toRequestBody(JPEG),
            )

            val code = try {
                Repository.apiService.uploadProofScreenshot(parts).execute().code()
            } catch (e: Exception) {
                Log.w(TAG, "Proof screenshot upload error: ${e.message}")
                null
            }
            when {
                code == 201 || code == 200 -> {
                    Log.i(TAG, "Proof screenshot uploaded ($reason, ${jpeg.size / 1024} KB, signed=${key != null})")
                    return
                }
                code == 400 || code == 413 -> {
                    Log.e(TAG, "Proof screenshot rejected: HTTP $code")
                    return
                }
                code == 401 -> popKeyStore.onUnauthorized()
                else -> Log.w(TAG, "Proof screenshot upload failed: HTTP $code (attempt $attempt)")
            }
            if (attempt < MAX_ATTEMPTS) delay(RETRY_DELAY_MS * attempt)
        }
        Log.e(TAG, "Proof screenshot not uploaded after $MAX_ATTEMPTS attempts ($reason)")
    }

    private data class Schedule(
        @SerializedName("interval_minutes") val intervalMinutes: Int,
        @SerializedName("until_ms") val untilMs: Long?,
        @SerializedName("campaign_id") val campaignId: String?,
    )

    companion object {
        private const val TAG = "ProofScreenshot"
        private const val PREFS_NAME = "signagex.pop.screenshots"
        private const val KEY_SCHEDULE = "schedule"
        const val REASON_REQUESTED = "requested"
        const val REASON_INTERVAL = "interval"
        private const val MIN_INTERVAL_MINUTES = 1
        private const val MAX_EDGE = 1280
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 20_000L
        private val JPEG = "image/jpeg".toMediaType()
    }
}
