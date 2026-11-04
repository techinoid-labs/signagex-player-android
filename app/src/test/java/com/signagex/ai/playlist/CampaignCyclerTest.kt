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
}
