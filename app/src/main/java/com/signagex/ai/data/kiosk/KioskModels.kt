package com.signagex.ai.data.kiosk

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone

/*
 * Kiosk campaigns: interactive touch journeys built in Kiosk Studio (CMS /campaign/kiosk).
 *
 * The CMS sends this screen's kiosk schedule on the retained topic `{playerCode}/kiosk`
 * (backend docs/KIOSK_CAMPAIGN_CONTRACT.md): every kiosk campaign assigned to it, each with a
 * schedule (always, a date range, daily hours, days of the week) read on the screen's own clock.
 * Whichever campaign is scheduled now covers signage, full screen, in a WebView on `player_url`
 * (the frontend's /kiosk-play page); outside every window the screen plays signage.
 *
 * Pure Kotlin (org.json only), so the rules are unit-tested on the JVM. Same behaviour as the
 * Linux player (Flutter lib/services/linux_kiosk_campaign.dart).
 */

/** Page states reported by /kiosk-play (its `kiosk-state` bridge message or `sxk:<state>` title). */
enum class KioskPageState { NONE, LOADING, READY, SESSION, IDLE, ERROR;

    companion object {
        fun of(value: String?): KioskPageState = when (value?.trim()?.lowercase()) {
            "loading" -> LOADING
            "ready" -> READY
            "session" -> SESSION
            "idle" -> IDLE
            "error" -> ERROR
            else -> NONE
        }

        fun fromTitle(title: String?): KioskPageState =
            if (title == null || !title.startsWith("sxk:")) NONE else of(title.substring(4))
    }
}

/** Ids that go into file names and URL paths: letters, digits, - and _ only. */
internal val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,80}$")

private fun JSONObject.text(key: String): String =
    if (isNull(key)) "" else opt(key)?.toString()?.trim().orEmpty()

private fun httpUri(value: String): URI? = try {
    val uri = URI(value)
    if (uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty()) uri else null
} catch (_: Exception) {
    null
}

/** The /kiosk-play page for a runtime document URL. */
fun kioskPageUrl(runtimeUrl: String, frontendBase: String): String =
    "${frontendBase.trimEnd('/')}/kiosk-play?runtime=${URLEncoder.encode(runtimeUrl, "UTF-8")}"

/** Host and path of a page, for logs (the query holds the runtime address and player code). */
fun kioskWhere(url: String): String =
    httpUri(url)?.let { "${it.scheme}://${it.host}${if (it.port > 0) ":${it.port}" else ""}${it.path}" } ?: "an invalid address"

/** One published version, as the CMS sent it. */
data class KioskPayload(
    val campaignId: String,
    val name: String,
    val versionId: String,
    val versionNo: Int,
    val publishedAt: String,
    val url: String,
    val playerUrl: String,
) {
    /** "Visitor check-in v3", for logs. */
    val label: String get() = "${name.ifEmpty { campaignId }} v$versionNo"

    fun toJson(): JSONObject = JSONObject()
        .put("campaign_id", campaignId)
        .put("name", name)
        .put("version_id", versionId)
        .put("version_no", versionNo)
        .put("published_at", publishedAt)
        .put("url", url)
        .put("player_url", playerUrl)

    companion object {
        /** Null when [data] isn't a usable publish: missing ids, or a runtime URL that isn't http(s). */
        fun fromJson(data: JSONObject?, frontendBase: String): KioskPayload? {
            if (data == null) return null
            val campaignId = data.text("campaign_id")
            val versionId = data.text("version_id")
            val url = data.text("url")
            val runtime = httpUri(url)
            if (campaignId.isEmpty() || versionId.isEmpty() || runtime == null) return null
            var playerUrl = data.text("player_url")
            val page = httpUri(playerUrl)
            // The page is served by the frontend, never by the API. A backend without
            // KIOSK_PLAYER_BASE_URL falls back to its own address, which answers 404 for
            // /kiosk-play: use the known frontend instead.
            if (page == null || page.host == runtime.host) playerUrl = kioskPageUrl(url, frontendBase)
            val no = data.opt("version_no")
            return KioskPayload(
                campaignId = campaignId,
                name = data.text("name"),
                versionId = versionId,
                versionNo = (no as? Number)?.toInt() ?: no?.toString()?.toIntOrNull() ?: 0,
                publishedAt = data.text("published_at"),
                url = url,
                playerUrl = playerUrl,
            )
        }
    }
}

