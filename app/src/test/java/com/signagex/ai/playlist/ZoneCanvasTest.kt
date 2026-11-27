package com.signagex.ai.playlist

import com.google.gson.Gson
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoneCanvasTest {

    private fun zone(x: Int, y: Int, w: Int, h: Int) =
        CampaignZone(id = 1, x = x, y = y, width = w, height = h, mediaItems = emptyList())

    // Portrait 1080 layout ("default 4": two zones stacked) as the backend sends it.
    private val portraitZones = listOf(zone(0, 0, 1080, 960), zone(0, 960, 1080, 960))
    private val landscapePreset = Resolution(1920, 1080)
    private val portraitCanvas = Resolution(1080, 1920)

    @Test
    fun `portrait layout scales from its canvas, not the landscape resolution`() {
        assertEquals(portraitCanvas, ZoneCanvas.resolve(portraitCanvas, landscapePreset, portraitZones))
    }

    @Test
    fun `landscape layout is unchanged`() {
        val zones = listOf(zone(0, 0, 960, 1080), zone(960, 0, 960, 1080))
        assertEquals(landscapePreset, ZoneCanvas.resolve(landscapePreset, landscapePreset, zones))
    }

    @Test
    fun `payload without a canvas keeps using the resolution`() {
        val zones = listOf(zone(0, 0, 1920, 1080))
        assertEquals(landscapePreset, ZoneCanvas.resolve(null, landscapePreset, zones))
    }

    @Test
    fun `zones that do not reach the canvas edge keep their margins`() {
        // A centred column: the furthest edge is 1000, but the canvas is 1080 wide.
        val zones = listOf(zone(80, 0, 920, 1920))
        assertEquals(portraitCanvas, ZoneCanvas.resolve(portraitCanvas, null, zones))
    }

    @Test
    fun `nested campaign without a canvas uses the furthest zone edge as before`() {
        val zones = listOf(zone(0, 0, 640, 720), zone(640, 0, 640, 720))
        assertEquals(Resolution(1280, 720), ZoneCanvas.resolve(null, null, zones))
    }

    @Test
    fun `zones saved in another space fall back to the resolution when they fit it`() {
        // An old vertical layout whose zones were stored landscape-shaped.
        val zones = listOf(zone(0, 0, 1920, 540), zone(0, 540, 1920, 540))
        assertEquals(landscapePreset, ZoneCanvas.resolve(portraitCanvas, landscapePreset, zones))
    }

    @Test
    fun `zones bigger than every size grow the canvas so nothing is cut off`() {
        val zones = listOf(zone(0, 0, 1200, 2000))
        assertEquals(Resolution(1200, 2000), ZoneCanvas.resolve(portraitCanvas, landscapePreset, zones))
    }

    @Test
    fun `editor rounding past the edge still counts as inside`() {
        val zones = listOf(zone(0, 0, 1081, 1921))
        assertEquals(portraitCanvas, ZoneCanvas.resolve(portraitCanvas, landscapePreset, zones))
    }

    @Test
    fun `zero or missing sizes are ignored`() {
        val zones = listOf(zone(0, 0, 500, 500))
        assertEquals(Resolution(500, 500), ZoneCanvas.resolve(Resolution(0, 0), Resolution(0, 1080), zones))
        assertEquals(Resolution(1, 1), ZoneCanvas.resolve(null, null, emptyList()))
    }

    @Test
    fun `canvas is read from the publish payload and from nested campaign items`() {
        val gson = Gson()
        val campaign = gson.fromJson(
            """{"playback_type":"campaign","campaign_id":"c","campaign_name":"n",
               "resolution":{"width":1920,"height":1080},"canvas":{"width":1080,"height":1920},
               "campaign_schedule":{"always_play":true},"campaign_settings":{"transition":"none","duration":"10","loop":true},
               "zones":[{"id":1,"x":0,"y":0,"width":1080,"height":960,"mediaItems":[
                 {"id":"m","mediaType":"campaign","canvas":{"width":1080,"height":1920},"zones":[]}]}],
               "is_paused":false}""",
            Campaign::class.java,
        )
        assertEquals(portraitCanvas, campaign.canvas)
        assertEquals(portraitCanvas, campaign.zones[0].mediaItems[0].canvas)

        val old = gson.fromJson(
            """{"id":"m","mediaType":"campaign","zones":[]}""",
            MediaItem::class.java,
        )
        assertNull(old.canvas)
    }
}
