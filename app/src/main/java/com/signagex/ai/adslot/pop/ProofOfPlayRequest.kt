package com.signagex.ai.adslot.pop

import com.google.gson.annotations.SerializedName

data class ProofOfPlayRequest(
    @SerializedName("player_code") val player_code: String,
    @SerializedName("ad_campaign_id") val ad_campaign_id: String,
    @SerializedName("campaign_id") val campaign_id: String,
    @SerializedName("ad_campaign_item_id") val ad_campaign_item_id: String,
    @SerializedName("content_id") val content_id: String,
    @SerializedName("slot_timeline_id") val slot_timeline_id: String,
    @SerializedName("ad_zone_id") val ad_zone_id: String,
    @SerializedName("zone_id") val zone_id: Int,
    @SerializedName("zone_name") val zone_name: String,
    @SerializedName("creative_name") val creative_name: String,
    @SerializedName("creative_url") val creative_url: String,
    @SerializedName("media_type") val media_type: String,
    @SerializedName("status") val status: String,
    @SerializedName("duration_seconds") val duration_seconds: Int,
    @SerializedName("completion_percent") val completion_percent: Int,
    @SerializedName("played_at") val played_at: String,
    @SerializedName("error_message") val error_message: String? = null,
    @SerializedName("client_event_id") val client_event_id: String? = null,
)
