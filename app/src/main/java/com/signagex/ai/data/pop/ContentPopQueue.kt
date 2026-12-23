package com.signagex.ai.data.pop

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One finished play, before it is added to the queue. */
data class PlayRecord(
    val contentId: String,
    /** Wall-clock ms of the play (its start). Decides the UTC day. */
    val playedAtMs: Long,
    val playbackSeconds: Int,
    val status: String,
    val playbackReason: String,
    val userTouched: Boolean = false,
    val campaignId: String? = null,
    val zoneId: Int? = null,
    val zoneName: String? = null,
    /** `web_app` for web apps and Photo Walls; null for library media. */
    val entityType: String? = null,
    /** The playlist the item played from, when known. */
    val sourcePlaylistId: String? = null,
    /** Partial plays: share of the turn on screen, 1-99. */
    val completionPercent: Int? = null,
    /** Failed plays: why it could not be shown. */
    val errorMessage: String? = null,
)

/**
 * A queued entry: the wire fields plus delivery bookkeeping. Persisted as JSON, so every field
 * added later must tolerate being absent (Gson leaves it at null/false/0).
 */
data class PendingContentPlay(
    val contentId: String,
    /** `yyyy-MM-dd` (UTC) of the plays in this entry. */
    val utcDay: String,
    val status: String,
    val playbackReason: String,
    val playCount: Int,
    val playbackTime: Int,
    /** The LAST play in the entry; sent as `played_at`. */
    val lastPlayedAtMs: Long,
    /** Stable for the entry's whole life, including every retry. */
    val clientEventId: String,
    val userTouched: Boolean = false,
    val campaignId: String? = null,
    val zoneId: Int? = null,
    val zoneName: String? = null,
    val entityType: String? = null,
    val sourcePlaylistId: String? = null,
    /** Sum of the partial plays' percentages; sent as their average. 0 = none recorded. */
    val percentTotal: Long = 0,
    val errorMessage: String? = null,
    /**
     * True once the entry was offered to the CMS over any channel. A sealed entry never takes
     * more plays: the CMS may already hold it under this `client_event_id`, and would skip a
     * bigger version as a duplicate (contract §6). New plays open a new entry instead.
     */
    val sealed: Boolean = false,
    /** First successful MQTT fallback publish (kept for the logs; no longer drops the entry). */
    val firstMqttAtMs: Long? = null,
    val lastMqttAtMs: Long? = null,
) {
    fun toReport(): ContentPlayReport = ContentPlayReport(
        contentId = contentId,
        playCount = playCount,
        playedAt = ContentPopQueue.isoUtc(lastPlayedAtMs),
        playbackTime = playbackTime,
        status = status,
        playbackReason = playbackReason,
        clientEventId = clientEventId,
        userTouched = if (userTouched) true else null,
        campaignId = campaignId,
        zoneId = zoneId,
        zoneName = zoneName,
        entityType = entityType,
        sourcePlaylistId = sourcePlaylistId,
        completionPercent = if (status == ContentPlayReport.STATUS_PARTIAL && percentTotal > 0 && playCount > 0) {
            (percentTotal / playCount).toInt().coerceIn(1, 99)
        } else null,
        errorMessage = if (status == ContentPlayReport.STATUS_FAILED) errorMessage else null,
    )
}

/**
 * The proof-of-play queue logic, free of Android so it can be unit tested. NOT thread safe:
 * [ContentProofOfPlayPublisher] guards every call with its lock.
 *
 * Bucketing (contract v2 §1.2, v3): one open entry per content + UTC day + status + reason +
 * campaign + playlist + entity type (+ error for failed plays). Plays from different UTC days or different
 * campaigns are never merged, so a campaign's plays are never counted under another one.
 * `played_at` is the last play of the entry.
 */
class ContentPopQueue(initial: List<PendingContentPlay> = emptyList()) {
    private val items: MutableList<PendingContentPlay> = initial.toMutableList()

    val size: Int get() = items.size
    fun isEmpty(): Boolean = items.isEmpty()
    fun snapshot(): List<PendingContentPlay> = items.toList()

