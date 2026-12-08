package com.signagex.ai.data.kiosk

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** C8: approved breaks (`kiosk_schedule` data.interrupts). Same cases as Linux e579d9a. */
class KioskBreakTest {

    private val front = "https://app.example.com/"

    private fun at(iso: String) = parseIsoUtc(iso)!!

    private fun interrupt(id: String?, starts: String, ends: String, name: String? = null) = JSONObject().apply {
        id?.let { put("id", it) }
        name?.let { put("name", it) }
        put("starts_at", starts)
        put("ends_at", ends)
    }

    private fun message(vararg interrupts: JSONObject) = JSONObject()
        .put("action", "kiosk_schedule")
        .put("data", JSONObject()
            .put("campaigns", JSONArray())
            .put("approvals", JSONArray())
            .put("interrupts", JSONArray().apply { interrupts.forEach { put(it) } }))
        .toString()

    private fun schedule(vararg interrupts: JSONObject) = KioskMessage.parse(message(*interrupts), front)!!.schedule

    @Test
    fun `breaks are read, kept to 15 minutes, and bad ones skipped`() {
        val set = schedule(
            interrupt("a", "2026-12-03T10:00:00Z", "2026-12-03T10:00:30Z", name = "Promo"),
            interrupt("b", "2026-12-03T11:00:00Z", "2026-12-03T13:00:00Z"),
            interrupt("c", "soon", "2026-12-03T10:00:30Z"),
            interrupt("d", "2026-12-03T10:00:30Z", "2026-12-03T10:00:00Z"),
            interrupt(null, "2026-12-03T10:00:00Z", "2026-12-03T10:00:30Z"),
            interrupt("e", "2026-12-03T10:00:00Z", "2026-12-03T10:00:00Z"),
        )

        assertEquals(listOf("a", "b"), set.interrupts.map { it.id })
        assertEquals("Promo", set.interrupts[0].name)
        assertNull(set.interrupts[1].name)
        assertEquals(at("2026-12-03T11:15:00Z"), set.interrupts[1].endsAt)
        assertEquals("a", set.interruptAt(at("2026-12-03T10:00:10Z"))?.id)
        assertNull("end excluded", set.interruptAt(at("2026-12-03T10:00:30Z")))
        assertNull("not yet", set.interruptAt(at("2026-12-03T09:59:59Z")))
    }

    @Test
    fun `older messages without interrupts have no breaks`() {
        val raw = JSONObject().put("action", "kiosk_schedule").put("data", JSONObject().put("campaigns", JSONArray())).toString()
        assertTrue(KioskMessage.parse(raw, front)!!.schedule.interrupts.isEmpty())
    }

    @Test
    fun `breaks survive the schedule cache round trip`() {
        val set = schedule(interrupt("a", "2026-12-03T10:00:00Z", "2026-12-03T10:05:00Z", name = "Promo"))
        val back = KioskScheduleSet.fromJson(set.toJson(), front)
        assertEquals(set.interrupts, back.interrupts)
    }

    @Test
    fun `a break waits for the customer session, then runs to its end`() {
        val set = schedule(interrupt("i-1", "2026-12-03T10:00:00Z", "2026-12-03T10:00:35Z", name = "Promo"))
        val inside = at("2026-12-03T10:00:05Z")

        assertNull("never cut a customer off",
            KioskBreakPolicy.next(null, set, kioskActive = true, inSession = true, nowMillis = inside))
        assertNull("no kiosk on screen, nothing to step aside",
            KioskBreakPolicy.next(null, set, kioskActive = false, inSession = false, nowMillis = inside))

        val started = KioskBreakPolicy.next(null, set, kioskActive = true, inSession = false, nowMillis = inside)
        assertEquals("i-1", started?.id)

        // Once on it runs to its end, even if a session starts or the schedule drops it.
        assertSame(started, KioskBreakPolicy.next(started, KioskScheduleSet.EMPTY, kioskActive = true, inSession = true, nowMillis = at("2026-12-03T10:00:30Z")))

        assertNull("over: the kiosk comes back",
            KioskBreakPolicy.next(started, set, kioskActive = true, inSession = false, nowMillis = at("2026-12-03T10:00:35Z")))
    }

    @Test
    fun `the log lines match the contract`() {
        val named = KioskInterrupt("i", "Promo", at("2026-12-03T10:00:00Z"), at("2026-12-03T10:05:00Z"))
        assertEquals("break for approved content (Promo) until 2026-12-03T10:05:00.000Z", KioskBreakPolicy.startLine(named))
        assertEquals("break for approved content until 2026-12-03T10:05:00.000Z", KioskBreakPolicy.startLine(named.copy(name = null)))
        assertEquals("break over: kiosk back on screen", KioskBreakPolicy.END_LINE)
    }
}
