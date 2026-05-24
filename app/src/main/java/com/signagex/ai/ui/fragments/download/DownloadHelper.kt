package com.signagex.ai.ui.fragments.download

import android.content.Context
import android.util.Log
import com.signagex.ai.FragmentFactory
import com.signagex.ai.FragmentFactory.MEDIA_TYPE_CAMPAIGN
import com.signagex.ai.FragmentFactory.NESTED_CAMPAIGN
import com.signagex.ai.adslot.playback.AdSlotDownloadExtension
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.utils.FileUtils
import com.signagex.ai.utils.FileUtils.hasDownloadable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object DownloadHelper {
    private val downloadableMediaSet = mutableSetOf<String>() // Use a Set to avoid duplicates
    private val downloadWebAppsSet = mutableSetOf<String>() // Use a Set to avoid duplicates

    fun getDownloadableMedia(campaigns: List<Campaign>, context: Context): List<String> {
        downloadableMediaSet.clear()

        campaigns.forEach { filterZones(it.zones, context) }

        Log.d("DownloadHelper", "getDownloadableMedia: ${downloadableMediaSet.size}")

        return downloadableMediaSet.toList()
    }

    fun getWebApps(campaigns: List<Campaign>, context: Context): List<String> {
        downloadWebAppsSet.clear()

        campaigns.forEach { filterWebApps(it.zones, context) }

        Log.d("DownloadHelper", "getDownloadableMedia: ${downloadWebAppsSet.size}")

        return downloadWebAppsSet.toList()
    }


    private fun filterZones(campaignZone: List<CampaignZone>, context: Context) {
        try {
            AdSlotDownloadExtension.collectDownloadUrls(campaignZone).forEach { url ->
                if (hasDownloadable(context, url)) downloadableMediaSet.add(url)
            }
            for (zone in campaignZone) {
                Log.d("DownloadHelper", "filterZones: $zone")
                for (media in zone.mediaItems) {
                    if (media.mediaType == NESTED_CAMPAIGN || media.mediaType == MEDIA_TYPE_CAMPAIGN) {
                        if (media.zones != null && media.zones.isNotEmpty())
                            filterZones(media.zones, context)
                        continue
                    }
                    if (media.mediaType == FragmentFactory.IMAGE_SVG) continue
                    if (media.mediaType == FragmentFactory.TEXT) continue

                    // For stickers, use remoteSrc if available, otherwise use mediaUrl
                    // For web_app_instance, add /download to the URL for downloading
                    val urlToDownload = when {
                        media.mediaType == FragmentFactory.STICKER -> {
                            media.settings?.remoteSrc ?: media.mediaUrl
                        }
                        media.mediaType == FragmentFactory.WEB_APP_INSTANCE -> {
                            media.mediaUrl?.let { "$it/download" }
                        }
                        else -> {
                            media.mediaUrl
                        }
                    }

                    if (urlToDownload == null) {
                        Log.w("DownloadHelper", "media url null found $media")
                        continue
                    }

                    if (hasDownloadable(context, urlToDownload))
                        downloadableMediaSet.add(urlToDownload)
                }
            }

        } catch (e: Exception) {
            Log.e("DownloadHelper", "filterZones: ", e)
        }
    }
    private fun filterWebApps(campaignZone: List<CampaignZone>, context: Context) {
        try {
            for (zone in campaignZone) {
                Log.d("DownloadHelper", "filterZones: $zone")
                for (media in zone.mediaItems) {
                    if (media.mediaType == NESTED_CAMPAIGN || media.mediaType == MEDIA_TYPE_CAMPAIGN) {
                        if (media.zones != null && media.zones.isNotEmpty())
                            filterWebApps(media.zones, context)
                        continue
                    }

                    if (media.mediaType == FragmentFactory.WEB_APP_INSTANCE){
                        downloadWebAppsSet.add(media.mediaUrl)
                    }
                }
            }

        } catch (e: Exception) {
            Log.e("DownloadHelper", "filterZones: ", e)
        }
    }

    fun downloadMedia(mediaList: List<String>, onComplete: (Boolean) -> Unit) {
        if (mediaList.isEmpty()) {
            Log.d("DownloadHelper", "No media to download.")
            onComplete(true)
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                for (mediaUrl in mediaList) {
                    Log.d("DownloadHelper", "Downloading media: $mediaUrl")
                    delay(2000) // Simulating download delay (Replace with actual download logic)
                }
                withContext(Dispatchers.Main) {
                    Log.d("DownloadHelper", "All media downloaded successfully!")
                    onComplete(true)
                }
            } catch (e: Exception) {
                Log.e("DownloadHelper", "Download failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    onComplete(false)
                }
            }
        }
    }
}