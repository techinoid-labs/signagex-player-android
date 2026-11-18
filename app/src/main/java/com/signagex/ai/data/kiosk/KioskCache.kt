package com.signagex.ai.data.kiosk

import org.json.JSONObject
import java.io.File

/**
 * On-disk copy of the kiosk schedule and of each scheduled version's document, so the screen keeps
 * running offline and after a restart. Writes go to a temporary file renamed into place, so a power
 * cut mid-write never leaves a half file. Documents of campaigns no longer scheduled are removed.
 *
 * Layout: `<dir>/schedule.json` and `<dir>/docs/<versionId>.json`. Nothing a customer types is ever
 * stored: only what the CMS published.
 */
class KioskCache(val directory: File, private val frontendBase: String) {

    private val schedule get() = File(directory, "schedule.json")
    private val docs get() = File(directory, "docs")
    private fun doc(versionId: String) = File(docs, "$versionId.json")

    @Synchronized
    private fun write(target: File, contents: String) {
        target.parentFile?.mkdirs()
        val temporary = File(target.path + ".part")
        temporary.outputStream().use { out ->
            out.write(contents.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!temporary.renameTo(target)) {
            // Some file systems refuse to rename over an existing file.
            target.delete()
            if (!temporary.renameTo(target)) throw java.io.IOException("could not write ${target.name}")
        }
    }

    fun saveSchedule(set: KioskScheduleSet) = write(schedule, set.toJson().toString())

    fun readSchedule(): KioskScheduleSet? = try {
        if (schedule.exists()) KioskScheduleSet.fromJson(JSONObject(schedule.readText()), frontendBase) else null
    } catch (_: Exception) {
        null
    }

    fun saveDocument(payload: KioskPayload, document: String) {
        require(SAFE_ID.matches(payload.versionId)) { "unsafe version id" }
        write(doc(payload.versionId), JSONObject().put("payload", payload.toJson()).put("document", document).toString())
    }

    fun hasDocument(versionId: String): Boolean = SAFE_ID.matches(versionId) && doc(versionId).exists()

    /** The saved document text for [versionId], or null. */
    fun readDocument(versionId: String): String? = try {
        if (!SAFE_ID.matches(versionId) || !doc(versionId).exists()) null
        else JSONObject(doc(versionId).readText()).optString("document").takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /** Keeps only the documents in [versionIds]; removes leftover temp files. */
    @Synchronized
    fun prune(versionIds: Set<String>) {
        try {
            docs.listFiles()?.forEach { file ->
                val name = file.name
                val id = if (name.endsWith(".json")) name.removeSuffix(".json") else null
                if (id == null || id !in versionIds) file.delete()
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Nothing scheduled: nothing runs on the next start. Removes everything the cache wrote; the
     * folder itself stays (the next save writes into it again).
     */
    @Synchronized
    fun clear() {
        try {
            directory.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }
}
