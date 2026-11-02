package com.signagex.ai.data.diagnostics

import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream

/** Bounded disk outbox. Only broker acknowledgements remove queued incidents. */
class IncidentStore(private val directory: File, private val capacity: Int = 32) {
    private val gson = Gson()
    private val inFlight = mutableMapOf<String, Long>()

    @Synchronized
    fun save(report: IncidentReport) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create incident directory" }
        directory.listFiles { f -> f.extension == "tmp" }?.forEach { it.delete() }
        val file = File(directory, "${report.event_id}.json")
        val temporary = File(directory, "${report.event_id}.tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(gson.toJson(report).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temporary.renameTo(file)) { "Cannot commit incident" }
        files().dropLast(capacity).forEach { it.delete(); inFlight.remove(it.nameWithoutExtension) }
    }

    private fun files() = directory.listFiles { f -> f.extension == "json" }
        ?.sortedBy { it.lastModified() } ?: emptyList()

    @Synchronized
    fun pending(): List<IncidentReport> = files().mapNotNull { file ->
        try {
            gson.fromJson(file.readText(), IncidentReport::class.java)?.takeIf {
                it.event_id == file.nameWithoutExtension && it.action == "player_logs"
            }
        } catch (_: Exception) { null }
    }

    /** A missing callback is retried after a minute; duplicate deliveries retain event_id. */
    @Synchronized
    fun flush(topic: String, now: Long, maxReports: Int = Int.MAX_VALUE, publish: (String, () -> Unit, () -> Unit) -> Unit) {
        if (topic.isBlank()) return
        pending().filter { it.player_code == topic || it.player_code.isBlank() }.take(maxReports).forEach { report ->
            val started = inFlight[report.event_id]
            if (started != null && now - started < 60_000) return@forEach
            inFlight[report.event_id] = now
            try {
                publish(gson.toJson(report), { acknowledge(report.event_id) }, { retry(report.event_id) })
            } catch (_: Exception) { retry(report.event_id) }
        }
    }

    @Synchronized
    private fun acknowledge(id: String) {
        File(directory, "$id.json").delete()
        inFlight.remove(id)
    }

    @Synchronized
    private fun retry(id: String) { inFlight.remove(id) }
}

@androidx.annotation.Keep
data class IncidentReport(
    val event_id: String,
    val incident_type: String,
    val date_time: String,
    val player_code: String,
    val app_version: String,
    val version_code: Int,
    val android_version: String,
    val device_model: String,
    val process_id: Int,
    val session_id: String,
    val thread_name: String,
    val campaign_id: String?,
    val stack_trace: String,
    val log: String,
    val blocked_duration_ms: Long = 0,
    val action: String = "player_logs",
    val sender: String = "android",
    val type: String = "ERROR",
    val name: String = incident_type,
    val schema_version: Int = 1,
    val diagnostic_details: Map<String, String> = emptyMap(),
)