// ─── The screen's wall clock ────────────────────────────────────────────────────────────────────

/**
 * A wall-clock minute on the screen: [epochDay] (days since 1970-01-01 on that wall clock) and
 * [minute] of the day (0..1439). Plain numbers, so day arithmetic works on every Android version
 * (java.time needs API 26).
 */
data class KioskWall(val epochDay: Long, val minute: Int) : Comparable<KioskWall> {
    /** Minutes since 1970-01-01 00:00 on the wall clock: one number to order and compare. */
    val absolute: Long get() = epochDay * MINUTES_PER_DAY + minute

    /** 0 = Sunday … 6 = Saturday, as the CMS sends days. 1970-01-01 was a Thursday. */
    val dayOfWeek: Int get() = Math.floorMod(epochDay + 4, 7L).toInt()

    /** "2026-11-18". */
    val dateKey: String get() = civil(epochDay).let { (y, m, d) -> String.format(Locale.US, "%04d-%02d-%02d", y, m, d) }

    fun plusDays(days: Long) = KioskWall(epochDay + days, minute)

    override fun compareTo(other: KioskWall) = absolute.compareTo(other.absolute)

    companion object {
        const val MINUTES_PER_DAY = 1440L

        fun ofAbsolute(absolute: Long) =
            KioskWall(Math.floorDiv(absolute, MINUTES_PER_DAY), Math.floorMod(absolute, MINUTES_PER_DAY).toInt())

        /** Year, month (1-12), day for an epoch day (Howard Hinnant's civil_from_days). */
        fun civil(epochDay: Long): Triple<Int, Int, Int> {
            val z = epochDay + 719468
            val era = Math.floorDiv(z, 146097L)
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
            return Triple(y, m, d)
        }

        /** Epoch day of a "YYYY-MM-DD" date (days_from_civil). */
        fun epochDayOf(year: Int, month: Int, day: Int): Long {
            val y = (if (month <= 2) year - 1 else year).toLong()
            val era = Math.floorDiv(y, 400L)
            val yoe = y - era * 400
            val mp = ((month + 9) % 12).toLong()
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097 + doe - 719468
        }
    }
}

object KioskClock {
    /**
     * The wall clock at [utcMillis] in IANA [zone] (daylight saving followed by the platform's
     * zone data). An unknown or empty zone uses the device's own zone.
     */
    fun wall(utcMillis: Long, zone: String?): KioskWall {
        val tz = zoneOf(zone) ?: TimeZone.getDefault()
        val local = utcMillis + tz.getOffset(utcMillis)
        val day = Math.floorDiv(local, 86_400_000L)
        val minute = (Math.floorMod(local, 86_400_000L) / 60_000L).toInt()
        return KioskWall(day, minute)
    }

    /**
     * The zone for an IANA name ("Asia/Karachi"), or for a fixed offset as the CMS also stores it
     * ("UTC+13:00", "GMT-5", "+05:30"); null when it is neither.
     */
    fun zoneOf(zone: String?): TimeZone? {
        val name = zone?.trim().orEmpty()
        if (name.isEmpty()) return null
        if (name in knownZones) return TimeZone.getTimeZone(name)
        val m = OFFSET.matchEntire(name) ?: return null
        val hours = m.groupValues[2].toInt()
        val minutes = m.groupValues[3].ifEmpty { "0" }.toInt()
        if (hours > 14 || minutes > 59) return null
        return TimeZone.getTimeZone(String.format(Locale.US, "GMT%s%02d:%02d", m.groupValues[1], hours, minutes))
    }

