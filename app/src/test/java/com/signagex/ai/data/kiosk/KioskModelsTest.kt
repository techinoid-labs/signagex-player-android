package com.signagex.ai.data.kiosk

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/** Same cases as the Linux player's test/linux_kiosk_campaign_test.dart. */
class KioskModelsTest {

    private val front = "https://app.example.com/"

    private fun publish(version: String = "v-2", no: Int = 2, playerUrl: String? = null) = JSONObject()
        .put("action", "publish_kiosk_campaign")
        .put("sender", "signagex_web")
        .put("data", JSONObject()
            .put("campaign_id", "c-1")
            .put("name", "Visitor check-in")
            .put("version_id", version)
            .put("version_no", no)
            .put("published_at", "2026-11-10T06:46:19.000Z")
            .put("url", "https://api.example.com/v1/kiosk-runtime/$version?player=ABC123")
            .apply { if (playerUrl != null) put("player_url", playerUrl) })

    private fun document(version: String, schema: Any? = 2) = JSONObject()
        .put("campaign_id", "c-1")
        .put("version_id", version)
        .put("document", JSONObject().put("home", "s1").put("screens", JSONArray()).apply { if (schema != null) put("schemaVersion", schema) })
        .toString()

    private fun parse(json: JSONObject) = KioskMessage.parse(json.toString(), front)

    private fun entry(
        campaign: String,
        version: String,
        schedule: JSONObject? = null,
        source: String = "player",
        published: String = "2026-11-10T06:00:00.000Z",
    ) = JSONObject()
        .put("campaign_id", campaign)
        .put("name", "Kiosk $campaign")
        .put("version_id", version)
        .put("version_no", 1)
        .put("published_at", published)
        .put("url", "https://api.example.com/v1/kiosk-runtime/$version?player=ABC123")
        .put("player_url", "https://app.example.com/kiosk-play?runtime=x")
        .put("schedule", schedule ?: JSONObject.NULL)
        .put("source", source)

    private fun schedule(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { put(it.first, it.second) } }

    /** 2026-11-13 is a Friday, 2026-11-14 a Saturday. */
    private fun at(day: Int, hour: Int, minute: Int = 0) = KioskWall(KioskWall.epochDayOf(2026, 11, day), hour * 60 + minute)

    // ─── messages ───

    @Test fun `a publish is parsed, with player_url kept when sent`() {
        val m = parse(publish(playerUrl = "https://app.example.com/kiosk-play?runtime=x"))!!
        assertFalse(m.clear)
        val p = m.schedule.entries.single().payload
        assertEquals("v-2", p.versionId)
        assertEquals(2, p.versionNo)
        assertEquals("https://app.example.com/kiosk-play?runtime=x", p.playerUrl)
        assertEquals("always", m.schedule.entries.single().schedule.describe())
    }

    @Test fun `without player_url the page URL is derived from the frontend`() {
        val p = parse(publish())!!.schedule.entries.single().payload
        assertEquals(
            "https://app.example.com/kiosk-play?runtime=" +
                java.net.URLEncoder.encode("https://api.example.com/v1/kiosk-runtime/v-2?player=ABC123", "UTF-8"),
            p.playerUrl,
        )
    }

    @Test fun `a player_url on the API host is replaced by the frontend page`() {
        val p = parse(publish(playerUrl = "https://api.example.com/kiosk-play?runtime=x"))!!.schedule.entries.single().payload
        assertTrue(p.playerUrl.startsWith("https://app.example.com/kiosk-play?runtime="))
    }

    @Test fun `a clear is recognised and unusable messages are ignored`() {
        assertTrue(parse(JSONObject().put("action", "clear_kiosk_campaign").put("data", JSONObject.NULL))!!.clear)
        assertNull(KioskMessage.parse("not json", front))
        assertNull(parse(JSONObject().put("action", "publish_campaign")))
        assertNull(parse(publish().also { it.getJSONObject("data").put("url", "ftp://x") }))
        assertNull(parse(publish().also { it.getJSONObject("data").put("version_id", "") }))
    }

    @Test fun `page states come from the bridge or the title`() {
        assertEquals(KioskPageState.SESSION, KioskPageState.fromTitle("sxk:session"))
        assertEquals(KioskPageState.IDLE, KioskPageState.fromTitle("sxk:idle"))
        assertEquals(KioskPageState.NONE, KioskPageState.fromTitle("Visitor check-in"))
        assertEquals(KioskPageState.NONE, KioskPageState.fromTitle(null))
        assertEquals(KioskPageState.READY, KioskPageState.of("Ready"))
    }

