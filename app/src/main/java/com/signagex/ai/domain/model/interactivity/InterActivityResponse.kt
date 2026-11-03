package com.signagex.ai.domain.model.interactivity

import com.google.gson.annotations.SerializedName
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Restriction
import java.io.Serializable

/**
 * The `create_interactivity` payload, as the CMS actually puts it on the wire.
 *
 * Every field name here is the wire name. The previous revision of this file was written in
 * camelCase against a payload that is snake_case, so Gson matched almost nothing: `touch_region`,
 * `always_play`, `play_on_top`, `resolution_width` and `any_region` all silently stayed at their
 * zero values. `schedule.period` was worse — it was declared `String?` against a JSON object, so
 * Gson threw and the whole interactivity array was lost.
 *
 * Collections are nullable on purpose. Gson allocates Kotlin classes through Unsafe and never runs
 * the constructor, so a declared default is NOT applied when the key is absent — a `List<T> = emptyList()`
 * field comes back as a genuine null through a non-null type. Declaring them nullable and calling
 * `.orEmpty()` at the use site is the only honest way to model that.
 */
data class InteractivityResponse(
    val action: String? = null,
    val data: InteractivityData? = null,
) : Serializable

data class InteractivityData(
    val success: Boolean = false,
    val message: String? = null,
    val interactivity: List<Interactivity>? = null,
) : Serializable

data class Interactivity(
    val id: String = "",
    @SerializedName("player_id") val playerId: String? = null,
    val name: String? = null,

    /** Whether [control] should be consulted for touch input at all. */
    @SerializedName("touch_region") val touchRegion: Boolean = false,
    val control: List<ControlRegion>? = null,

    val schedule: InteractivitySchedule? = null,
    @SerializedName("key_press") val keyPress: List<String>? = null,

    val pause: Boolean = false,
    val propagate: Boolean = false,
    @SerializedName("play_on_top") val playOnTop: Boolean = false,

    /** Resolution the CMS authored [control] and the trigger zones against. */
    @SerializedName("resolution_width") val resolutionWidth: Int = 0,
    @SerializedName("resolution_height") val resolutionHeight: Int = 0,

    val triggers: List<Trigger>? = null,

    /**
     * Gating conditions. Unlike a campaign's flat `restrictions`, these nest and carry an
     * explicit AND/OR operator per group — see [com.signagex.ai.data.interactivity.InteractivityStore].
     */
    @SerializedName("restriction_groups") val restrictionGroups: List<RestrictionGroup>? = null,

    /** Activation sources. Each is mutually independent; an item may carry more than one. */
    @SerializedName("on_demand") val onDemand: Boolean = false,
    @SerializedName("local_api") val localApi: List<String>? = null,
    @SerializedName("specific_time") val specificTime: List<String>? = null,

    /** Seconds of inactivity after which this item's trigger fires. Absent on most items. */
    @SerializedName("interactivity_timeout") val interactivityTimeout: Int? = null,

    @SerializedName("player_group_id") val playerGroupId: String? = null,
    @SerializedName("player_group_name") val playerGroupName: String? = null,
) : Serializable

/**
 * A touch-sensitive rectangle. [relative] is authoritative when present — it is resolution
 * independent, where [x]/[y]/[width]/[height] are pixels against [Interactivity.resolutionWidth]
 * and [Interactivity.resolutionHeight] and need scaling to the real panel.
 */
data class ControlRegion(
    @SerializedName("any_region") val anyRegion: Boolean = false,
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val relative: RelativeRegion? = null,
) : Serializable

data class RelativeRegion(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val width: Double = 0.0,
    val height: Double = 0.0,
) : Serializable

/**
 * [period] is deliberately untyped. The CMS sends `{"days": {...}, "time": {}, "date": {}}`, and
 * nothing in the player reads it — [RestrictionEngine] evaluates `always_play` plus restrictions
 * only. Binding it to the campaign `Period` would create a class whose non-null `Time.from` holds
 * null, which is a crash waiting for the first caller.
 */
data class InteractivitySchedule(
    @SerializedName("always_play") val alwaysPlay: Boolean = false,
    val period: Map<String, Any>? = null,
) : Serializable

data class Trigger(
    /** `play`, `stop` or `enqueue_and_play`. */
    @SerializedName("trigger_type") val triggerType: String? = null,
    @SerializedName("playing_loop") val playingLoop: Boolean = false,

    /** Region of the campaign on screen to play inside ("Target region"); blank = full screen. */
    @SerializedName("named_region") val namedRegion: String? = null,

    /** Full plays of this action's content before the next action (null = 1). */
    val repeat: Int? = null,

    /** Seconds. Used only as a fallback — see InteractivityCampaignMapper.displayDurationSeconds. */
    val duration: Int = 0,
    val transition: String? = null,
    @SerializedName("aspect_ratio") val aspectRatio: String? = null,

    val volume: Int = 0,
    @SerializedName("other_volume") val otherVolume: Int = 0,

    /** Source identifiers. Informational — [content] already carries the resolved zones. */
    @SerializedName("campaign_id") val campaignId: String? = null,
    @SerializedName("playlist_id") val playlistId: String? = null,
    @SerializedName("web_app_instance_id") val webAppInstanceId: String? = null,
    @SerializedName("composition_id") val compositionId: String? = null,

    val content: List<Content>? = null,
) : Serializable

/**
 * One resolved content source. [mediaType] describes where the content came from (`playlist`,
 * `campaign`, `composition`, `web_app_instance`) and is NOT a renderer hint — the renderable
 * media types live on the media items inside [zones].
 */
data class Content(
    val id: String? = null,
    val name: String? = null,
    val mediaType: String? = null,
    val mediaUrl: String? = null,
    val zones: List<CampaignZone>? = null,
) : Serializable

/**
 * A node in the restriction tree. [restrictions] are combined with [operator], as are nested
 * [groups]; a group with neither is vacuously satisfied.
 */
data class RestrictionGroup(
    val id: String? = null,
    /** `AND` or `OR`. Defaults to AND when absent, matching the CMS editor. */
    val operator: String? = null,
    val order: Int = 0,
    val restrictions: List<Restriction>? = null,
    val groups: List<RestrictionGroup>? = null,
) : Serializable