    private val OFFSET = Regex("""^(?:UTC|GMT)?\s*([+-])(\d{1,2})(?::?(\d{2}))?$""", RegexOption.IGNORE_CASE)

    /** TimeZone.getTimeZone answers GMT for a name it doesn't know, so check the name first. */
    private val knownZones: Set<String> by lazy { TimeZone.getAvailableIDs().toSet() }
}

// ─── Schedules ─────────────────────────────────────────────────────────────────────────────────

private val DATE_FORMAT = Regex("^\\d{4}-\\d{2}-\\d{2}$")
private val TIME_FORMAT = Regex("^(\\d{1,2}):(\\d{2})")
private val DAY_NAMES = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
private val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private fun minutesOf(value: Any?): Int? {
    if (value == null || value == JSONObject.NULL) return null
    val m = TIME_FORMAT.find(value.toString().trim()) ?: return null
    val h = m.groupValues[1].toInt()
    val min = m.groupValues[2].toInt()
    return if (h > 23 || min > 59) null else h * 60 + min
}

private fun hhmm(minutes: Int) = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

/**
 * When one kiosk campaign plays on this screen, read on the screen's wall clock. Empty fields mean
 * "no limit": no dates = every date, no days = every day, no times = all day. An end time before
 * the start time runs past midnight and belongs to the day it starts on. End times are exclusive;
 * dates are inclusive.
 */
data class KioskSchedule(
    val startDate: String? = null,
    val endDate: String? = null,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    /** 0 = Sunday … 6 = Saturday. Empty = every day. */
    val days: List<Int> = emptyList(),
) {
    val hasTimes: Boolean get() = startMinute != null && endMinute != null
    val overnight: Boolean get() = hasTimes && endMinute!! < startMinute!!

    fun toJson(): JSONObject = JSONObject()
        .put("startDate", startDate ?: JSONObject.NULL)
        .put("endDate", endDate ?: JSONObject.NULL)
        .put("startTime", startMinute?.let { hhmm(it) } ?: JSONObject.NULL)
        .put("endTime", endMinute?.let { hhmm(it) } ?: JSONObject.NULL)
        .put("days", JSONArray(days))

    private fun dayAllowed(epochDay: Long): Boolean {
        val wall = KioskWall(epochDay, 0)
        val key = wall.dateKey
        if (startDate != null && key < startDate) return false
        if (endDate != null && key > endDate) return false
        return days.isEmpty() || wall.dayOfWeek in days
    }

    /** Whether this schedule is on at [wall], the screen's wall clock. */
    fun activeAt(wall: KioskWall): Boolean {
        if (!hasTimes) return dayAllowed(wall.epochDay)
        val minute = wall.minute
        if (!overnight) return dayAllowed(wall.epochDay) && minute >= startMinute!! && minute < endMinute!!
        // Overnight, e.g. Fri 22:00–02:00: the evening part belongs to today, the early-morning
        // part to the window that started yesterday.
        if (minute >= startMinute!!) return dayAllowed(wall.epochDay)
        if (minute < endMinute!!) return dayAllowed(wall.epochDay - 1)
        return false
    }

    /** "Mon–Fri 06:00–11:00", "every day all day", "always", with dates when set. */
    fun describe(): String {
        if (startDate == null && endDate == null && days.isEmpty() && !hasTimes) return "always"
        var text = "${describeDays()} ${if (hasTimes) "${hhmm(startMinute!!)}–${hhmm(endMinute!!)}" else "all day"}"
        if (startDate != null || endDate != null) {
            text += " (${startDate?.let(::prettyDate) ?: "…"}–${endDate?.let(::prettyDate) ?: "…"})"
        }
        return text
    }

    private fun describeDays(): String = when {
        days.isEmpty() -> "every day"
        days == listOf(1, 2, 3, 4, 5) -> "Mon–Fri"
        days == listOf(0, 6) -> "Sat–Sun"
        else -> days.joinToString(", ") { DAY_NAMES[it] }
    }

    private fun prettyDate(key: String): String {
        val p = key.split("-")
        val month = (p.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, 12)
        return "${p.getOrNull(2)?.toIntOrNull() ?: p.getOrNull(2)} ${MONTH_NAMES[month - 1]}"
    }

    /** Minutes of the day where this schedule can switch on or off. */
    internal val edges: List<Int> get() = if (hasTimes) listOf(0, startMinute!!, endMinute!!) else listOf(0)

    companion object {
        val ALWAYS = KioskSchedule()

        fun fromJson(json: JSONObject?): KioskSchedule {
            if (json == null) return ALWAYS
            fun date(key: String) = json.text(key).takeIf { DATE_FORMAT.matches(it) }
            val days = sortedSetOf<Int>()
            json.optJSONArray("days")?.let { raw ->
                for (i in 0 until raw.length()) {
                    val n = raw.opt(i).let { (it as? Number)?.toInt() ?: it?.toString()?.toIntOrNull() }
                    if (n != null && n in 0..6) days.add(n)
                }
            }
            var start = minutesOf(json.opt("startTime"))
            var end = minutesOf(json.opt("endTime"))
            // Only one end of the window, or an empty one: treat as all day.
            if (start == null || end == null || start == end) {
                start = null
                end = null
            }
            return KioskSchedule(
                startDate = date("startDate"),
                endDate = date("endDate"),
                startMinute = start,
                endMinute = end,
                // All seven days is the same as "every day".
                days = if (days.size == 7) emptyList() else days.toList(),
            )
        }
    }
}

