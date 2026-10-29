package com.signagex.ai.data.diagnostics

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncidentStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun report(id: String = "event-1", player: String = "bc8b41") = IncidentReport(
        id, "crash", "2026-10-29T00:00:00Z", player, "1.0.1", 1, "7.1.2", "RK3399",
        100, "session", "main", null, "trace", "test crash"
    )

    @Test fun survivesRestartUntilAcknowledged() {
        val dir = temp.newFolder()
        IncidentStore(dir).save(report())
        val restarted = IncidentStore(dir)
        var ack: (() -> Unit)? = null
        restarted.flush("bc8b41", 1) { payload, success, _ ->
            assertTrue(payload.contains("event-1")); ack = success
        }
        assertEquals(1, IncidentStore(dir).pending().size)
        ack!!()
        assertTrue(IncidentStore(dir).pending().isEmpty())
    }

    @Test fun failedAndMissingCallbacksAreRetriedWithoutChangingId() {
        val store = IncidentStore(temp.newFolder()); store.save(report())
        var calls = 0
        store.flush("bc8b41", 0) { _, _, fail -> calls++; fail() }
        store.flush("bc8b41", 1) { _, _, _ -> calls++ }
        store.flush("bc8b41", 2) { _, _, _ -> calls++ }
        assertEquals(2, calls)
        store.flush("bc8b41", 60_001) { payload, _, _ ->
            assertTrue(payload.contains("event-1")); calls++
        }
        assertEquals(3, calls)
        assertEquals("event-1", store.pending().single().event_id)
    }

    @Test fun doesNotSendToDifferentPlayer() {
        val store = IncidentStore(temp.newFolder()); store.save(report())
        store.flush("another-player", 0) { _, _, _ -> fail("wrong player") }
        assertEquals(1, store.pending().size)
    }

    @Test fun boundsDiskAndIgnoresInterruptedWrites() {
        val dir = temp.newFolder(); val store = IncidentStore(dir, 2)
        store.save(report("one")); store.save(report("two")); store.save(report("three"))
        dir.resolve("partial.tmp").writeText("{")
        dir.resolve("bad.json").writeText("not json")
        assertEquals(2, store.pending().size)
    }

    @Test fun publishExceptionLeavesReportQueued() {
        val store = IncidentStore(temp.newFolder()); store.save(report())
        store.flush("bc8b41", 0) { _, _, _ -> throw IllegalStateException("offline") }
        assertEquals(1, store.pending().size)
    }
}
