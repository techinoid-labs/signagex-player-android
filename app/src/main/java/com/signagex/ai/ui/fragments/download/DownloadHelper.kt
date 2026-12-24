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

object DownloadHelper {
    // Accumulators for the zone walk below. They are object state that each entry point clears
    // and refills, so the walk is not re-entrant — hence @Synchronized on both entry points.
    // Interactivity prefetch runs the same walk from an IO coroutine while normal playback can be
    // running it on the main thread, and two interleaved walks would hand each other's URLs back.
    private val downloadableMediaSet = mutableSetOf<String>() // Use a Set to avoid duplicates
    private val downloadWebAppsSet = mutableSetOf<String>() // Use a Set to avoid duplicates

    @Synchronized
    fun getDownloadableMedia(campaigns: List<Campaign>, context: Context): List<String> {
        downloadableMediaSet.clear()

        campaigns.forEach { filterZones(it.zones, context) }

        Log.d("DownloadHelper", "getDownloadableMedia: ${downloadableMediaSet.size}")

        return downloadableMediaSet.toList()
    }

    @Synchronized
    fun getWebApps(campaigns: List<Campaign>, context: Context): List<String> {
        downloadWebAppsSet.clear()

        campaigns.forEach { filterWebApps(it.zones, context) }

        Log.d("DownloadHelper", "getDownloadableMedia: ${downloadWebAppsSet.size}")

        return downloadWebAppsSet.toList()
    }


    /** Only http(s) URLs can be handed to the download manager. */
    fun isDownloadableUrl(url: String?): Boolean {
        val u = url ?: return false // the download manager compares the scheme case-sensitively
        return u.startsWith("http://") || u.startsWith("https://")
    }

    private fun filterZones(campaignZone: List<CampaignZone>, context: Context) {
        try {
            AdSlotDownloadExtension.collectDownloadUrls(campaignZone).forEach { url ->
                if (isDownloadableUrl(url) && hasDownloadable(context, url)) downloadableMediaSet.add(url)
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
                            // Before the query string: the URL carries `?v=<version>`, and
                            // appending after it put "/download" inside the version value.
                            media.mediaUrl?.let { android.net.Uri.parse(it).buildUpon().appendPath("download").build().toString() }
                        }
                        else -> {
                            media.mediaUrl
                        }
                    }

                    if (urlToDownload == null) {
                        Log.w("DownloadHelper", "media url null found $media")
                        continue
                    }
                    // The download manager takes only http(s). An empty or other URL threw
                    // there, and that one item held the download screen (0 of 1) for the
                    // whole screen: nothing else played. Skip it; its zone shows the item
                    // as it can (or reports it failed).
                    if (!isDownloadableUrl(urlToDownload)) {
                        Log.w("DownloadHelper", "not a downloadable URL, skipped: '$urlToDownload' (${media.mediaType}, ${media.id})")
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

    /**
     * SGX-037: Delegate to DownloadManagerHelper for real downloads.
     * Previously used delay(2000) as a fake placeholder that never actually downloaded.
     */
    fun downloadMedia(mediaList: List<String>, onComplete: (Boolean) -> Unit) {
        if (mediaList.isEmpty()) {
            Log.d("DownloadHelper", "No media to download.")
            onComplete(true)
            return
        }

        // Note: This is only called from interactivity playback flow (playInteractivity).
        // The main download flow goes through DownloadFragment directly.
        // We just signal completion — the actual download will happen via DownloadFragment.
        Log.d("DownloadHelper", "downloadMedia called for ${mediaList.size} items — signaling for download screen")
        onComplete(false)  // Signal that downloads are needed (caller will show DownloadFragment)
    }
}