/** One kiosk campaign assigned to this screen, with its schedule. */
data class KioskScheduleEntry(
    val payload: KioskPayload,
    val schedule: KioskSchedule,
    /** "player" (assigned to this screen) or "group" (through a screen group). */
    val source: String = "player",
) {
    fun toJson(): JSONObject = payload.toJson().put("schedule", schedule.toJson()).put("source", source)

    companion object {
        fun fromJson(json: JSONObject?, frontendBase: String): KioskScheduleEntry? {
            val payload = KioskPayload.fromJson(json, frontendBase) ?: return null
            val source = if (json!!.text("source") == "group") "group" else "player"
            return KioskScheduleEntry(payload, KioskSchedule.fromJson(json.optJSONObject("schedule")), source)
        }
    }
}

/** A campaign the screen already runs that an approved request would replace. */
data class KioskApprovalReplace(val campaignId: String, val name: String, val schedule: KioskSchedule) {
    fun toJson(): JSONObject =
        JSONObject().put("campaign_id", campaignId).put("name", name).put("schedule", schedule.toJson())
}

/**
 * A kiosk campaign waiting for someone at the screen to approve it, because its times clash with
 * what this screen already runs (`data.approvals` on `kiosk_schedule`). It is not in the schedule
 * and never plays before the backend accepts an approval and sends the schedule again.
 */
