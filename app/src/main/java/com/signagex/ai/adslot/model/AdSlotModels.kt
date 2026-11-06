package com.signagex.ai.adslot.model

import java.io.Serializable

const val MEDIA_TYPE_AD_SLOT = "ad_slot"

data class AdSlotPayload(
    val slot_timeline_id: String,
    val ad_zone_id: String,
    val ad_campaign_id: String,
    val ad_campaign_item_id: String? = null,
    val status: String? = null,
    val flight_status: String? = null,
    val start_date: String? = null,
    val end_date: String? = null,
    val start_time: String? = null,
    val end_time: String? = null,
    val skip_playback: Boolean = false,
    val schedule: AdSlotSchedule? = null,
    val frequency_cap: FrequencyCap? = null,
    val items: List<AdSlotItem>? = null,
) : Serializable

data class AdSlotSchedule(
    val enabled: Boolean = false,
    val dayparts: List<String>? = null,
    val allocation: AdSlotAllocation? = null,
    val time_frames: List<String>? = null,
    val ad_duration_seconds: Int? = null,
    /** Weekly rules (CMS ad campaigns); see AdFrequencyPolicy. Absent on older ads. */
    val rules: List<AdScheduleRule>? = null,
) : Serializable

data class AdScheduleRule(
    /** ISO weekdays, 1 = Monday … 7 = Sunday. */
    val days: List<Int>? = null,
    /** Local "HH:mm"; "24:00" is the end of the day. */
    val from: String? = null,
    val to: String? = null,
    /** Cap per clock hour; null = every loop. */
    val plays_per_hour: Int? = null,
) : Serializable

data class AdSlotAllocation(
    val per_time_frame: List<PerTimeFrameAllocation>? = null,
    val overall_used_seconds: Int? = null,
    val overall_total_seconds: Int? = null,
    val overall_remaining_seconds: Int? = null,
) : Serializable

data class PerTimeFrameAllocation(
    val time_frame: String,
    val used_seconds: Int? = null,
    val total_seconds: Int? = null,
    val remaining_seconds: Int? = null,
    val requested_seconds: Int? = null,
) : Serializable

data class FrequencyCap(
    val per_time_frame: Map<String, Int>? = null,
) : Serializable

data class AdSlotItem(
    val ad_campaign_item_id: String? = null,
    val sort_order: Int = 0,
    val duration_seconds: Int? = null,
    val item_kind: String? = null,
    val content_id: String? = null,
    val mediaType: String? = null,
    val mediaUrl: String? = null,
) : Serializable
