package com.signagex.ai.playlist

import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.FragmentFactory.getMediaTypeFromUrl
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignResponse
import com.signagex.ai.domain.model.campaign.CampaignSchedule
import com.signagex.ai.domain.model.campaign.CampaignSettings
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.Date
import com.signagex.ai.domain.model.common.Days
import com.signagex.ai.domain.model.common.Period
import com.signagex.ai.domain.model.common.Time
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.InteractivityData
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

    fun parse(rawJson: String) {
        try {
            val jsonObject = JSONObject(rawJson)
            Log.d(TAG, "Raw JSON: $rawJson")

            playbackType = try {
                jsonObject.getString("action")
            } catch (e: Exception) {
                jsonObject.getJSONObject("data").getString(playback_type.name)
            }

            when (playbackType) {
                publish_campaign.name -> parseCampaign(jsonObject)
                else -> Log.e(TAG, "Unknown playback type: $playbackType")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing playlist response: ${e.message}")
            e.printStackTrace()
        }
    }

    private val MEDIA_TYPE_CONTENT = "content"

    private fun parseCampaign(campaignJson: JSONObject) {
        mCampaigns.clear()

        val campaignResponse = Gson().fromJson(
            campaignJson.toString(),
            CampaignResponse::class.java
        )

        val activeCampaigns = campaignResponse.data.playerCampaigns
            .filter { !it.is_paused }

        activeCampaigns.forEach { campaign ->
            campaign.zones.forEach { zone ->
                zone.mediaItems.forEach { mediaItem ->
                    if (mediaItem.mediaType == MEDIA_TYPE_CONTENT) {
                        mediaItem.mediaType = getMediaTypeFromUrl(mediaItem.mediaUrl)
                    }
                }
            }
        }

        mCampaigns.addAll(activeCampaigns)

    }

    fun handleInteractivity(rawJson: String, interactivityId: String) {
        try {
            parseInteractivity(JSONObject(rawJson), interactivityId)
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing playlist response: ${e.message}")
            e.printStackTrace()
        }
    }


    private fun parseInteractivity(interactivityJson: JSONObject, interactivityID: String) {
        Log.d(TAG, "parseInteractivity: ")
        mCampaigns.clear()
        try {
            val jsonString = interactivityJson.toString()
            Log.d(TAG, "Parsing interactivity JSON: $jsonString")

            val interactivityResponse =
                Gson().fromJson(jsonString, InteractivityData::class.java)

            if (interactivityResponse.success) {
                interactivityResponse.interactivity.forEach { interactivity ->
                    if (interactivity.id == interactivityID) {
                        val campaign = convertInteractivityToCampaign(interactivity)
                        mCampaigns.add(campaign)
                    }
                }
                Log.d(TAG, "Added interactivity as campaigns: ${mCampaigns.size} items")
            } else {
                Log.e(TAG, "Interactivity data unsuccessful: ${interactivityResponse.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing interactivity JSON", e)
        }
    }

    private fun convertInteractivityToCampaign(interactivity: Interactivity): Campaign {
        return Campaign(
            playback_type = "create_interactivity",
            campaign_id = interactivity.id,
            campaign_name = interactivity.name,
            is_paused = false,
            resolution = Resolution(
                width = interactivity.resolutionWidth?.toIntOrNull() ?: 1920,
                height = interactivity.resolutionHeight?.toIntOrNull() ?: 1080

            ),
            campaign_schedule = CampaignSchedule(
                always_play = interactivity.schedule.alwaysPlay,
                period = interactivity.schedule.period?.let { parsePeriod(it) } // Handle null safely
            ),
            campaign_settings = interactivity.triggers.flatMap { trigger ->
                trigger.content.flatMap { content ->
                    content.zones.flatMap { zone ->
                        zone.mediaItems.map { mediaItem ->
                            CampaignSettings(
                                transition = mediaItem.settings?.transition ?: "",
                                duration = (mediaItem.settings?.duration ?: 0).toString(),
                                loop = mediaItem.settings?.loop ?: false
                            )
                        } ?: emptyList()
                    } ?: emptyList()
                } ?: emptyList()
            }.firstOrNull() ?: CampaignSettings("", "", false), // Ensure a default value

            zones = interactivity.triggers.flatMap { trigger ->
                trigger.content.flatMap { content ->
                    content.zones.map { zone ->
                        CampaignZone(
                            id = zone.id,
                            x = zone.x,
                            y = zone.y,
                            width = zone.width,
                            height = zone.height,
                            mediaItems = zone.mediaItems ?: emptyList() // Handle null mediaItems
                        )
                    } ?: emptyList()
                } ?: emptyList()
            } ?: emptyList() // Handle null triggers gracefully
        )
    }

    private fun parsePeriod(periodString: String?): Period? {
        if (periodString.isNullOrEmpty()) return null

        val parts = periodString.split(" ")
        return if (parts.size == 2) {
            Period(
                date = Date(start = parts[0], end = parts[0]),
                time = Time(from = parts[1], to = parts[1]),
                days = Days(
                    monday = true,
                    tuesday = true,
                    wednesday = true,
                    thursday = true,
                    friday = true,
                    saturday = true,
                    sunday = true
                )
            )
        } else null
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


