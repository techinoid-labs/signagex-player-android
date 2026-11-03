package com.signagex.ai.data.interactivity

import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignSchedule
import com.signagex.ai.domain.model.campaign.CampaignSettings
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.domain.model.interactivity.Trigger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Repeat, target region and Local API attributes. */
class InteractivityPhase2Test {

    private fun media(id: String) = MediaItem(mediaType = "image", mediaUrl = "https://x/$id.jpg", id = id)

    private fun zone(id: Int, name: String?, vararg items: MediaItem) =
        CampaignZone(id = id, x = 0, y = 0, width = 100, height = 100, mediaItems = items.toList(), name = name)

    private fun campaign(id: String, vararg zones: CampaignZone) = Campaign(
        playback_type = "campaign",
        campaign_id = id,
        campaign_name = id,
        resolution = Resolution(1920, 1080),
        campaign_schedule = CampaignSchedule(always_play = true, period = null),
        campaign_settings = CampaignSettings(transition = "none", duration = "10", loop = true),
        zones = zones.toList(),
        is_paused = false,
    )

    @Test
    fun `repeat multiplies the action's play time`() {
        val zones = listOf(zone(1, null, media("a")))
        assertEquals(30, InteractivityCampaignMapper.displayDurationSeconds(zones, Trigger(duration = 10, repeat = 3)))
        assertEquals(10, InteractivityCampaignMapper.displayDurationSeconds(zones, Trigger(duration = 10)))
        assertEquals(10, InteractivityCampaignMapper.displayDurationSeconds(zones, Trigger(duration = 10, repeat = 0)))
    }

    @Test
    fun `target region replaces only that region of the campaign on screen`() {
        val header = zone(1, "Header", media("logo"))
        val main = zone(2, "Main", media("loop"))
        val host = campaign("loop", header, main)
        val content = campaign("trigger", zone(1, null, media("promo")))

        val targeted = InteractivityCampaignMapper.intoRegion(host, content, " main ")!!
        assertEquals("trigger", targeted.campaign_id)
        assertSame(header, targeted.zones[0])
        assertEquals(listOf("promo"), targeted.zones[1].mediaItems.map { it.id })

        // By number too; unknown or blank regions fall back to full screen.
        assertEquals(listOf("promo"), InteractivityCampaignMapper.intoRegion(host, content, "1")!!.zones[0].mediaItems.map { it.id })
        assertNull(InteractivityCampaignMapper.intoRegion(host, content, "Footer"))
        assertNull(InteractivityCampaignMapper.intoRegion(host, content, ""))
    }

    private val store = mutableMapOf<String, Any>()

    private fun withStore() {
        LocalApiServer.attributes = object : LocalApiServer.Attributes {
            override fun all(): Map<String, Any> = store.toMap()
            override fun set(changes: Map<String, Any?>) {
                changes.forEach { (k, v) -> if (v == null) store.remove(k) else store[k] = v }
            }
        }
    }

    @After
    fun tearDown() {
        LocalApiServer.attributes = null
    }

    @Test
    fun `attribute endpoints set, read and delete`() {
        withStore()
        assertEquals(200, LocalApiServer.route(null, "PUT", "/attribute/temperature/21").first)
        assertEquals(200, LocalApiServer.route(null, "POST", "/attribute/mode", query = "value=quiet%20hours").first)
        assertEquals(200, LocalApiServer.route(null, "POST", "/attribute/count", requestBody = """{"value": 3}""").first)
        assertEquals(mapOf("temperature" to "21", "mode" to "quiet hours", "count" to 3), store)

        val (code, body) = LocalApiServer.route(null, "GET", "/attribute/mode")
        assertEquals(200, code)
        assertEquals("quiet hours", body.getString("value"))
        assertEquals(3, JSONObject(LocalApiServer.route(null, "GET", "/attribute").second.toString()).getInt("count"))

        assertEquals(200, LocalApiServer.route(null, "DELETE", "/attribute/mode").first)
        assertEquals(404, LocalApiServer.route(null, "GET", "/attribute/mode").first)
        assertEquals(400, LocalApiServer.route(null, "PUT", "/attribute/empty").first)
    }

    @Test
    fun `attribute endpoints answer 503 before the store is ready`() {
        assertEquals(503, LocalApiServer.route(null, "GET", "/attribute").first)
    }
}
