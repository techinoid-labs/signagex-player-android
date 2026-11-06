package com.signagex.ai.adslot

import com.signagex.ai.adslot.model.AdSlotItem
import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.adslot.playback.ResolvedAdPlay
import com.signagex.ai.adslot.pop.ProofOfPlayMapper
import com.signagex.ai.adslot.pop.ProofOfPlayOutbox
import com.signagex.ai.adslot.pop.ProofOfPlayRequest
import com.signagex.ai.adslot.pop.ProofOfPlayStore
import com.signagex.ai.adslot.pop.SendOutcome
import com.signagex.ai.domain.model.common.MediaItem
import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofOfPlayOutboxTest {

    /** A store that round-trips through JSON, like the real SharedPreferences one. */
    private class JsonStore : ProofOfPlayStore {
        private val gson = Gson()
        var raw: String? = null
        override fun load(): List<ProofOfPlayRequest> =
            raw?.let { gson.fromJson(it, Array<ProofOfPlayRequest>::class.java).toList() } ?: emptyList()

        override fun save(requests: List<ProofOfPlayRequest>) {
            raw = gson.toJson(requests.toTypedArray())
        }
    }

    private fun request(n: Int) = ProofOfPlayRequest(
        player_code = "3675F7", ad_campaign_id = "ad", campaign_id = "c", ad_campaign_item_id = "i",
        content_id = "content", slot_timeline_id = "tl", ad_zone_id = "az", zone_id = 1,
        zone_name = "Zone 1", creative_name = "x.jpg", creative_url = "http://x/x.jpg",
        media_type = "image/jpeg", status = "completed", duration_seconds = 10,
        completion_percent = 100, played_at = "2026-11-06T10:00:0$n.000Z", client_event_id = "evt-$n",
    )

    @Test
    fun sentPlaysLeaveTheQueue() = runBlocking {
        val outbox = ProofOfPlayOutbox(JsonStore())
        outbox.enqueue(request(1))
        outbox.enqueue(request(2))
        val sent = mutableListOf<String?>()
        val left = outbox.drain { sent += it.client_event_id; SendOutcome.SENT }
        assertEquals(0, left)
        assertEquals(listOf("evt-1", "evt-2"), sent)
    }

    @Test
    fun aTemporaryFailureKeepsThatPlayAndEverythingAfterIt() = runBlocking {
        val outbox = ProofOfPlayOutbox(JsonStore())
        (1..4).forEach { outbox.enqueue(request(it)) }
        var calls = 0
        val left = outbox.drain {
            calls++
            if (it.client_event_id == "evt-2") SendOutcome.RETRY else SendOutcome.SENT
        }
        // Stops at the first failure: one timeout, not one per queued play.
        assertEquals(2, calls)
        assertEquals(3, left)
        val resent = mutableListOf<String?>()
        outbox.drain { resent += it.client_event_id; SendOutcome.SENT }
        assertEquals(listOf("evt-2", "evt-3", "evt-4"), resent)
    }

    @Test
    fun refusedPlaysAreDroppedNotRetriedForever() = runBlocking {
        val outbox = ProofOfPlayOutbox(JsonStore())
        outbox.enqueue(request(1))
        outbox.enqueue(request(2))
        val left = outbox.drain { if (it.client_event_id == "evt-1") SendOutcome.DROP else SendOutcome.SENT }
        assertEquals(0, left)
    }

    @Test
    fun aFailedResendIsNotDuplicated() = runBlocking {
        val outbox = ProofOfPlayOutbox(JsonStore())
        outbox.enqueue(request(1))
        repeat(5) { outbox.drain { SendOutcome.RETRY } }
        assertEquals(1, outbox.size())
    }

    /** Many zones reporting at once while the queue is being sent: nothing is lost or doubled. */
    @Test
    fun concurrentPlaysAndSendsLoseNothing() = runBlocking {
        val store = JsonStore()
        val outbox = ProofOfPlayOutbox(store)
        val delivered = java.util.Collections.synchronizedList(mutableListOf<String?>())
        val jobs = (1..200).map { n ->
            async(Dispatchers.Default) {
                outbox.enqueue(request(n % 10).copy(client_event_id = "evt-$n"))
                // Every third send fails, as on a flaky network.
                outbox.drain { r ->
                    if ((r.client_event_id!!.removePrefix("evt-").toInt() + n) % 3 == 0) {
                        SendOutcome.RETRY
                    } else {
                        delivered += r.client_event_id
                        SendOutcome.SENT
                    }
                }
            }
        }
        jobs.awaitAll()
        outbox.drain { delivered += it.client_event_id; SendOutcome.SENT }
        assertEquals(0, outbox.size())
        assertEquals((1..200).map { "evt-$it" }.toSet(), delivered.toSet())
        // Each play delivered exactly once.
        assertEquals(200, delivered.size)
    }

    @Test
    fun anOfflineQueueKeepsTheNewestPlays() = runBlocking {
        val outbox = ProofOfPlayOutbox(JsonStore(), maxPending = 3)
        (1..5).forEach { outbox.enqueue(request(it)) }
        val kept = mutableListOf<String?>()
        outbox.drain { kept += it.client_event_id; SendOutcome.SENT }
        assertEquals(listOf("evt-3", "evt-4", "evt-5"), kept)
    }

    @Test
    fun httpCodes() {
        assertEquals(SendOutcome.SENT, ProofOfPlayOutbox.classify(200))
        assertEquals(SendOutcome.SENT, ProofOfPlayOutbox.classify(201))
        assertEquals(SendOutcome.DROP, ProofOfPlayOutbox.classify(400))
        assertEquals(SendOutcome.DROP, ProofOfPlayOutbox.classify(404))
        assertEquals(SendOutcome.RETRY, ProofOfPlayOutbox.classify(401))
        assertEquals(SendOutcome.RETRY, ProofOfPlayOutbox.classify(429))
        assertEquals(SendOutcome.RETRY, ProofOfPlayOutbox.classify(500))
        assertEquals(SendOutcome.RETRY, ProofOfPlayOutbox.classify(503))
        assertEquals(SendOutcome.RETRY, ProofOfPlayOutbox.classify(null))
    }

    /** Old queued plays (saved before client_event_id existed) still load and send. */
    @Test
    fun oldQueuedPlaysStillLoad() = runBlocking {
        val store = JsonStore()
        store.raw = """[{"player_code":"P","ad_campaign_id":"a","campaign_id":"c","ad_campaign_item_id":"i",
            "content_id":"x","slot_timeline_id":"t","ad_zone_id":"z","zone_id":1,"zone_name":"Zone 1",
            "creative_name":"x","creative_url":"u","media_type":"image/jpeg","status":"completed",
            "duration_seconds":5,"completion_percent":100,"played_at":"2026-11-01T00:00:00.000Z"}]"""
        val outbox = ProofOfPlayOutbox(store)
        val sent = mutableListOf<ProofOfPlayRequest>()
        outbox.drain { sent += it; SendOutcome.SENT }
        assertEquals(1, sent.size)
        assertEquals(null, sent[0].client_event_id)
    }

    @Test
    fun theMapperSendsWhenThePlayStartedAndItsOwnId() {
        val slot = AdSlotPayload(
            slot_timeline_id = "tl-1", ad_zone_id = "az-1", ad_campaign_id = "ad-1",
            items = listOf(AdSlotItem(ad_campaign_item_id = "item-1", content_id = "content-1", mediaUrl = "https://cdn/x/summer.mp4?sig=1")),
        )
        val media = MediaItem(mediaType = "video/mp4", mediaUrl = "https://cdn/x/summer.mp4?sig=1", id = "m-1")
        val play = ResolvedAdPlay(
            originalMediaId = "m-1", slot = slot, resolvedMedia = media, zoneId = 2, zoneName = "Zone 2",
            layoutCampaignId = "camp-1", daypart = "morning", durationSeconds = 15, startedAtMs = 1_762_423_200_000L,
        )
        val other = play.copy()
        val r = ProofOfPlayMapper.toRequest(play, "3675F7", "completed", 100)
        assertEquals("2025-11-06T10:00:00.000Z", r.played_at)
        assertEquals(play.clientEventId, r.client_event_id)
        assertEquals("summer.mp4", r.creative_name)
        assertEquals("item-1", r.ad_campaign_item_id)
        assertEquals("content-1", r.content_id)
        assertTrue(r.client_event_id!!.isNotBlank())
        // Two plays never share an id (a copy keeps it, a new play gets its own).
        val second = ResolvedAdPlay(
            originalMediaId = "m-1", slot = slot, resolvedMedia = media, zoneId = 2, zoneName = "Zone 2",
            layoutCampaignId = "camp-1", daypart = "morning", durationSeconds = 15,
        )
        assertEquals(play.clientEventId, other.clientEventId)
        assertNotEquals(play.clientEventId, second.clientEventId)
    }
}
