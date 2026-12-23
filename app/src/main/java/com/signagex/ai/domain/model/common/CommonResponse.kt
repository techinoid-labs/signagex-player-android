package com.signagex.ai.domain.model.common

import com.signagex.ai.adslot.model.AdSlotPayload
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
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
    // `var` for the same reason as [mediaType]: the parsed graph is normalized in place after
    // Gson hands it over. Rebuilding the item with copy() is not an option — `mediaUrl` is
    // declared non-null but arrives null for media that has no URL (compositions, text), so
    // copy()'s parameter check throws on exactly the items that need normalizing.
    var settings: Settings? = null,
    val schedule: Schedule? = null,
    var mediaType: String,
    // `var`: a web app on a published layout's canvas arrives with no URL here (its URL is in
    // settings.iframeSrc) and is normalized into a web app item. See CampaignCycler.
    var mediaUrl: String,
    val zones: List<CampaignZone>? = null,
    val id: String,
    // `var`: trigger content arrives with the library id only in [id]; the interactivity mapper
    // copies it here so its plays are reported (InteractivityCampaignMapper.nameLibraryItems).
    var item_id: String? = null,
    val content_media_type: String? = null,
    val ad_slot: AdSlotPayload? = null,
    /** For a nested campaign item: the space its [zones] are stored in. See ZoneCanvas. */
    val canvas: Resolution? = null,
    /**
     * The playlist this item came from when a playlist sits in a campaign zone (proof of play
     * contract v3). Sent back with the item's plays; absent from older CMS payloads.
     */
    val source_playlist_id: String? = null,
) : Serializable

data class Settings(
    val duration: Int,
    /**
     * Nullable because the CMS omits them. Gson allocates through Unsafe and never runs the
     * constructor, so an absent key leaves a null sitting inside a non-null String — which reads
     * back fine but blows up the moment anything strict touches it, e.g. `copy()`'s parameter
     * check. Every consumer (applyTransition, scaleTypeFor, applyVideoFit, setMediaRatio) already
     * takes `String?`, so this only makes the declaration match what actually arrives.
     */
    val transition: String? = null,
    val ratio: String? = null,
    /**
     * Null when the CMS set no volume for the item. It used to be a non-null Int, so Gson
     * left it 0 and the video played muted; unset now plays at full volume, as on Linux.
     */
    val volume: Int? = null,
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
    // A screen layout's canvas object keeps its properties here: `kind` ("web-app-iframe" for a
    // web app placed on the canvas) and that web app's player URL in `iframeSrc`.
    val kind: String? = null,
    val iframeSrc: String? = null,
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
    // Numbers are Double: the composition editor saves decimals (a resized
    // text's fontSize is e.g. 39.91275), and Gson refuses a decimal for an Int,
    // which failed the WHOLE content response - one such composition and the
    // screen stopped updating.
    // Image / content
    val download_url: String? = null,
    val kind: String? = null,
    val content_id: String? = null,
    // Web-app iframe
    val iframeSrc: String? = null,
    val shadowBlur: Double? = null,
    // Text
    val text: String? = null,
    val fontSize: Double? = null,
    val fontFamily: String? = null,
    val strokeWidth: Double? = null,
    val fill: String? = null,
    val html: String? = null,
    // Shape
    val stroke: String? = null,
    val sides: Double? = null,
    val cornerRadius: Double? = null,
    val rotation: Double? = null,
    // Sticker
    val remoteSrc: String? = null,
    /** Hidden in the editor: not drawn. */
    val hidden: Boolean? = null,
    /** Bound to a data feed column: the text / image comes from the feed. */
    val dataFeed: CompositionDataFeedBinding? = null,
) : Serializable

/**
 * A composition element's data feed binding, as the composition editor saves
 * it. [rowMode] is "all" (cycle every row), "match" (cycle rows where
 * [matchColumnId] equals [matchValue]) or a row number (always that row).
 */
data class CompositionDataFeedBinding(
    val feedId: String? = null,
    val columnId: String? = null,
    val rowMode: String? = null,
    val matchColumnId: String? = null,
    val matchValue: String? = null,
    val initialRow: Double? = null,
    val step: Double? = null,
    val cycleDuration: Double? = null,
    val enableCycleReset: Boolean? = null,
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
