package com.signagex.ai.data.interactivity

import com.signagex.ai.data.pop.PopTarget
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.domain.model.interactivity.Content
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Trigger content is reported by its library id (the backend sends it as `id`, no `item_id`). */
class TriggerPlayIdTest {

    private val lib = "030367c9-b61a-4a13-acb8-476bc6afea33"

    private fun zone(vararg items: MediaItem) =
        CampaignZone(id = 1, x = 0, y = 0, width = 1920, height = 1080, mediaItems = items.toList(), name = null)

    @Test
    fun `library items of a trigger get their id as item_id`() {
        val image = MediaItem(mediaType = "image/png", mediaUrl = "https://x/a.png", id = lib)
        val campaign = InteractivityCampaignMapper.toCampaign(
            Interactivity(id = "it-1", name = "Run now"),
            Trigger(duration = 12, content = listOf(Content(id = lib, zones = listOf(zone(image))))),
        )!!
        val item = campaign.zones.first().mediaItems.first()
        assertEquals(lib, item.item_id)
        assertEquals(PopTarget(lib, null), PopTarget.resolve(item.mediaType, item.mediaUrl, item.item_id, null))
    }

    @Test
    fun `web apps, ads, non-library ids and items that already have one are left alone`() {
        val web = MediaItem(mediaType = "web_app_instance", mediaUrl = "https://x/v1/web-app-instance-offline/wa-1", id = "wa-1")
        val ad = MediaItem(mediaType = "ad_slot", mediaUrl = "", id = lib)
        val text = MediaItem(mediaType = "text", mediaUrl = "", id = "1")
        val named = MediaItem(mediaType = "image/png", mediaUrl = "https://x/b.png", id = lib, item_id = "other")
        InteractivityCampaignMapper.nameLibraryItems(listOf(zone(web, ad, text, named)))
        assertNull(web.item_id)
        assertNull(ad.item_id)
        assertNull(text.item_id)
        assertEquals("other", named.item_id)
        assertEquals(PopTarget("wa-1", PopTarget.ENTITY_WEB_APP), PopTarget.resolve(web.mediaType, web.mediaUrl, web.item_id, null))
    }
}
