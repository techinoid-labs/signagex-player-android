package com.signagex.ai.data.remote

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.mqtt.MqttClientHelper
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

/** Bounded v2 session. Unsigned legacy input never enters this dispatcher. */
/** Under EMQX's default max_packet_size (1 MB), with room for the MQTT header. */
internal const val MAX_FRAME_BYTES = 900 * 1024

class RemoteControl(private val context: Context, private val mqtt: MqttClientHelper,
    private val crypto: RemoteCrypto, private val code: () -> String?, private val capture: (Boolean, Boolean) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> android.util.Log.w("RemoteControl", "Remote operation failed: ${error.javaClass.simpleName}") })
    private val queue = Channel<JSONObject>(8)
    private val leases = Channel<JSONObject>(8)
    private val results = LinkedHashMap<String, String>()
    private val prefs = context.getSharedPreferences("remote_protocol", Context.MODE_PRIVATE)
    private var revision = prefs.getLong("revision", 0)
    private var deadline = 0L
    private var epoch = 0L
    private var controller = ""
    private var stream = ""
    private var started = 0L
    private var sequence = 0L
    private var upload = 0L
    private var download = 0L
    private var dropped = 0L
    private var high = false
    // A high-quality frame came out bigger than the broker accepts: stay on low
    // quality for the rest of this stream (the CMS re-sends "high" with every
    // lease, so the request alone would switch straight back).
    private var forceLow = false
    @Volatile private var rootCaptureAvailable = false
    private var active = false
    private var frameId = ""
    private val frames = LinkedHashMap<String, Pair<Long, String>>()
    private var rateAt = 0L
    private var rateUp = 0L
    private var rateDown = 0L
    private var upRate = 0L
    private var downRate = 0L
    private var appTx = -1L
    private var appRx = -1L
    private var appTxRate = -1L
    private var appRxRate = -1L
    private var frameKey: ByteArray? = null
    private val boot = UUID.randomUUID().toString()
    init {
        prefs.getString("active_checkpoint", null)?.let { saved ->
            try {
                val json = JSONObject(saved)
                com.signagex.ai.data.diagnostics.ConnectivityHistory.remoteSession(mapOf(
                    "stream_id" to json.optString("stream_id"), "complete" to "false", "reason" to "process_restarted",
                    "upload_bytes" to json.optLong("upload_bytes").toString(), "download_bytes" to json.optLong("download_bytes").toString()))
                prefs.edit().remove("active_checkpoint").apply()
            } catch (_: Exception) {}
        }
        scope.launch { for (message in queue) execute(message) }
        scope.launch { for (message in leases) accept(message) }
        scope.launch {
            while (isActive) {
                delay(1000)
                synchronized(this@RemoteControl) { if (active && SystemClock.elapsedRealtime() >= deadline) stop("expired") }
            }
        }
    }
    fun receive(envelope: JSONObject, retained: Boolean) {
        if (!retained && envelope.toString().length <= 20000) leases.trySend(envelope)
    }
    @Synchronized private fun accept(envelope: JSONObject) {
        try {
            val encoded = envelope.getString("data")
            require(encoded.length <= 16384)
            val publicKey = BuildConfig.REMOTE_VIEW_PUBLIC_KEY
            if (publicKey.isBlank()) return
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(publicKey, Base64.DEFAULT))))
            verifier.update(encoded.toByteArray(Charsets.UTF_8))
            if (!verifier.verify(Base64.decode(envelope.getString("signature"), Base64.DEFAULT))) return
            val p = crypto.openEnvelope(encoded)
            val now = System.currentTimeMillis()
            require(p.getInt("protocol") == 2 && p.getString("player_code") == code())
            require(p.getLong("issued_at") <= now + 5000 && p.getLong("expires_at") > now && p.getLong("expires_at") <= now + 35000)
            if (p.getLong("revision") <= revision) {
                results[p.optString("command_id")]?.let { ack(p, it) }
                return
            }
            val nextKey = crypto.unwrap(p.getString("wrapped_key"))
            revision = p.getLong("revision")
            if (!prefs.edit().putLong("revision", revision).commit()) return
            val nextStream = p.getString("stream_id")
            if (nextStream != stream) {
                if (active) stop("replaced")
                stream = nextStream; started = SystemClock.elapsedRealtime(); sequence = 0; upload = 0; download = 0; dropped = 0
                forceLow = false
                rateAt = started; rateUp = 0; rateDown = 0; upRate = 0; downRate = 0; appTx = -1; appRx = -1; appTxRate = -1; appRxRate = -1; frames.clear()
            }
            frameKey = nextKey
            download += envelope.toString().toByteArray(Charsets.UTF_8).size
            epoch = p.getLong("controller_epoch"); controller = p.optString("controller")
            deadline = SystemClock.elapsedRealtime() + (p.getLong("lease_until") - now).coerceIn(0, 30000)
            val wants = p.getInt("viewers") > 0 && deadline > SystemClock.elapsedRealtime()
            high = p.optString("quality") == "high" && !forceLow
            if (!wants) stop("last_viewer_left") else {
                active = true
                scope.launch(Dispatchers.Main) { capture(true, high) }
            }
            if (p.has("input")) {
                if (!queue.trySend(p).isSuccess) ack(p, "busy")
            } else ack(p, "accepted")
        } catch (_: Exception) { /* Reject invalid/unsigned/expired input without logging text. */ }
    }
    private suspend fun execute(p: JSONObject) {
        val input = p.optJSONObject("input") ?: return
        val dimensions = geometry()
        val permitted = synchronized(this) {
            active && deadline > SystemClock.elapsedRealtime() && p.getLong("expires_at") > System.currentTimeMillis() &&
                p.getLong("controller_epoch") == epoch && p.optString("session_id") == controller && p.optString("stream_id") == stream
        }
        if (!permitted) { ack(p, "expired"); return }
        if (input.optString("action") in listOf("click", "scroll", "long_press")) {
            val valid = synchronized(this) { frames[input.optString("frame_id")]?.let {
                SystemClock.elapsedRealtime() - it.first <= 5000 && it.second == dimensions.third
            } ?: false }
            if (!valid) { ack(p, "stale_frame"); return }
        }
        try {
            val action = input.optString("action")
            if (action in listOf("resume_player", "restart_player", "reboot_device")) {
                if (action != "resume_player" && (!input.optBoolean("confirmed") || !rootCaptureAvailable)) { ack(p, "permission_required"); return }
                ack(p, RemoteRecovery.execute(context, action, rootCaptureAvailable))
                return
            }
            if (input.optString("action") == "send_text") {
                androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(context).sendBroadcast(android.content.Intent(com.signagex.ai.data.mqtt.MqttMessageManager.SUPPRESS_KEY_TRIGGERS))
            }
            ack(p, RemoteInput.execute(context, input, dimensions.first, dimensions.second))
        } catch (e: Exception) { ack(p, if (e is TimeoutCancellationException) "timeout" else "unsupported_or_invalid") }
    }
    private fun geometry(): Triple<Int, Int, String> {
        val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val metrics = DisplayMetrics(); display.getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, "${metrics.widthPixels}x${metrics.heightPixels}:${display.rotation}")
    }
    @Synchronized private fun ack(p: JSONObject, result: String) {
        results[p.optString("command_id")] = result
        while (results.size > 32) results.remove(results.keys.first())
        val json = JSONObject().put("action", "remote_ack").put("protocol", 2).put("sender", "android")
            .put("command_id", p.optString("command_id")).put("session_id", p.optString("session_id"))
            .put("stream_id", p.optString("stream_id")).put("result", result).put("device_time", System.currentTimeMillis())
        frameKey?.let { key -> code()?.let {
            val encoded = crypto.seal(json, key, stream).toString()
            if (mqtt.publishRemoteEvent("$it/remote/v2/events", encoded)) upload += encoded.toByteArray(Charsets.UTF_8).size
        } }
    }
    @Synchronized fun frame(base64: String, capturedAt: Long, rootCapture: Boolean = true) {
        if (!active || SystemClock.elapsedRealtime() >= deadline) return
        rootCaptureAvailable = rootCapture
        val (width, height, geometry) = geometry()
        val now = SystemClock.elapsedRealtime()
        frameId = "$boot:${++sequence}"
        frames[frameId] = Pair(now, geometry)
        while (frames.size > 10) frames.remove(frames.keys.first())
        if (now - rateAt >= 5000) {
            upRate = (upload - rateUp) * 1000 / (now - rateAt); downRate = (download - rateDown) * 1000 / (now - rateAt)
            val tx = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
            val rx = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
            appTxRate = if (tx >= appTx && appTx >= 0) (tx - appTx) * 1000 / (now - rateAt) else -1
            appRxRate = if (rx >= appRx && appRx >= 0) (rx - appRx) * 1000 / (now - rateAt) else -1
            appTx = tx; appRx = rx
            prefs.edit().putString("active_checkpoint", JSONObject().put("stream_id", stream).put("upload_bytes", upload).put("download_bytes", download).toString()).apply()
            rateUp = upload; rateDown = download; rateAt = now
        }
        val frame = JSONObject().put("action", "image").put("sender", "android").put("protocol", 2)
            .put("img_url", base64).put("sequence", sequence).put("frame_id", frameId).put("stream_id", stream)
            .put("captured_at", capturedAt).put("capture_to_send_ms", (System.currentTimeMillis() - capturedAt).coerceAtLeast(0)).put("input_width", width).put("input_height", height)
            .put("can_tap", rootCapture || (android.os.Build.VERSION.SDK_INT in 24..33 && com.signagex.ai.data.service.GestureDispatchService.getInstance() != null))
            .put("text_mode", if (com.signagex.ai.data.service.GestureDispatchService.getInstance() != null) "replace" else "type")
            .put("can_text", rootCapture || com.signagex.ai.data.service.GestureDispatchService.getInstance() != null)
            .put("can_navigate", rootCapture || com.signagex.ai.data.service.GestureDispatchService.getInstance() != null)
            .put("can_resume", true).put("can_restart", rootCapture).put("can_reboot", rootCapture)
            .put("player_foreground", RemoteRecovery.playerForeground).put("process_id", boot)
            .put("device_boot_id", RemoteRecovery.deviceBootId ?: JSONObject.NULL)
            .put("geometry", geometry).put("quality", if (high) "high" else "low")
            .put("upload_bytes", upload).put("download_bytes", download).put("upload_bps", upRate).put("download_bps", downRate)
            .put("app_upload_bps", appTxRate).put("app_download_bps", appRxRate)
            .put("duration_ms", now - started).put("dropped_frames", dropped)
        val key = frameKey ?: return
        val bytes = crypto.seal(frame, key, stream).toString().toByteArray(Charsets.UTF_8)
        // EMQX closes the whole connection on a packet over its max_packet_size
        // (1 MB by default) - the player then logs "Connection lost (32109)
        // EOFException" and every remote-view session dropped MQTT over and
        // over. The old cap was 2 MB. Oversized frames are skipped and the
        // stream falls back to low quality instead.
        if (bytes.size > MAX_FRAME_BYTES) {
            dropped++
            if (high) { forceLow = true; high = false }
            return
        }
        if (!mqtt.publishRemoteFrame("${code()}/remote", bytes)) dropped++ else upload += bytes.size
    }
    @Synchronized fun stop(reason: String) {
        if (active) {
            val summary = JSONObject().put("action", "remote_summary").put("sender", "android").put("stream_id", stream)
                .put("upload_bytes", upload).put("download_bytes", download).put("duration_ms", SystemClock.elapsedRealtime() - started)
                .put("reason", reason).put("complete", reason == "last_viewer_left")
            prefs.edit().putString("last_summary", summary.toString()).remove("active_checkpoint").apply()
            com.signagex.ai.data.diagnostics.ConnectivityHistory.remoteSession(mapOf(
                "stream_id" to stream, "upload_bytes" to upload.toString(), "download_bytes" to download.toString(),
                "duration_ms" to (SystemClock.elapsedRealtime() - started).toString(), "dropped_frames" to dropped.toString(),
                "complete" to (reason == "last_viewer_left").toString(), "reason" to reason))
            frameKey?.let { key -> code()?.let { mqtt.publish("$it/remote/v2/events", crypto.seal(summary, key, stream).toString(), retained = false) } }
        }
        active = false; deadline = 0; rootCaptureAvailable = false
        scope.launch(Dispatchers.Main) { capture(false, high) }
    }
    fun announce() {
        code()?.let { mqtt.publish("$it/remote/v2/hello", JSONObject().put("action", "remote_hello").put("sender", "android").put("protocol", 2).put("device_key", crypto.publicKey()).toString(), retained = true) }
    }
    fun close() { stop("service_stopped"); queue.close(); leases.close(); scope.cancel() }
}
