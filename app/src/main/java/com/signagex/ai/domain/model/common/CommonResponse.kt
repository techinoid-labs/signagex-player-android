package com.signagex.ai.domain.model.common

import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Restriction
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
    val item_id: String? = null,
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
    // Composition data (only present for composition media type)
    val composition: CompositionData? = null,
) : Serializable

data class CompositionData(
    val id: String,
    val name: String,
    val width: String,
    val height: String,
    val org_id: String? = null,
    val objects: List<CompositionObject> = emptyList(),
) : Serializable

data class CompositionObject(
    val id: String,
    val type: String,
    val name: String? = null,
    val x: String,
    val y: String,
    val width: String,
    val height: String,
    val properties: CompositionObjectProperties? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
) : Serializable

data class CompositionObjectProperties(
    // Image / content
    val download_url: String? = null,
    val kind: String? = null,
    val content_id: String? = null,
    // Web-app iframe
    val iframeSrc: String? = null,
    val shadowBlur: Int? = null,
    // Text
    val text: String? = null,
    val fontSize: Int? = null,
    val fontFamily: String? = null,
    val strokeWidth: Int? = null,
    val fill: String? = null,
    val html: String? = null,
    // Shape
    val stroke: String? = null,
    val sides: Int? = null,
    val cornerRadius: Int? = null,
    val rotation: Int? = null,
    // Sticker
    val remoteSrc: String? = null,
) : Serializable

/**
 * A media item's own schedule.
 *
 * SGX-056: [restrictions] used to be missing entirely, so the `restrictions` array the CMS
 * sends on every media item was dropped at parse time and per-item scheduling did nothing.
 * [period] is the legacy shape and is genuinely absent from current payloads — it was
 * declared non-null, which let Gson write a null into a non-null Kotlin field.
 */
data class Schedule(
    val always_play: Boolean = false,
    val period: Period? = null,
    val restrictions: List<Restriction>? = null,
) : Serializable