data class KioskApproval(
    val requestId: String,
    val campaignId: String,
    val name: String,
    val versionId: String,
    val versionNo: Int,
    val schedule: KioskSchedule,
    val replaces: List<KioskApprovalReplace>,
    /** UTC millis; null when the request has no end. */
    val expiresAt: Long?,
    val url: String,
    val playerUrl: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("request_id", requestId)
        .put("campaign_id", campaignId)
        .put("name", name)
        .put("version_id", versionId)
        .put("version_no", versionNo)
        .put("schedule", schedule.toJson())
        .put("replaces", JSONArray().apply { replaces.forEach { put(it.toJson()) } })
        .put("expires_at", expiresAt?.let { isoUtc(it) } ?: JSONObject.NULL)
        .put("url", url)
        .put("player_url", playerUrl)

    fun expiredAt(nowMillis: Long): Boolean = expiresAt != null && nowMillis >= expiresAt

    /** "Expires in 23 h", "Expires in 40 min"; null without an expiry. */
    fun expiresIn(nowMillis: Long): String? {
        val end = expiresAt ?: return null
        val minutes = (end - nowMillis) / 60_000L
        return when {
            minutes < 1 -> "Expires in less than a minute"
            minutes < 60 -> "Expires in $minutes min"
            minutes / 60 < 48 -> "Expires in ${minutes / 60} h"
            else -> "Expires in ${minutes / 1440} days"
        }
    }

    companion object {
        /** Null for anything without a usable request id. */
        fun fromJson(json: JSONObject?): KioskApproval? {
            if (json == null) return null
            val id = json.text("request_id")
            if (!SAFE_ID.matches(id)) return null
            val replaces = mutableListOf<KioskApprovalReplace>()
            json.optJSONArray("replaces")?.let { raw ->
                for (i in 0 until raw.length()) {
                    val item = raw.optJSONObject(i) ?: continue
                    replaces += KioskApprovalReplace(
                        campaignId = item.text("campaign_id"),
                        name = item.text("name").ifEmpty { "Another kiosk campaign" },
                        schedule = KioskSchedule.fromJson(item.optJSONObject("schedule")),
                    )
                }
            }
            val no = json.opt("version_no")
            return KioskApproval(
                requestId = id,
                campaignId = json.text("campaign_id"),
                name = json.text("name").ifEmpty { "Kiosk campaign" },
                versionId = json.text("version_id"),
                versionNo = (no as? Number)?.toInt() ?: no?.toString()?.toIntOrNull() ?: 0,
                schedule = KioskSchedule.fromJson(json.optJSONObject("schedule")),
                replaces = replaces,
                expiresAt = parseIsoUtc(json.text("expires_at")),
                url = json.text("url"),
                playerUrl = json.text("player_url"),
            )
        }
    }
}

/**
 * Content approved in the CMS to play on this screen while its kiosk runs (`data.interrupts` on
 * `kiosk_schedule`): between [startsAt] and [endsAt] (UTC millis) the kiosk steps aside and
 * scheduled signage plays (the server sends only the approved item then). A break never starts
 * during a customer session (see [KioskBreakPolicy]). Same as the Linux, Windows and Tizen players.
 */
data class KioskInterrupt(val id: String, val name: String?, val startsAt: Long, val endsAt: Long) {

    fun activeAt(nowMillis: Long): Boolean = nowMillis >= startsAt && nowMillis < endsAt

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name ?: JSONObject.NULL)
        .put("starts_at", isoUtc(startsAt))
        .put("ends_at", isoUtc(endsAt))

    companion object {
        /** A break is never longer than this from its start, whatever arrives. */
        const val MAX_MS = 15 * 60_000L

        /** Null without an id, with an unreadable date, or with an end not after the start. */
        fun fromJson(json: JSONObject?): KioskInterrupt? {
            if (json == null) return null
            val id = json.text("id")
            if (id.isEmpty()) return null
            val starts = parseIsoUtc(json.text("starts_at")) ?: return null
            val ends = parseIsoUtc(json.text("ends_at")) ?: return null
            if (ends <= starts) return null
            val name = if (json.isNull("name")) null else json.text("name").ifEmpty { null }
            return KioskInterrupt(id, name, starts, minOf(ends, starts + MAX_MS))
        }
    }
}

/** When an approved break (see [KioskInterrupt]) starts and ends. */
object KioskBreakPolicy {
    /**
     * The break that should be on at [nowMillis]. One in progress runs to its end. A due one
     * starts only while a kiosk campaign is on and nobody is in a customer session.
     */
    fun next(
        current: KioskInterrupt?,
        schedule: KioskScheduleSet,
        kioskActive: Boolean,
        inSession: Boolean,
        nowMillis: Long,
    ): KioskInterrupt? {
        if (current != null && current.activeAt(nowMillis)) return current
        if (!kioskActive || inSession) return null
        return schedule.interruptAt(nowMillis)
    }

