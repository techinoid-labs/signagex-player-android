package com.signagex.ai.data.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.utils.TimeFormats
import org.eclipse.paho.client.mqttv3.MqttException
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/** Retains recent evidence locally, independently of the acknowledged delivery outbox. */
class ConnectivityJournal(directory: File, capacity: Int = 100) {
    private val history = IncidentStore(File(directory, "history"), capacity)
    private val outbox = IncidentStore(File(directory, "outbox"), minOf(capacity, 50))
    fun record(event: IncidentReport) {
        require(com.google.gson.Gson().toJson(event).toByteArray(Charsets.UTF_8).size <= 8192) {
            "Connectivity event exceeds 8 KiB limit"
        }
        history.save(event)
        outbox.save(event)
    }
    fun history(): List<IncidentReport> = history.pending()
    fun flush(topic: String, now: Long, publish: (String, () -> Unit, () -> Unit) -> Unit) =
        outbox.flush(topic, now, maxReports = 5, publish = publish)
}

object ConnectivityHistory {
    private lateinit var context: Context
    private lateinit var journal: ConnectivityJournal
    private val session = UUID.randomUUID().toString()
    private val dropped = AtomicLong()
    private val flushQueued = AtomicBoolean()
    private val limiter = ConnectivityRateLimit()
    // Never run disk I/O on a caller or allocate an unbounded executor queue.
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(16),
        java.util.concurrent.ThreadFactory { r -> Thread(r, "connection-history").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }

    fun install(ctx: Context) {
        context = ctx.applicationContext
        journal = ConnectivityJournal(File(context.noBackupFilesDir, "connectivity"))
        record("app_start", "Player process started", "INFO")
    }

    fun remoteSession(details: Map<String, String>) = record("remote_view_session", "Remote view session ended", "INFO", extra = details)

    fun bootCompleted() = record("device_boot", "Android BOOT_COMPLETED received; reboot cause unknown", "INFO",
        extra = mapOf("reboot_reason" to "unknown", "evidence" to "BOOT_COMPLETED broadcast"))

    fun disconnected(cause: Throwable?) = record("mqtt_disconnected", "MQTT disconnected", "WARNING", cause)
    fun connectFailed(cause: Throwable?, attempt: Int) = record("mqtt_connect_failed", "MQTT connection attempt failed", "WARNING", cause,
        mapOf("attempt" to attempt.toString()))
    fun connected(reconnect: Boolean) = record("mqtt_connected", "MQTT connected", "INFO",
        extra = mapOf("automatic_reconnect" to reconnect.toString()))

    @Suppress("DEPRECATION")
    private fun record(kind: String, message: String, severity: String, cause: Throwable? = null,
                       extra: Map<String, String> = emptyMap()) {
        val uptime = SystemClock.elapsedRealtime()
        if (!limiter.accept(kind, uptime)) { dropped.incrementAndGet(); return }
        val now = System.currentTimeMillis()
        val player = SharedPrefsHelper(context).getString(SharedPrefsHelper.PREF_DEVICE_CODE).orEmpty()
        val network = try {
            (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo
        } catch (_: Exception) { null }
        val snapshot = extra + mapOf(
            "uptime_ms" to uptime.toString(),
            "estimated_boot_at" to TimeFormats.iso(now - uptime),
            "network_type" to (network?.typeName ?: "unknown"),
            "network_connected" to (network?.isConnected?.toString() ?: "unknown"),
            "exception_class" to (cause?.javaClass?.name ?: "unknown"),
            "cause_class" to (cause?.cause?.javaClass?.name ?: "unknown"),
            "mqtt_reason_code" to ((cause as? MqttException)?.reasonCode?.toString() ?: "unknown")
        )
        submit {
            val state = context.getSharedPreferences("connectivity_history_state", Context.MODE_PRIVATE)
            val details = snapshot.toMutableMap()
            val bootId = try { File("/proc/sys/kernel/random/boot_id").readText().trim() } catch (_: Exception) { "unknown" }
            details["boot_id"] = bootId
            details["dropped_or_suppressed_since_last_event"] = dropped.getAndSet(0).toString()
            if (kind == "mqtt_disconnected" || kind == "mqtt_connect_failed") {
                if (!state.contains("offline_at")) state.edit()
                    .putLong("offline_at", now).putLong("offline_uptime", uptime)
                    .putString("offline_boot", bootId).commit()
            }
            if (kind == "mqtt_connected" && state.contains("offline_at")) {
                details["disconnected_at"] = TimeFormats.iso(state.getLong("offline_at", now))
                // Across a reboot (or without a boot ID) wall time is only an estimate.
                val sameBoot = bootId != "unknown" && bootId == state.getString("offline_boot", null)
                val elapsed = if (sameBoot) uptime - state.getLong("offline_uptime", uptime)
                              else now - state.getLong("offline_at", now)
                details["downtime_ms"] = elapsed.coerceAtLeast(0).toString()
                details["downtime_basis"] = if (sameBoot) "monotonic" else "wall_clock_estimate"
                details["clock_moved_backwards"] = (elapsed < 0).toString()
            }
            val summary = buildString {
                append(message)
                append("; network=").append(details["network_type"])
                if (kind.startsWith("mqtt_") && cause != null) append("; error=").append(details["exception_class"])
                details["downtime_ms"]?.let { append("; downtime_ms=").append(it) }
            }
            journal.record(IncidentReport(
                event_id = UUID.randomUUID().toString(), incident_type = kind,
                date_time = TimeFormats.iso(now), player_code = player,
                app_version = BuildConfig.VERSION_NAME, version_code = BuildConfig.VERSION_CODE,
                android_version = Build.VERSION.RELEASE, device_model = Build.MODEL,
                process_id = android.os.Process.myPid(), session_id = session,
                thread_name = "connection-history", campaign_id = IncidentReporter.campaignId,
                stack_trace = "", log = summary, type = severity, diagnostic_details = details
            ))
            if (kind == "mqtt_connected") state.edit().remove("offline_at")
                .remove("offline_uptime").remove("offline_boot").commit()
        }
    }

    fun flush(topic: String, mqtt: MqttClientHelper) {
        if (!mqtt.isConnected() || !flushQueued.compareAndSet(false, true)) return
        if (!submit {
            try {
                journal.flush(topic, SystemClock.elapsedRealtime()) { payload, ack, failed ->
                    mqtt.publish(topic, payload, ack, failed, retained = false)
                }
            } finally { flushQueued.set(false) }
        }) flushQueued.set(false)
    }

    private fun submit(action: () -> Unit): Boolean {
        return try {
            worker.execute { try { action() } catch (e: Exception) {
                Log.e("ConnectivityHistory", "Cannot persist/deliver connectivity history", e)
            } }
            true
        } catch (_: RejectedExecutionException) {
            dropped.incrementAndGet()
            false
        }
    }
}

/** Bound writes during reconnect storms; monotonic time is unaffected by clock changes. */
internal class ConnectivityRateLimit {
    private var windowStart = Long.MIN_VALUE
    private var count = 0
    private var lastFailure = Long.MIN_VALUE

    @Synchronized fun accept(kind: String, now: Long): Boolean {
        if (windowStart == Long.MIN_VALUE || now - windowStart >= 60_000 || now < windowStart) {
            windowStart = now; count = 0
        }
        if (count >= 30) return false
        if (kind == "mqtt_connect_failed") {
            if (lastFailure != Long.MIN_VALUE && now >= lastFailure && now - lastFailure < 60_000) return false
            lastFailure = now
        }
        count++
        return true
    }
}
