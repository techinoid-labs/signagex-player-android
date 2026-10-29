package com.signagex.ai.data.diagnostics

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.utils.TimeFormats
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Captures JVM crashes and suspected ANRs without doing network work in the failing thread. */
object IncidentReporter {
    private const val TAG = "IncidentReporter"
    private const val ANR_THRESHOLD_MS = 10_000L
    private val installed = AtomicBoolean(false)
    private val crashing = AtomicBoolean(false)
    private val sessionId = UUID.randomUUID().toString()
    private lateinit var store: IncidentStore
    private lateinit var prefs: SharedPrefsHelper
    @Volatile var campaignId: String? = null

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        // noBackupFilesDir prevents old incidents being restored onto another player.
        store = IncidentStore(File(context.noBackupFilesDir, "incidents"))
        prefs = SharedPrefsHelper(context.applicationContext)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                if (crashing.compareAndSet(false, true)) {
                    record("crash", thread, error.stackTraceToString(), "${error.javaClass.name}: ${error.message}")
                }
            } finally {
                if (previous != null) previous.uncaughtException(thread, error)
                else {
                    Process.killProcess(Process.myPid())
                    kotlin.system.exitProcess(10)
                }
            }
        }
        startWatchdog()
    }

    private fun record(kind: String, thread: Thread, trace: String, summary: String, blockedMs: Long = 0) {
        try {
            val report = IncidentReport(
                event_id = UUID.randomUUID().toString(), incident_type = kind,
                date_time = TimeFormats.nowIso(),
                player_code = prefs.getString(SharedPrefsHelper.PREF_DEVICE_CODE).orEmpty(),
                app_version = BuildConfig.VERSION_NAME, version_code = BuildConfig.VERSION_CODE,
                android_version = android.os.Build.VERSION.RELEASE,
                device_model = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                process_id = Process.myPid(), session_id = sessionId,
                thread_name = thread.name.take(120), campaign_id = campaignId,
                stack_trace = sanitize(trace).take(24_000), log = sanitize(summary).take(1000),
                blocked_duration_ms = blockedMs,
            )
            store.save(report)
            Log.i(TAG, "Saved $kind incident ${report.event_id}")
        } catch (_: Throwable) {
            // Disk-full / OOM must never prevent the platform's original crash handler.
            Log.e(TAG, "Unable to persist incident")
        }
    }

    private fun sanitize(value: String): String = value
        .replace(Regex("https?://[^\\s]+"), "[URL redacted]")
        .replace(Regex("(?i)(bearer\\s+)[^\\s]+"), "$1[redacted]")
        .replace(Regex("(?i)(password|token|secret|authorization)([=:]\\s*)[^\\s,;]+"), "$1$2[redacted]")

    private fun startWatchdog() {
        val main = Handler(Looper.getMainLooper())
        Thread({
            while (!crashing.get()) {
                val responded = AtomicBoolean(false)
                val started = SystemClock.uptimeMillis()
                main.post { responded.set(true) }
                var reported = false
                while (!responded.get() && !crashing.get()) {
                    try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                    val elapsed = SystemClock.uptimeMillis() - started
                    if (elapsed >= ANR_THRESHOLD_MS && !reported && !Debug.isDebuggerConnected()) {
                        reported = true // one incident per continuous freeze
                        val thread = Looper.getMainLooper().thread
                        record("suspected_anr", thread,
                            thread.stackTrace.joinToString("\n") { "at $it" },
                            "Main thread unresponsive for at least ${elapsed}ms", elapsed)
                    }
                }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "SignageX-ANR-watchdog").apply { isDaemon = true; start() }
    }

    fun flush(topic: String, mqtt: MqttClientHelper) {
        if (!installed.get() || !mqtt.isConnected() || crashing.get()) return
        try {
            store.flush(topic, SystemClock.elapsedRealtime()) { payload, ack, failed ->
                // QoS 1 onSuccess is driven by Paho delivery confirmation (PUBACK).
                mqtt.publish(topic, payload, ack, failed, retained = false)
            }
        } catch (e: Exception) { Log.w(TAG, "Incident delivery deferred", e) }
    }
}