    /** The Device Events line for a break starting. */
    fun startLine(interrupt: KioskInterrupt): String =
        "break for approved content${interrupt.name?.let { " ($it)" } ?: ""} until ${isoUtc(interrupt.endsAt)}"

    const val END_LINE = "break over: kiosk back on screen"
}

/** Everything scheduled on this screen, as last received. */
data class KioskScheduleSet(
    /** IANA zone of the screen's clock (null: the device's own zone). */
    val timeZone: String?,
    val entries: List<KioskScheduleEntry>,
    /** Clashing campaigns waiting for approval on this screen (not scheduled). */
    val approvals: List<KioskApproval> = emptyList(),
    /** Breaks for content approved in the CMS (see [KioskInterrupt]). */
    val interrupts: List<KioskInterrupt> = emptyList(),
) {
    val versionIds: Set<String> get() = entries.mapTo(mutableSetOf()) { it.payload.versionId }

    /** The break that should be on at [nowMillis], if any. */
    fun interruptAt(nowMillis: Long): KioskInterrupt? = interrupts.firstOrNull { it.activeAt(nowMillis) }

    fun toJson(): JSONObject = JSONObject()
        .put("time_zone", timeZone ?: JSONObject.NULL)
        .put("campaigns", JSONArray().apply { entries.forEach { put(it.toJson()) } })
        .put("approvals", JSONArray().apply { approvals.forEach { put(it.toJson()) } })
        .put("interrupts", JSONArray().apply { interrupts.forEach { put(it.toJson()) } })

    companion object {
        val EMPTY = KioskScheduleSet(null, emptyList())

        fun fromJson(json: JSONObject?, frontendBase: String): KioskScheduleSet {
            if (json == null) return EMPTY
            val entries = mutableListOf<KioskScheduleEntry>()
            val seen = mutableSetOf<String>()
            json.optJSONArray("campaigns")?.let { list ->
                for (i in 0 until list.length()) {
                    val entry = KioskScheduleEntry.fromJson(list.optJSONObject(i), frontendBase) ?: continue
                    // One entry per campaign: a repeated campaign keeps its first copy.
                    if (seen.add(entry.payload.campaignId)) entries += entry
                }
            }
            val approvals = mutableListOf<KioskApproval>()
            val requests = mutableSetOf<String>()
            json.optJSONArray("approvals")?.let { list ->
                for (i in 0 until list.length()) {
                    val approval = KioskApproval.fromJson(list.optJSONObject(i)) ?: continue
                    if (requests.add(approval.requestId)) approvals += approval
                }
            }
            val interrupts = mutableListOf<KioskInterrupt>()
            json.optJSONArray("interrupts")?.let { list ->
                for (i in 0 until list.length()) {
                    KioskInterrupt.fromJson(list.optJSONObject(i))?.let { interrupts += it }
                }
            }
            return KioskScheduleSet(json.text("time_zone").ifEmpty { null }, entries, approvals, interrupts)
        }
    }
}

/**
 * A message on `{playerCode}/kiosk`. The current message is `kiosk_schedule` with every campaign
 * assigned to the screen. The older single-campaign messages are still understood:
 * `publish_kiosk_campaign` is a schedule of one campaign that always plays, and
 * `clear_kiosk_campaign` is an empty schedule.
 */
class KioskMessage private constructor(val schedule: KioskScheduleSet) {
    /** No kiosk on this screen any more. */
    val clear: Boolean get() = schedule.entries.isEmpty()