    // ─── document validation ───

    @Test fun `documents are checked against their version`() {
        val payload = parse(publish())!!.schedule.entries.single().payload
        assertNull(validateKioskDocument(payload, document("v-2")))
        assertNotNull(validateKioskDocument(payload, document("v-1")))
        assertNotNull(validateKioskDocument(payload, document("v-2", schema = null)))
        assertNotNull(validateKioskDocument(payload, "<html>"))
        assertNotNull(validateKioskDocument(payload, document("v-2"), maxBytes = 10))
    }

    // ─── version swap ───

    @Test fun `a swap applies at once without a session, waits during one, then asks and forces`() {
        val start = 1_000_000L
        for (state in listOf(KioskPageState.IDLE, KioskPageState.READY, KioskPageState.NONE, KioskPageState.ERROR)) {
            assertEquals(KioskSwapDecision.APPLY, KioskSwapPolicy.decide(state, start, start, null))
        }
        assertEquals(KioskSwapDecision.WAIT, KioskSwapPolicy.decide(KioskPageState.SESSION, start, start + 14 * 60_000, null))
        val late = start + KioskSwapPolicy.MAX_WAIT_MS
        assertEquals(KioskSwapDecision.REQUEST_END, KioskSwapPolicy.decide(KioskPageState.SESSION, start, late, null))
        assertEquals(KioskSwapDecision.WAIT, KioskSwapPolicy.decide(KioskPageState.SESSION, start, late + 30_000, late))
        assertEquals(KioskSwapDecision.APPLY, KioskSwapPolicy.decide(KioskPageState.SESSION, start, late + KioskSwapPolicy.FORCE_AFTER_MS, late))
    }

    // ─── schedule messages ───

    @Test fun `a kiosk_schedule lists every campaign with its schedule and zone`() {
        val m = parse(JSONObject().put("action", "kiosk_schedule").put("data", JSONObject()
            .put("time_zone", "Asia/Karachi")
            .put("campaigns", JSONArray()
                .put(entry("breakfast", "b-1", schedule("startTime" to "06:00", "endTime" to "11:00", "days" to JSONArray(listOf(1, 2, 3, 4, 5)))))
                .put(entry("lunch", "l-1", schedule("startTime" to "11:00", "endTime" to "15:00"), source = "group")))))!!
        assertFalse(m.clear)
        assertEquals("Asia/Karachi", m.schedule.timeZone)
        assertEquals(listOf("b-1", "l-1"), m.schedule.entries.map { it.payload.versionId })
        assertEquals("Mon–Fri 06:00–11:00", m.schedule.entries.first().schedule.describe())
        assertEquals("group", m.schedule.entries.last().source)
    }

    @Test fun `an empty schedule means no kiosk, bad and repeated entries are skipped`() {
        assertTrue(parse(JSONObject().put("action", "kiosk_schedule").put("data", JSONObject().put("campaigns", JSONArray())))!!.clear)
        val mixed = parse(JSONObject().put("action", "kiosk_schedule").put("data", JSONObject().put("campaigns", JSONArray()
            .put(JSONObject().put("campaign_id", "x"))
            .put(entry("a", "a-1"))
            .put(entry("a", "a-2")))))!!
        assertEquals(listOf("a-1"), mixed.schedule.entries.map { it.payload.versionId })
        assertEquals("always", mixed.schedule.entries.single().schedule.describe())
        assertNull(mixed.schedule.timeZone)
    }

    // ─── schedule rules ───

    private fun s(vararg pairs: Pair<String, Any>) = KioskSchedule.fromJson(schedule(*pairs))

    @Test fun `always and all-day schedules`() {
        assertTrue(KioskSchedule.ALWAYS.activeAt(at(13, 3)))
        assertTrue(s("days" to JSONArray(listOf(5))).activeAt(at(13, 0)))
        assertFalse(s("days" to JSONArray(listOf(5))).activeAt(at(14, 0)))
        assertEquals("always", s("days" to JSONArray(listOf(0, 1, 2, 3, 4, 5, 6))).describe())
    }

    @Test fun `a daytime window includes its start and excludes its end`() {
        val w = s("startTime" to "06:00", "endTime" to "11:00")
        assertFalse(w.activeAt(at(13, 5, 59)))
        assertTrue(w.activeAt(at(13, 6)))
        assertTrue(w.activeAt(at(13, 10, 59)))
        assertFalse(w.activeAt(at(13, 11)))
    }

