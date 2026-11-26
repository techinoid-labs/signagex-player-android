package com.signagex.ai.data.diagnostics

import android.os.Build
import android.util.Log
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.repository.Repository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CMS Events tab → "Request debug log" (`action_send_logs`): hands this player's own log to the
 * backend (`POST player-diagnostics/upload`), as the Linux player does with its log file.
 *
 * Android keeps no log file of its own, so the upload is the app's logcat buffer (an app can
 * only read its own lines) with a short header. The backend accepts up to 16 MB; the log is
 * cut to the newest [MAX_BYTES] so a long-running box never sends more than the Linux cap.
 */
object DiagnosticLogUploader {
    private const val TAG = "DiagnosticLogUploader"
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val TEXT = "text/plain".toMediaType()

    /** Result of one upload: [ok], or the reason it failed. */
    data class Result(val ok: Boolean, val message: String)

    fun upload(playerCode: String, macAddress: String, reason: String = "manual"): Result {
        if (playerCode.isBlank() || macAddress.isBlank()) {
            return Result(false, "player identity unavailable")
        }
        val log = try {
            collect()
        } catch (e: Exception) {
            Log.e(TAG, "could not read the log", e)
            return Result(false, "could not read the log: ${e.message}")
        }
        val parts = listOf(
            MultipartBody.Part.createFormData("player_code", playerCode),
            MultipartBody.Part.createFormData("mac_address", macAddress),
            MultipartBody.Part.createFormData("reason", reason),
            MultipartBody.Part.createFormData(
                "file", "signagex_debug.log", log.toRequestBody(TEXT),
            ),
        )
        return try {
            val code = Repository.apiService.uploadDiagnosticLog(parts).execute().code()
            if (code == 200 || code == 201) {
                Log.i(TAG, "diagnostic log uploaded (${log.size / 1024} KB)")
                Result(true, "uploaded ${log.size / 1024} KB")
            } else {
                Log.w(TAG, "diagnostic log upload failed: HTTP $code")
                Result(false, "HTTP $code")
            }
        } catch (e: Exception) {
            Log.w(TAG, "diagnostic log upload error: ${e.message}")
            Result(false, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Header plus the newest part of this app's logcat buffer. */
    private fun collect(): ByteArray {
        val header = buildString {
            append("SignageX Android player ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
            append("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
            append("Collected: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}\n\n")
        }.toByteArray()
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime")
            .redirectErrorStream(true)
            .start()
        val body = process.inputStream.use { it.readBytes() }
        runCatching { process.waitFor() }
        val room = MAX_BYTES - header.size
        val tail = if (body.size > room) body.copyOfRange(body.size - room, body.size) else body
        return header + tail
    }
}