    companion object {
        /** Null for anything that isn't a kiosk message (or isn't JSON). */
        fun parse(raw: String, frontendBase: String): KioskMessage? {
            val json = try { JSONObject(raw) } catch (_: Exception) { return null }
            return when (json.optString("action")) {
                "kiosk_schedule" -> {
                    val data = json.opt("data")
                    if (data != null && data != JSONObject.NULL && data !is JSONObject) return null
                    KioskMessage(KioskScheduleSet.fromJson(data as? JSONObject, frontendBase))
                }
                "clear_kiosk_campaign" -> KioskMessage(KioskScheduleSet.EMPTY)
                "publish_kiosk_campaign" -> {
                    val payload = KioskPayload.fromJson(json.optJSONObject("data"), frontendBase) ?: return null
                    KioskMessage(KioskScheduleSet(null, listOf(KioskScheduleEntry(payload, KioskSchedule.ALWAYS))))
                }
                else -> null
            }
        }
    }
}

/** Picks the campaign that should be on screen. */
object KioskScheduleResolver {
    /**
     * The campaign scheduled at [wall]. The CMS prevents overlaps; if two are on anyway, one
     * assigned to this screen beats one from a group, then the most recently published wins.
     */
    fun activeAt(wall: KioskWall, entries: List<KioskScheduleEntry>): KioskScheduleEntry? {
        var best: KioskScheduleEntry? = null
        for (entry in entries) {
            if (!entry.schedule.activeAt(wall)) continue
            if (best == null || beats(entry, best)) best = entry
        }
        return best
    }

    private fun beats(a: KioskScheduleEntry, b: KioskScheduleEntry): Boolean =
        if (a.source != b.source) a.source == "player" else a.payload.publishedAt > b.payload.publishedAt

    /** The next wall-clock minute (within 8 days) where the campaign on screen changes, or null. */
    fun nextChange(wall: KioskWall, entries: List<KioskScheduleEntry>): KioskWall? {
        val current = activeAt(wall, entries)?.payload?.campaignId
        val candidates = sortedSetOf<Long>()
        for (d in 0..8L) {
            val day = wall.epochDay + d
            for (entry in entries) for (edge in entry.schedule.edges) {
                val at = day * KioskWall.MINUTES_PER_DAY + edge
                if (at > wall.absolute) candidates += at
            }
        }
        for (at in candidates) {
            val next = KioskWall.ofAbsolute(at)
            if (activeAt(next, entries)?.payload?.campaignId != current) return next
        }
        return null
    }

    /** "11:00", or "Sat 06:00" when it isn't today. */
    fun describeChange(wall: KioskWall, change: KioskWall): String {
        val time = hhmm(change.minute)
        return if (change.epochDay == wall.epochDay) time else "${DAY_NAMES[change.dayOfWeek]} $time"
    }
}

/**
 * Checks a downloaded runtime document against the payload it was fetched for. Returns the reason
 * it is unusable, or null when it is fine.
 */
fun validateKioskDocument(payload: KioskPayload, body: String, maxBytes: Int = KIOSK_MAX_DOCUMENT_BYTES): String? {
    if (body.toByteArray(Charsets.UTF_8).size > maxBytes) return "document is over 10 MB"
    val json = try { JSONObject(body) } catch (_: Exception) { return "document is not JSON" }
    if (json.opt("version_id")?.toString() != payload.versionId) return "document is for another version"
    val document = json.optJSONObject("document")
    if (document == null || !document.has("schemaVersion") || document.isNull("schemaVersion")) {
        return "document has no schemaVersion"
    }
    return null
}

const val KIOSK_MAX_DOCUMENT_BYTES = 10 * 1024 * 1024

enum class KioskSwapDecision { APPLY, WAIT, REQUEST_END }

/**
 * When a different campaign/version (or signage) may take over the screen: never in the middle of
 * a customer session. A session that has run for [MAX_WAIT_MS] is asked to end (the page's own
 * idle reset should have done so; a stuck page must not block changes forever), and the swap
 * happens once the page reports idle, or [FORCE_AFTER_MS] later if it doesn't.
 */
object KioskSwapPolicy {
    const val MAX_WAIT_MS = 15 * 60_000L
    const val FORCE_AFTER_MS = 60_000L

