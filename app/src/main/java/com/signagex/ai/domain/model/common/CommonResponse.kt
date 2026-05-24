package com.signagex.ai.domain.model.common

import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.domain.model.campaign.CampaignZone
import java.io.Serializable

data class Period(
    val days: Days, val time: Time, val date: Date,
) : Serializable

data class Days(
    val monday: Boolean,
    val tuesday: Boolean,
    val wednesday: Boolean,
    val thursday: Boolean,
    val friday: Boolean,
    val saturday: Boolean,
    val sunday: Boolean,
) : Serializable

data class Time(
    val from: String, val to: String,
) : Serializable

data class Date(
    val start: String, val end: String,
) : Serializable

data class Playback(
    val mode: String, val count: Int, val order: String,
) : Serializable


data class MediaItem(
    val settings: Settings? = null,
    val schedule: Schedule? = null,
    var mediaType: String,
    val mediaUrl: String,
    val zones: List<CampaignZone>? = null,
    val id: String,
    val content_media_type: String? = null,
    val ad_slot: AdSlotPayload? = null,
) : Serializable

data class Settings(
    val duration: Int,
    val transition: String,
    val ratio: String,
    val volume: Int,
    val loop: Boolean = false,
    val other_media_default_volume: Int,
    val is_paused: Boolean,
    // Text-specific fields (optional, only present for text media)
    val text: String? = null,
    val fontSize: Int? = null,
    val fontFamily: String? = null,
    val strokeWidth: Int? = null,
    val fill: String? = null,
    val editing: Boolean? = null,
    val html: String? = null,
    // Sticker-specific fields (optional, only present for sticker media)
    val remoteSrc: String? = null,
    val rotation: Int? = null,
) : Serializable

data class Schedule(
    val always_play: Boolean, val period: Period,
) : Serializable