    fun record(play: PlayRecord, newId: () -> String) {
        val day = utcDay(play.playedAtMs)
        val reason = ContentPlayReport.normalizeReason(play.playbackReason)
        val seconds = play.playbackSeconds.coerceAtLeast(0)
        val index = items.indexOfFirst {
            !it.sealed && it.contentId == play.contentId && it.utcDay == day &&
                it.status == play.status && it.playbackReason == reason &&
                it.campaignId == play.campaignId && it.entityType == play.entityType &&
                it.sourcePlaylistId == play.sourcePlaylistId &&
                it.errorMessage == play.errorMessage &&
                it.playCount < MAX_PLAY_COUNT
        }
        if (index >= 0) {
            val e = items[index]
            items[index] = e.copy(
                playCount = e.playCount + 1,
                playbackTime = e.playbackTime + seconds,
                lastPlayedAtMs = maxOf(e.lastPlayedAtMs, play.playedAtMs),
                userTouched = e.userTouched || play.userTouched,
                // Diagnostics fields describe the most recent play (contract §5). The campaign is
                // part of the match above, so it is never overwritten.
                zoneId = play.zoneId ?: e.zoneId,
                zoneName = play.zoneName ?: e.zoneName,
                percentTotal = e.percentTotal + (play.completionPercent ?: 0),
            )
        } else {
            items.add(
                PendingContentPlay(
                    contentId = play.contentId,
                    utcDay = day,
                    status = play.status,
                    playbackReason = reason,
                    playCount = 1,
                    playbackTime = seconds,
                    lastPlayedAtMs = play.playedAtMs,
                    clientEventId = newId(),
                    userTouched = play.userTouched,
                    campaignId = play.campaignId,
                    zoneId = play.zoneId,
                    zoneName = play.zoneName,
                    entityType = play.entityType,
                    sourcePlaylistId = play.sourcePlaylistId,
                    percentTotal = (play.completionPercent ?: 0).toLong(),
                    errorMessage = play.errorMessage,
                )
            )
        }
        enforceCap()
    }

    /**
     * Up to [max] entries, oldest play first. Every returned entry is sealed (in the queue
     * too), because from here on the CMS may have it.
     */
    fun takeBatch(max: Int): List<PendingContentPlay> {
        val batch = items.sortedBy { it.lastPlayedAtMs }.take(max).map { it.copy(sealed = true) }
        val ids = batch.mapTo(HashSet()) { it.clientEventId }
        items.updateEach { if (it.clientEventId in ids) it.copy(sealed = true) else it }
        return batch
    }

    fun remove(ids: Set<String>): Int {
        val before = items.size
        items.removeAll { it.clientEventId in ids }
        return before - items.size
    }

    /** Entries of [batch] whose MQTT fallback copy is missing or old enough to resend. */
    fun dueForMqtt(batch: List<PendingContentPlay>, nowMs: Long): List<PendingContentPlay> {
        val current = items.associateBy { it.clientEventId }
        return batch.mapNotNull { current[it.clientEventId] }.filter {
            val last = it.lastMqttAtMs
            last == null || nowMs - last >= MQTT_RESEND_MS
        }
    }

    fun markMqttSent(ids: Set<String>, nowMs: Long) {
        items.updateEach {
            if (it.clientEventId in ids) {
                it.copy(sealed = true, firstMqttAtMs = it.firstMqttAtMs ?: nowMs, lastMqttAtMs = nowMs)
            } else it
        }
    }

    /**
     * Drops plays older than 30 days (contract §8). Returns how many were removed.
     *
     * An entry sent only over MQTT stays until REST confirms it (contract v3 §4.4): an MQTT
     * publish is not a confirmation, and a message that arrived while the CMS restarted is
     * lost. Before, such entries were dropped after 24 h. The CMS de-duplicates by
     * `client_event_id`, so sending it again over REST never counts it twice.
     */
    fun prune(nowMs: Long): Int {
        val before = items.size
        items.removeAll { e -> nowMs - e.lastPlayedAtMs >= MAX_AGE_MS }
        return before - items.size
    }

    /** Keeps the persisted queue bounded on a screen that is offline for weeks: oldest go first. */
    private fun enforceCap() {
        if (items.size <= MAX_ENTRIES) return
        items.sortBy { it.lastPlayedAtMs }
        while (items.size > MAX_ENTRIES) items.removeAt(0)
    }

    /** `List.replaceAll` is API 24+; this player still runs on API 21. */
    private inline fun MutableList<PendingContentPlay>.updateEach(
        transform: (PendingContentPlay) -> PendingContentPlay,
    ) {
        for (i in indices) this[i] = transform(this[i])
    }

    companion object {
        const val MAX_PLAY_COUNT = 86_400
        const val MAX_ENTRIES = 5_000
        const val MQTT_RESEND_MS = 15 * 60_000L
        const val MAX_AGE_MS = 30L * 24 * 60 * 60_000L

        // SimpleDateFormat is not thread safe, so each call gets its own instance.
        private fun utcFormat(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        fun utcDay(ms: Long): String = utcFormat("yyyy-MM-dd").format(Date(ms))

        fun isoUtc(ms: Long): String = utcFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").format(Date(ms))

        /** Parses `…Z` ISO-8601 (with or without millis); null when it is anything else. */
        fun parseIsoUtc(value: String?): Long? {
            val v = value?.trim().orEmpty()
            if (v.isEmpty()) return null
            for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
                try {
                    val fmt = utcFormat(pattern).apply { isLenient = false }
                    val pos = java.text.ParsePosition(0)
                    val date = fmt.parse(v, pos)
                    if (date != null && pos.index == v.length) return date.time
                } catch (_: Exception) {
                }
            }
            return null
        }
    }
}