    fun decide(state: KioskPageState, waitingSince: Long, now: Long, endRequestedAt: Long?): KioskSwapDecision {
        if (state != KioskPageState.SESSION) return KioskSwapDecision.APPLY
        if (endRequestedAt != null) {
            return if (now - endRequestedAt >= FORCE_AFTER_MS) KioskSwapDecision.APPLY else KioskSwapDecision.WAIT
        }
        return if (now - waitingSince >= MAX_WAIT_MS) KioskSwapDecision.REQUEST_END else KioskSwapDecision.WAIT
    }
}

/** What happened to an answer sent from the screen. */
enum class KioskApprovalSend {
    /** Recorded by the backend; it sends the schedule again. */
    SENT,
    /** Already decided, expired, or not for this screen: nothing to resend. */
    GONE,
    /** No answer (offline, timeout) or a server error: the prompt stays. */
    FAILED;

    companion object {
        /** 2xx: recorded. 404/409: not for this screen, or already decided/expired. Else retry. */
        fun of(status: Int?): KioskApprovalSend = when {
            status == null -> FAILED
            status in 200..299 -> SENT
            status == 404 || status == 409 -> GONE
            else -> FAILED
        }
    }
}

object KioskApi {
    /** POST {base}kiosk-runtime/approvals/{request}?player={code}. */
    fun approvalUrl(base: String, requestId: String, playerCode: String) =
        "${base}kiosk-runtime/approvals/${enc(requestId)}?player=${enc(playerCode)}"

    fun approvalBody(approve: Boolean): String =
        JSONObject().put("decision", if (approve) "approve" else "decline").toString()

    /** POST {base}kiosk-runtime/{version}/status?player={code}. */
    fun statusUrl(base: String, versionId: String, playerCode: String) =
        "${base}kiosk-runtime/${enc(versionId)}/status?player=${enc(playerCode)}"

    fun statusBody(state: String): String =
        JSONObject().put("state", state).put("sessionActive", false).toString()

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/** Whether a prompt may cover the screen now: never in front of a customer in a session. */
fun kioskPromptAllowed(kioskShowing: Boolean, state: KioskPageState): Boolean =
    !(kioskShowing && state == KioskPageState.SESSION)

// ─── ISO-8601 (UTC) without java.time ───────────────────────────────────────────────────────────

private val ISO = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d{1,9}))?)?(Z|[+-]\\d{2}:?\\d{2})?$")

/** UTC millis for "2026-11-13T10:00:00.000Z" (or an offset); null when unreadable. */
fun parseIsoUtc(value: String?): Long? {
    val m = ISO.matchEntire(value?.trim().orEmpty()) ?: return null
    val g = m.groupValues
    val day = KioskWall.epochDayOf(g[1].toInt(), g[2].toInt(), g[3].toInt())
    var millis = day * 86_400_000L + g[4].toInt() * 3_600_000L + g[5].toInt() * 60_000L +
        (g[6].ifEmpty { "0" }.toInt()) * 1000L + (g[7].ifEmpty { "0" }.padEnd(3, '0').take(3).toInt())
    val zone = g[8]
    if (zone.isNotEmpty() && zone != "Z") {
        val sign = if (zone[0] == '-') -1 else 1
        val digits = zone.substring(1).replace(":", "")
        millis -= sign * (digits.take(2).toInt() * 3_600_000L + digits.drop(2).toInt() * 60_000L)
    }
    return millis
}

/** "2026-11-13T10:00:00.000Z". */
fun isoUtc(millis: Long): String {
    val day = Math.floorDiv(millis, 86_400_000L)
    val rest = Math.floorMod(millis, 86_400_000L)
    val (y, mo, d) = KioskWall.civil(day)
    return String.format(
        Locale.US, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ", y, mo, d, rest / 3_600_000, (rest / 60_000) % 60, (rest / 1000) % 60, rest % 1000,
    )
}
