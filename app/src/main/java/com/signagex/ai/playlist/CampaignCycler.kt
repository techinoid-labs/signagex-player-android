package com.signagex.ai.playlist

import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.FragmentFactory
import com.signagex.ai.FragmentFactory.getMediaTypeFromUrl
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignResponse
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.playlist.CampaignCycler.EPlaylist.playback_type
import com.signagex.ai.playlist.CampaignCycler.EPlaylist.publish_campaign
import org.json.JSONObject

class CampaignCycler {
    enum class EPlaylist {
        publish_playlist, publish_campaign, playback_type
    }

    // SGX-014: CopyOnWriteArrayList provides thread-safe reads without explicit synchronization.
    // mCampaigns is accessed from MQTT, main, and IO threads concurrently.
    private var mCampaigns = java.util.concurrent.CopyOnWriteArrayList<Campaign>()
    @Volatile private var campaignPtr = -1

    private val TAG = "CampaignCycler"

    private var playbackType = EPlaylist.publish_playlist.name

    /**
     * SGX-052: returns whether [rawJson] was actually consumed as a campaign playlist.
     * A `false` here means [mCampaigns] is untouched — the caller must not read the result
     * as "the CMS sent an empty playlist", and should discard the blob it passed in.
     */
    fun parse(rawJson: String): Boolean {
        // No saved playlist is normal before the first campaign is assigned.
        // Leave any active in-memory campaigns untouched, as with other unconsumed input.
        if (rawJson.isBlank()) return false
        try {
            val jsonObject = JSONObject(rawJson)
            Log.d(TAG, "Raw JSON: $rawJson")

            playbackType = try {
                jsonObject.getString("action")
            } catch (e: Exception) {
                jsonObject.getJSONObject("data").getString(playback_type.name)
            }

            when (playbackType) {
                publish_campaign.name -> {
                    parseCampaign(jsonObject)
                    return true
                }
                else -> Log.e(TAG, "Unknown playback type: $playbackType")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing playlist response: ${e.message}")
            e.printStackTrace()
        }
        return false
    }

    private val MEDIA_TYPE_CONTENT = "content"
    private val WEB_APP_IFRAME = "web-app-iframe"

    private fun parseCampaign(campaignJson: JSONObject) {
        mCampaigns.clear()

        val campaignResponse = Gson().fromJson(
            campaignJson.toString(),
            CampaignResponse::class.java
        )

        val activeCampaigns = campaignResponse.data.playerCampaigns
            .filter { !it.is_paused }

        activeCampaigns.forEach { campaign -> normalizeMediaTypes(campaign.zones) }

        mCampaigns.addAll(activeCampaigns)

    }

    /**
     * SGX-051: Rewrites the generic `"content"` media type into a concrete one the renderer
     * understands, for EVERY zone — nested campaigns included.
     *
     * This used to iterate only `campaign.zones[].mediaItems`, one level deep. A zone holding
     * a nested campaign (the CMS lets you drop a Campaign straight into a zone) therefore kept
     * `mediaType = "content"` on all of its sub-zone media. FragmentFactory.create() has no
     * branch for `"content"`, so it returned null, ZoneFragment.loadFragment() dropped that
     * null silently, and the zone rendered nothing — a black rectangle where the CMS preview
     * showed content. The media files themselves were on disk the whole time:
     * DownloadHelper.filterZones() already recursed into nested zones, so only this side of
     * the pipeline was one level short.
     */
    private fun normalizeMediaTypes(zones: List<CampaignZone>) {
        for (zone in zones) {
            for (mediaItem in zone.mediaItems) {
                if (mediaItem.mediaType == MEDIA_TYPE_CONTENT) {
                    val frame = mediaItem.settings?.iframeSrc
                    if (mediaItem.settings?.kind == WEB_APP_IFRAME && !frame.isNullOrBlank()) {
                        // A web app placed on a published screen layout's canvas. Its URL is in
                        // settings.iframeSrc; mediaUrl is empty or a placeholder picture. As a
                        // "text/html" page it showed blank (or the placeholder), and the empty
                        // URL held the download screen for the whole screen. Play it like a
                        // published web app: same URL form, offline copy, proof of play.
                        mediaItem.mediaUrl = frame
                        mediaItem.mediaType = FragmentFactory.WEB_APP_INSTANCE
                    } else {
                        mediaItem.mediaType = getMediaTypeFromUrl(mediaItem.mediaUrl)
                    }
                }
                // Recurse regardless of this item's own type: a nested campaign is not
                // required to be tagged NESTED_CAMPAIGN to carry zones.
                mediaItem.zones?.takeIf { it.isNotEmpty() }?.let { normalizeMediaTypes(it) }
            }
        }
    }

    fun getCampaignList(): List<Campaign> = mCampaigns
    fun clearCampaignList() = mCampaigns.clear()

    fun getCurrentCampaign(): Campaign? {
        return if (mCampaigns.isNotEmpty() && campaignPtr in mCampaigns.indices) {
            mCampaigns[campaignPtr]
        } else {
            null
        }
    }

    /**
     * Gets the current campaign index.
     */
    fun getCurrentCampaignIndex(): Int {
        return campaignPtr
    }

    /**
     * Sets the campaign index to a specific value.
     * 
     * @param index The index to set (will be clamped to valid range)
     */
    fun setCampaignIndex(index: Int) {
        if (mCampaigns.isNotEmpty()) {
            campaignPtr = index.coerceIn(0, mCampaigns.size - 1)
            Log.d(TAG, "setCampaignIndex: $campaignPtr")
        } else {
            campaignPtr = -1
        }
    }

    fun getNextCampaign(): Campaign? {
        if (mCampaigns.isEmpty()) {
            Log.w(TAG, "getNextCampaign: No campaigns available")
            return null
        }

        campaignPtr = (campaignPtr + 1) % mCampaigns.size
        Log.d(TAG, "getNextCampaign: $campaignPtr")
        return mCampaigns[campaignPtr]
    }

}