    @Test fun `an overnight window belongs to the day it starts`() {
        val fri = s("startTime" to "22:00", "endTime" to "02:00", "days" to JSONArray(listOf(5)))
        assertTrue(fri.activeAt(at(13, 22)))
        assertTrue("Sat 01:30 is Friday night", fri.activeAt(at(14, 1, 30)))
        assertFalse(fri.activeAt(at(14, 2)))
        assertFalse("Fri 01:00 belongs to Thursday night", fri.activeAt(at(13, 1)))
        assertFalse(fri.activeAt(at(14, 22)))
        assertTrue(fri.overnight)
    }

    @Test fun `dates are inclusive, also for the overnight part`() {
        val w = s("startDate" to "2026-11-13", "endDate" to "2026-11-13", "startTime" to "22:00", "endTime" to "02:00")
        assertFalse(w.activeAt(at(12, 23)))
        assertTrue(w.activeAt(at(13, 23)))
        assertTrue(w.activeAt(at(14, 1)))
        assertFalse(w.activeAt(at(14, 23)))
        assertEquals("every day all day (13 Nov–…)", s("startDate" to "2026-11-13").describe())
    }

    @Test fun `bad values are ignored rather than blocking the screen`() {
        val w = s("startTime" to "25:00", "endTime" to "11:00", "startDate" to "soon", "days" to JSONArray(listOf(9, "x")))
        assertFalse(w.hasTimes)
        assertNull(w.startDate)
        assertTrue(w.days.isEmpty())
        assertTrue(w.activeAt(at(13, 3)))
    }

    @Test fun `a schedule survives its own JSON`() {
        val w = s("startDate" to "2026-11-01", "startTime" to "22:00", "endTime" to "02:00", "days" to JSONArray(listOf(5, 1)))
        assertEquals(w, KioskSchedule.fromJson(w.toJson()))
        assertEquals("Mon, Fri 22:00–02:00 (1 Nov–…)", w.describe())
    }

    // ─── resolver ───

    private fun e(id: String, schedule: JSONObject?, source: String = "player", published: String = "2026-11-10T06:00:00.000Z"): KioskScheduleEntry {
        val payload = KioskPayload.fromJson(JSONObject()
            .put("campaign_id", id).put("name", id).put("version_id", "$id-1").put("version_no", 1)
            .put("published_at", published).put("url", "https://api.example.com/v1/kiosk-runtime/$id-1?player=A"), front)!!
        return KioskScheduleEntry(payload, KioskSchedule.fromJson(schedule), source)
    }

    private val breakfast = e("breakfast", schedule("startTime" to "06:00", "endTime" to "11:00", "days" to JSONArray(listOf(1, 2, 3, 4, 5))))
    private val lunch = e("lunch", schedule("startTime" to "11:00", "endTime" to "15:00"))
    private val late = e("late", schedule("startTime" to "22:00", "endTime" to "02:00"))

    @Test fun `two campaigns on one screen at different times, signage in between`() {
        val all = listOf(breakfast, lunch, late)
        assertEquals(breakfast, KioskScheduleResolver.activeAt(at(13, 7), all))
        assertEquals(lunch, KioskScheduleResolver.activeAt(at(13, 11), all))
        assertNull(KioskScheduleResolver.activeAt(at(13, 16), all))
        assertNull("breakfast is weekdays only", KioskScheduleResolver.activeAt(at(14, 7), all))
        assertEquals(late, KioskScheduleResolver.activeAt(at(14, 1), all))
    }

    @Test fun `own assignment beats a group, then the newest publish`() {
        val group = e("g", null, source = "group", published = "2026-11-12T00:00:00.000Z")
        val mine = e("m", null, published = "2026-11-01T00:00:00.000Z")
        val newer = e("n", null, published = "2026-11-11T00:00:00.000Z")
        assertEquals(mine, KioskScheduleResolver.activeAt(at(13, 9), listOf(group, mine)))
        assertEquals(newer, KioskScheduleResolver.activeAt(at(13, 9), listOf(mine, newer)))
    }

    @Test fun `the next change is the next window edge that changes what shows`() {
        val all = listOf(breakfast, lunch)
        val now = at(13, 7, 30)
        val next = KioskScheduleResolver.nextChange(now, all)!!
        assertEquals(at(13, 11), next)
        assertEquals("11:00", KioskScheduleResolver.describeChange(now, next))
        assertEquals(at(14, 11), KioskScheduleResolver.nextChange(at(13, 16), all))
        val monday = KioskScheduleResolver.nextChange(at(13, 16), listOf(breakfast))!!
        assertEquals(at(16, 6), monday)
        assertEquals("Mon 06:00", KioskScheduleResolver.describeChange(at(13, 16), monday))
        assertNull(KioskScheduleResolver.nextChange(at(13, 9), listOf(e("x", null))))
    }

