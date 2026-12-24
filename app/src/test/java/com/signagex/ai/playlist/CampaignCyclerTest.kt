package com.signagex.ai.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CampaignCyclerTest {
    @Test
    fun `missing saved playlist is not consumed or parsed as JSON`() {
        val cycler = CampaignCycler()
        for (input in listOf("", " ", "\n\t")) {
            assertFalse(cycler.parse(input))
            assertTrue(cycler.getCampaignList().isEmpty())
        }
    }

    /**
     * The CMS sets the play order (Content in Player drag and drop) by the order of
     * playerCampaigns in publish_campaign. The loop must play them exactly in that order:
     * nothing here may re-sort them (by type, name, id or duration).
     */
    @Test
    fun `plays campaigns in the order the payload lists them`() {
        val keys = listOf("web_app_instance_w2", "content_c1", "zz-campaign", "aa-playlist", "composition_k9")
        val campaigns = keys.joinToString(",") { key ->
            """{"playback_type":"campaign","campaign_id":"$key","campaign_name":"$key","is_paused":false,"zones":[]}"""
        }
        val paused = """{"playback_type":"campaign","campaign_id":"paused","campaign_name":"p","is_paused":true,"zones":[]}"""
        val json = """{"action":"publish_campaign","sender":"signagex_web","data":{"success":true,"playerCampaigns":[$campaigns,$paused]}}"""

        val cycler = CampaignCycler()
        assertTrue(cycler.parse(json))

        assertEquals(keys, cycler.getCampaignList().map { it.campaign_id })
        val played = (0 until keys.size * 2).map { cycler.getNextCampaign()?.campaign_id }
        assertEquals(keys + keys, played)
    }

    /**
     * A web app placed on a published screen layout's canvas arrives as mediaType "content"
     * with its URL in settings.iframeSrc and an empty (or placeholder) mediaUrl. It used to
     * become a blank "text/html" page, and the empty URL held the download screen.
     */
    @Test
    fun `a web app on a layout canvas plays as a web app`() {
        val frame = "https://api.example.com/v1/web-app-instance-offline/824e20a5-7f58-49b9-99d8-c44e3e665dff?v=1"
        fun zone(id: Int, mediaUrl: String, settings: String) =
            """{"id":$id,"x":0,"y":0,"width":960,"height":1080,"mediaItems":[{"id":"zone${id}_media1","mediaType":"content","mediaUrl":"$mediaUrl","settings":$settings}]}"""
        val zones = listOf(
            zone(1, "", """{"duration":10,"kind":"web-app-iframe","iframeSrc":"$frame"}"""),
            zone(2, "https://placehold.co/300x200/FFFFFF/FFFFFF?text=+", """{"duration":10,"kind":"web-app-iframe","iframeSrc":"$frame"}"""),
            zone(3, "https://cdn.example.com/a.png", """{"duration":10,"kind":"image/png"}"""),
            zone(4, "", """{"duration":10,"kind":"web-app-iframe"}"""),
        ).joinToString(",")
        val json = """{"action":"publish_campaign","sender":"signagex_web","data":{"success":true,"playerCampaigns":[{"playback_type":"campaign","campaign_id":"composition_k1","campaign_name":"L","is_paused":false,"zones":[$zones]}]}}"""

        val cycler = CampaignCycler()
        assertTrue(cycler.parse(json))
        val items = cycler.getCampaignList().single().zones.map { it.mediaItems.single() }

        // With or without a placeholder picture: a web app, at its player URL.
        for (item in items.take(2)) {
            assertEquals("web_app_instance", item.mediaType)
            assertEquals(frame, item.mediaUrl)
        }
        // Other canvas objects keep the type their URL gives.
        assertEquals("image/png", items[2].mediaType)
        assertEquals("https://cdn.example.com/a.png", items[2].mediaUrl)
        // No web app URL to play: unchanged (a page with nothing to download).
        assertEquals("text/html", items[3].mediaType)
        assertEquals("", items[3].mediaUrl)
    }
}
