package com.signagex.ai.data.diagnostics

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectivityJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private fun event(id: String = "disconnect-1") = IncidentReport(
        id, "mqtt_disconnected", "2026-11-02T01:00:00Z", "bc8b41", "1.0.10", 10,
        "7.1.2", "RK3399", 100, "session", "connection-history", null, "", "MQTT disconnected",
        type = "WARNING", diagnostic_details = mapOf("network_type" to "ETHERNET")
    )
    @Test fun `reboot preserves pending event and original timestamp`() {
        val dir = temp.newFolder()
        ConnectivityJournal(dir).record(event())
        val restarted = ConnectivityJournal(dir)
        var sent = false
        restarted.flush("bc8b41", 1) { payload, _, _ ->
            assertTrue(payload.contains("disconnect-1"))
            assertTrue(payload.contains("2026-11-02T01:00:00Z"))
            assertTrue(payload.contains("ETHERNET")); sent = true
        }
        assertTrue(sent)
    }
    @Test fun `ack removes pending delivery but retains local evidence`() {
        val dir = temp.newFolder(); val journal = ConnectivityJournal(dir)
        journal.record(event())
        journal.flush("bc8b41", 1) { _, ack, _ -> ack() }
        val restarted = ConnectivityJournal(dir)
        restarted.flush("bc8b41", 2) { _, _, _ -> fail("already acknowledged") }
        assertEquals("disconnect-1", restarted.history().single().event_id)
    }
    @Test fun `failed delivery retries with the same event id`() {
        val journal = ConnectivityJournal(temp.newFolder()); journal.record(event())
        journal.flush("bc8b41", 1) { _, _, failed -> failed() }
        var sent = false
        journal.flush("bc8b41", 2) { payload, _, _ ->
            assertTrue(payload.contains("disconnect-1")); sent = true
        }
        assertTrue(sent)
    }
    @Test fun `history is bounded and never delivered to another player`() {
        val journal = ConnectivityJournal(temp.newFolder(), 2)
        journal.record(event("one")); journal.record(event("two")); journal.record(event("three"))
        assertEquals(2, journal.history().size)
        journal.flush("different-player", 1) { _, _, _ -> fail("wrong player") }
    }
    @Test fun `oversized event cannot consume disk budget`() {
        val journal = ConnectivityJournal(temp.newFolder())
        try { journal.record(event().copy(log = "x".repeat(9000))); fail("oversized accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(journal.history().isEmpty())
    }
    @Test fun `replay is limited to five events per flush`() {
        val journal = ConnectivityJournal(temp.newFolder())
        repeat(10) { journal.record(event("event-$it")) }
        var count = 0
        journal.flush("bc8b41", 1) { _, ack, _ -> count++; ack() }
        assertEquals(5, count)
    }
    @Test fun `reconnect storm has bounded writes per minute`() {
        val limiter = ConnectivityRateLimit()
        repeat(30) { assertTrue(limiter.accept("mqtt_connected", it.toLong())) }
        assertFalse(limiter.accept("mqtt_disconnected", 31))
        assertTrue(limiter.accept("mqtt_disconnected", 60_000))
    }
    @Test fun `repeated failures are suppressed without suppressing recovery`() {
        val limiter = ConnectivityRateLimit()
        assertTrue(limiter.accept("mqtt_connect_failed", 0))
        assertFalse(limiter.accept("mqtt_connect_failed", 100))
        assertTrue(limiter.accept("mqtt_connected", 200))
        assertTrue(limiter.accept("mqtt_connect_failed", 60_000))
    }
}