    @Test fun `the screen clock follows the zone and daylight saving, unknown zones use the device`() {
        // 02:30 UTC on 13 Nov is 07:30 in Karachi (UTC+5): breakfast.
        val utc = parseIsoUtc("2026-11-13T02:30:00Z")!!
        assertEquals(at(13, 7, 30), KioskClock.wall(utc, "Asia/Karachi"))
        assertEquals(breakfast, KioskScheduleResolver.activeAt(KioskClock.wall(utc, "Asia/Karachi"), listOf(breakfast, lunch)))
        // New York: UTC-4 in summer, UTC-5 in winter.
        assertEquals(KioskWall(KioskWall.epochDayOf(2026, 7, 1), 8 * 60), KioskClock.wall(parseIsoUtc("2026-07-01T12:00:00Z")!!, "America/New_York"))
        assertEquals(KioskWall(KioskWall.epochDayOf(2026, 12, 1), 7 * 60), KioskClock.wall(parseIsoUtc("2026-12-01T12:00:00Z")!!, "America/New_York"))
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Karachi"))
            assertEquals(at(13, 7, 30), KioskClock.wall(utc, "Mars/Base"))
            assertEquals(at(13, 7, 30), KioskClock.wall(utc, null))
        } finally {
            TimeZone.setDefault(saved)
        }
    }

    @Test fun `fixed offsets as the CMS stores them are read too`() {
        val utc = parseIsoUtc("2026-11-13T02:30:00Z")!!
        assertEquals(at(13, 15, 30), KioskClock.wall(utc, "UTC+13:00"))
        assertEquals(at(13, 7, 30), KioskClock.wall(utc, "GMT+5"))
        assertEquals(at(13, 8, 0), KioskClock.wall(utc, "+05:30"))
        assertEquals(at(12, 21, 30), KioskClock.wall(utc, "utc-05:00"))
        assertNull(KioskClock.zoneOf("UTC+25:00"))
        assertNull(KioskClock.zoneOf("Mars/Base"))
        assertEquals("http://127.0.0.1:3000/kiosk-play", kioskWhere("http://127.0.0.1:3000/kiosk-play?runtime=x&player=ABC"))
    }

    @Test fun `calendar arithmetic matches the real calendar`() {
        assertEquals(Triple(2026, 11, 13), KioskWall.civil(KioskWall.epochDayOf(2026, 11, 13)))
        assertEquals(5, at(13, 0).dayOfWeek) // Friday
        assertEquals("2024-02-29", KioskWall(KioskWall.epochDayOf(2024, 2, 29), 0).dateKey)
        assertEquals("2026-03-01", KioskWall(KioskWall.epochDayOf(2026, 2, 28) + 1, 0).dateKey)
        assertEquals("2026-11-13T10:00:00.000Z", isoUtc(parseIsoUtc("2026-11-13T15:00:00+05:00")!!))
    }

    // ─── approvals ───

    private fun approvalJson(id: String, expires: String = "2026-11-14T10:00:00Z") = JSONObject()
        .put("request_id", id).put("campaign_id", "c-lunch").put("name", "Lunch kiosk")
        .put("version_id", "l-1").put("version_no", 1)
        .put("schedule", schedule("startTime" to "11:00", "endTime" to "15:00", "days" to JSONArray(listOf(1, 2, 3, 4, 5))))
        .put("replaces", JSONArray().put(JSONObject().put("campaign_id", "c-b").put("name", "Breakfast kiosk").put("schedule", JSONObject.NULL)))
        .put("expires_at", expires)
        .put("url", "https://api.example.com/v1/kiosk-runtime/l-1?player=A")
        .put("player_url", "https://app.example.com/kiosk-play?runtime=x")

    @Test fun `approvals are read from the schedule, bad ids skipped, duplicates kept once`() {
        val m = parse(JSONObject().put("action", "kiosk_schedule").put("data", JSONObject()
            .put("campaigns", JSONArray())
            .put("approvals", JSONArray().put(approvalJson("r-1")).put(approvalJson("r-1")).put(approvalJson("../x")))))!!
        val a = m.schedule.approvals.single()
        assertEquals("r-1", a.requestId)
        assertEquals("Lunch kiosk", a.name)
        assertEquals("Mon–Fri 11:00–15:00", a.schedule.describe())
        assertEquals("Breakfast kiosk", a.replaces.single().name)
        assertEquals("always", a.replaces.single().schedule.describe())
        val now = parseIsoUtc("2026-11-13T11:00:00Z")!!
        assertEquals("Expires in 23 h", a.expiresIn(now))
        assertFalse(a.expiredAt(now))
        assertTrue(a.expiredAt(parseIsoUtc("2026-11-14T10:00:00Z")!!))
        assertEquals(m.schedule.approvals, KioskScheduleSet.fromJson(m.schedule.toJson(), front).approvals)
    }

    @Test fun `the prompt never covers a customer session`() {
        assertTrue(kioskPromptAllowed(kioskShowing = false, state = KioskPageState.SESSION))
        assertTrue(kioskPromptAllowed(kioskShowing = true, state = KioskPageState.IDLE))
        assertFalse(kioskPromptAllowed(kioskShowing = true, state = KioskPageState.SESSION))
    }

    @Test fun `the decision request and how each answer is handled`() {
        assertEquals(
            "https://api.example.com/v1/kiosk-runtime/approvals/r-1?player=AB%20C",
            KioskApi.approvalUrl("https://api.example.com/v1/", "r-1", "AB C"),
        )
        assertEquals("""{"decision":"approve"}""", KioskApi.approvalBody(true))
        assertEquals(KioskApprovalSend.SENT, KioskApprovalSend.of(200))
        assertEquals(KioskApprovalSend.GONE, KioskApprovalSend.of(404))
        assertEquals(KioskApprovalSend.GONE, KioskApprovalSend.of(409))
        assertEquals(KioskApprovalSend.FAILED, KioskApprovalSend.of(500))
        assertEquals(KioskApprovalSend.FAILED, KioskApprovalSend.of(null))
        assertEquals(
            "https://api.example.com/v1/kiosk-runtime/v-1/status?player=ABC",
            KioskApi.statusUrl("https://api.example.com/v1/", "v-1", "ABC"),
        )
    }

    // ─── cache ───

    private fun tempCache(): KioskCache = KioskCache(Files.createTempDirectory("kiosk").toFile(), front)

    @Test fun `the schedule and each document survive a restart, with no temp files left`() {
        val cache = tempCache()
        val set = parse(JSONObject().put("action", "kiosk_schedule").put("data", JSONObject()
            .put("time_zone", "Asia/Karachi")
            .put("campaigns", JSONArray().put(entry("a", "a-1", schedule("startTime" to "06:00", "endTime" to "11:00"))))
            .put("approvals", JSONArray().put(approvalJson("r-1")))))!!.schedule
        cache.saveSchedule(set)
        cache.saveDocument(set.entries.single().payload, document("a-1"))
        val again = KioskCache(cache.directory, front)
        assertEquals(set, again.readSchedule())
        assertTrue(again.hasDocument("a-1"))
        assertEquals(document("a-1"), again.readDocument("a-1"))
        assertTrue(cache.directory.walk().none { it.name.endsWith(".part") })
    }

    @Test fun `documents no longer scheduled are pruned and clear empties the folder`() {
        val cache = tempCache()
        val a = e("a", null).payload
        val b = e("b", null).payload
        cache.saveDocument(a, document("a-1"))
        cache.saveDocument(b, document("b-1"))
        File(cache.directory, "docs/stray.json.part").writeText("x")
        cache.prune(setOf("a-1"))
        assertTrue(cache.hasDocument("a-1"))
        assertFalse(cache.hasDocument("b-1"))
        assertTrue(File(cache.directory, "docs").list()!!.toList() == listOf("a-1.json"))
        cache.clear()
        assertTrue(cache.directory.exists())
        assertTrue(cache.directory.list()!!.isEmpty())
        assertNull(cache.readSchedule())
    }

    @Test fun `damaged files read as nothing, and unsafe ids are never file names`() {
        val cache = tempCache()
        File(cache.directory, "schedule.json").writeText("{not json")
        assertNull(cache.readSchedule())
        assertFalse(cache.hasDocument("../../etc/passwd"))
        assertNull(cache.readDocument("../x"))
        val unsafe = e("a", null).payload.copy(versionId = "../x")
        try {
            cache.saveDocument(unsafe, "{}")
            throw AssertionError("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    }
}
