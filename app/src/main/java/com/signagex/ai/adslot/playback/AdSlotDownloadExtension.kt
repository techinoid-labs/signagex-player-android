package com.signagex.ai.adslot.playback

import com.signagex.ai.adslot.model.MEDIA_TYPE_AD_SLOT
import com.signagex.ai.domain.model.campaign.CampaignZone

object AdSlotDownloadExtension {

    fun collectDownloadUrls(zones: List<CampaignZone>): List<String> {
        val urls = mutableListOf<String>()
        collectFromZones(zones, urls)
        return urls.distinct()
    }

    private fun collectFromZones(zones: List<CampaignZone>, urls: MutableList<String>) {
        for (zone in zones) {
            for (media in zone.mediaItems) {
                if (media.mediaType == MEDIA_TYPE_AD_SLOT) {
                    media.ad_slot?.items.orEmpty().forEach { item ->
                        item.mediaUrl?.takeIf { it.isNotBlank() }?.let { urls.add(it) }
                    }
                }
            }
        }
    }
}
