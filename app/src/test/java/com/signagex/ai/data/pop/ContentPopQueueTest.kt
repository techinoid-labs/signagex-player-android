package com.signagex.ai.data.pop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentPopQueueTest {
    private var nextId = 0
    private fun id() = "id-${nextId++}"

    private fun ms(iso: String) = ContentPopQueue.parseIsoUtc(iso)!!

    private fun play(
        at: String,
        content: String = "c1",
        status: String = ContentPlayReport.STATUS_COMPLETED,
        reason: String = ContentPlayReport.REASON_SCHEDULED,
        seconds: Int = 10,
        touched: Boolean = false,
        campaign: String? = null,
        entity: String? = null,
        playlist: String? = null,
        percent: Int? = null,
        error: String? = null,
    ) = PlayRecord(content, ms(at), seconds, status, reason, touched, campaign, 1, "Zone 1", entity, playlist, percent, error)

    @Test
    fun playsOnTheSameUtcDayMergeAndKeepTheLastPlayedAt() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z"), ::id)
        q.record(play("2026-11-02T23:59:50.000Z"), ::id)
        q.record(play("2026-11-02T12:00:00.000Z"), ::id) // arrives out of order

        val e = q.snapshot().single()
        assertEquals(3, e.playCount)
        assertEquals(30, e.playbackTime)
        assertEquals("2026-11-02T23:59:50.000Z", e.toReport().playedAt)
        assertEquals("id-0", e.clientEventId)
    }

    @Test
    fun playsAcrossUtcMidnightGetOneEntryPerDay() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T23:59:00.000Z"), ::id)
        q.record(play("2026-11-03T00:00:10.000Z"), ::id)
        q.record(play("2026-11-03T00:01:00.000Z"), ::id)

        val byDay = q.snapshot().associateBy { it.utcDay }
        assertEquals(setOf("2026-11-02", "2026-11-03"), byDay.keys)
        assertEquals(1, byDay.getValue("2026-11-02").playCount)
        assertEquals("2026-11-02T23:59:00.000Z", byDay.getValue("2026-11-02").toReport().playedAt)
        assertEquals(2, byDay.getValue("2026-11-03").playCount)
        assertEquals("2026-11-03T00:01:00.000Z", byDay.getValue("2026-11-03").toReport().playedAt)
        assertNotEquals(byDay.getValue("2026-11-02").clientEventId, byDay.getValue("2026-11-03").clientEventId)
    }

    @Test
    fun statusReasonAndContentEachGetTheirOwnEntry() {
        val q = ContentPopQueue()
        val at = "2026-11-02T10:00:00.000Z"
        q.record(play(at), ::id)
        q.record(play(at, status = ContentPlayReport.STATUS_PARTIAL), ::id)
        q.record(play(at, status = ContentPlayReport.STATUS_FAILED), ::id)
        q.record(play(at, reason = "touch_region"), ::id)
        q.record(play(at, reason = ContentPlayReport.REASON_INTERACTIVITY), ::id) // same bucket as touch_region
        q.record(play(at, content = "c2"), ::id)

        val entries = q.snapshot()
        assertEquals(5, entries.size)
        val interactivity = entries.single { it.playbackReason == ContentPlayReport.REASON_INTERACTIVITY }
        assertEquals(2, interactivity.playCount)
        assertEquals(entries.size, entries.map { it.clientEventId }.toSet().size)
    }

    @Test
    fun reasonsAreMappedOntoTheContractSet() {
        assertEquals("interactivity", ContentPlayReport.normalizeReason("interactivity"))
        assertEquals("interactivity", ContentPlayReport.normalizeReason("touch"))
        assertEquals("interactivity", ContentPlayReport.normalizeReason("key_press"))
        assertEquals("on_demand", ContentPlayReport.normalizeReason("on_demand"))
        assertEquals("api", ContentPlayReport.normalizeReason("api"))
        assertEquals("fallback", ContentPlayReport.normalizeReason("FALLBACK"))
        assertEquals("scheduled", ContentPlayReport.normalizeReason("something_new"))
        assertEquals("scheduled", ContentPlayReport.normalizeReason(null))
    }

    @Test
    fun touchedAndDiagnosticsFollowTheEntry() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z", touched = true, campaign = "camp-a"), ::id)
        q.record(play("2026-11-02T10:01:00.000Z", touched = false, campaign = "camp-a"), ::id)
        val r = q.snapshot().single().toReport()
        assertEquals(true, r.userTouched)
        assertEquals("camp-a", r.campaignId)
        assertEquals(1, r.zoneId)
        assertEquals("Zone 1", r.zoneName)

        val untouched = ContentPopQueue().apply { record(play("2026-11-02T10:00:00.000Z"), ::id) }
        assertNull("user_touched is left out unless true", untouched.snapshot().single().toReport().userTouched)
    }

    @Test
    fun aSentEntryIsSealedAndNewPlaysOpenANewEntry() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z"), ::id)
        val batch = q.takeBatch(200)
        assertEquals(1, batch.size)
        assertTrue(batch.single().sealed)

        q.record(play("2026-11-02T10:05:00.000Z"), ::id)
        val entries = q.snapshot()
        assertEquals(2, entries.size)
        assertEquals("sent entry keeps its id and count", 1, entries.single { it.clientEventId == "id-0" }.playCount)

        // Removal after a 201 only touches what was confirmed.
        q.remove(setOf("id-0"))
        assertEquals(listOf("id-1"), q.snapshot().map { it.clientEventId })
    }

    @Test
    fun batchesAreOldestFirstAndCapped() {
        val q = ContentPopQueue()
        for (i in 0 until 5) q.record(play("2026-11-0${5 - i}T10:00:00.000Z"), ::id)
        val batch = q.takeBatch(2)
        assertEquals(listOf("2026-11-01", "2026-11-02"), batch.map { it.utcDay })
        assertEquals(2, q.snapshot().count { it.sealed })
    }

    @Test
    fun mqttOnlyEntriesStayUntilRestConfirmsAndOldPlaysGoAfter30Days() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z", content = "mqtt"), ::id)
        q.record(play("2026-11-02T10:00:00.000Z", content = "rest"), ::id)
        q.record(play("2026-10-01T10:00:00.000Z", content = "ancient"), ::id)
        val now = ms("2026-11-02T11:00:00.000Z")
        val batch = q.takeBatch(200)
        q.markMqttSent(setOf(batch.single { it.contentId == "mqtt" }.clientEventId), now)

        // Within 15 min the MQTT copy is not repeated; the REST-only entry is due.
        assertEquals(listOf("ancient", "rest"), q.dueForMqtt(batch, now + 60_000).map { it.contentId }.sorted())

        assertEquals("only the 30-day-old play goes now", 1, q.prune(now))
        assertEquals(setOf("mqtt", "rest"), q.snapshot().map { it.contentId }.toSet())

        // Contract v3 §4.4: an MQTT copy is not a confirmation, so the entry stays (it used to go after 24 h).
        assertEquals(0, q.prune(now + 25 * 60 * 60_000L))
        assertEquals(setOf("mqtt", "rest"), q.snapshot().map { it.contentId }.toSet())
        // Only REST confirming it (remove) or the 30-day limit takes it out.
        assertEquals(2, q.prune(ms("2026-12-02T10:00:00.000Z")))
        assertTrue(q.isEmpty())
    }

    @Test
    fun differentCampaignsNeverShareAnEntry() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z", campaign = "camp-a"), ::id)
        q.record(play("2026-11-02T10:01:00.000Z", campaign = "camp-b"), ::id)
        q.record(play("2026-11-02T10:02:00.000Z", campaign = "camp-a"), ::id)
        val byCampaign = q.snapshot().associate { it.campaignId to it.playCount }
        assertEquals(mapOf("camp-a" to 2, "camp-b" to 1), byCampaign)
    }

    @Test
    fun playlistAndKindAreKeptApart() {
        val q = ContentPopQueue()
        q.record(play("2026-11-02T10:00:00.000Z", playlist = "pl-1"), ::id)
        q.record(play("2026-11-02T10:01:00.000Z", playlist = "pl-2"), ::id)
        q.record(play("2026-11-02T10:02:00.000Z"), ::id)
        q.record(play("2026-11-02T10:03:00.000Z", playlist = "pl-1"), ::id)
        q.record(play("2026-11-02T10:04:00.000Z", content = "app-1", entity = "web_app"), ::id)
        val reports = q.snapshot().map { it.toReport() }
        assertEquals(2, reports.single { it.sourcePlaylistId == "pl-1" }.playCount)
        assertEquals(1, reports.single { it.sourcePlaylistId == "pl-2" }.playCount)
        assertEquals(1, reports.single { it.sourcePlaylistId == null && it.contentId == "c1" }.playCount)
        val app = reports.single { it.contentId == "app-1" }
        assertEquals("web_app", app.entityType)
        assertNull(reports.single { it.sourcePlaylistId == "pl-2" }.entityType)
    }

    @Test
    fun partialPlaysSendTheirAveragePercent() {
        val q = ContentPopQueue()
        val partial = ContentPlayReport.STATUS_PARTIAL
        q.record(play("2026-11-02T10:00:00.000Z", status = partial, percent = 40), ::id)
        q.record(play("2026-11-02T10:01:00.000Z", status = partial, percent = 61), ::id)
        val r = q.snapshot().single().toReport()
        assertEquals(2, r.playCount)
        assertEquals(50, r.completionPercent)

        val done = ContentPopQueue().apply { record(play("2026-11-02T10:00:00.000Z", percent = 80), ::id) }
        assertNull("completed plays send no percent", done.snapshot().single().toReport().completionPercent)
    }

    @Test
    fun failedPlaysKeepTheirReasonApart() {
        val q = ContentPopQueue()
        val failed = ContentPlayReport.STATUS_FAILED
        q.record(play("2026-11-02T10:00:00.000Z", status = failed, error = "video_error: ERROR_CODE_IO"), ::id)
        q.record(play("2026-11-02T10:01:00.000Z", status = failed, error = "file_missing"), ::id)
        q.record(play("2026-11-02T10:02:00.000Z", status = failed, error = "file_missing"), ::id)
        val reports = q.snapshot().map { it.toReport() }
        assertEquals(2, reports.size)
        assertEquals(2, reports.single { it.errorMessage == "file_missing" }.playCount)

        val ok = ContentPopQueue().apply { record(play("2026-11-02T10:00:00.000Z", error = "ignored"), ::id) }
        assertNull("only failed plays carry an error", ok.snapshot().single().toReport().errorMessage)
    }

    @Test
    fun oldQueuedEntriesWithoutTheNewFieldsStillSend() {
        // A queue saved by 1.0.33 has none of the v3 fields: Gson leaves them null/0.
        val json = "[{\"contentId\":\"c1\",\"utcDay\":\"2026-11-02\",\"status\":\"partial\",\"playbackReason\":\"scheduled\",\"playCount\":2,\"playbackTime\":9,\"lastPlayedAtMs\":1793577600000,\"clientEventId\":\"old-1\"}]"
        val old: List<PendingContentPlay> = com.google.gson.Gson().fromJson(json, object : com.google.gson.reflect.TypeToken<List<PendingContentPlay>>() {}.type)
        val r = ContentPopQueue(old).snapshot().single().toReport()
        assertEquals("old-1", r.clientEventId)
        assertNull(r.completionPercent)
        assertNull(r.entityType)
        assertNull(r.sourcePlaylistId)
    }

    @Test
    fun parsesIsoUtc() {
        assertEquals(0L, ContentPopQueue.parseIsoUtc("1970-01-01T00:00:00Z"))
        assertEquals(1_000L, ContentPopQueue.parseIsoUtc("1970-01-01T00:00:01.000Z"))
        assertNull(ContentPopQueue.parseIsoUtc("tomorrow"))
        assertNull(ContentPopQueue.parseIsoUtc(null))
        assertFalse(ContentPopQueue.utcDay(ms("2026-11-03T00:00:00.000Z")) == "2026-11-02")
    }
}
