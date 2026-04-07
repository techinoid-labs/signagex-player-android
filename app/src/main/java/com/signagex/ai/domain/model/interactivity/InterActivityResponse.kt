package com.signagex.ai.domain.model.interactivity

import com.google.gson.annotations.SerializedName
import com.signagex.ai.domain.model.common.MediaItem


data class InteractivityResponse(
    val action: String,
    val data: InteractivityData
)


data class InteractivityData(
    val success: Boolean,
    val message: String,
    val interactivity: List<Interactivity>
)


data class Interactivity(
    val id: String,
    val playerId: String?,
    val name: String,
    val touchRegion: Boolean,
    val control: List<ControlRegion>,
    val schedule: Schedule,
    @SerializedName("key_press") val keyPress: List<String>?,
    val pause: Boolean,
    val playOnTop: Boolean,
    val resolutionWidth: String,
    val resolutionHeight: String,
    val triggers: List<Trigger>
)


data class ControlRegion(
    val anyRegion: Boolean,
    val x: String,
    val y: String,
    val width: String,
    val height: String
)


data class Schedule(
    val alwaysPlay: Boolean,
    val period: String?
)

data class Trigger(
    @SerializedName("trigger_type") val triggerType: String?,  // Maps "trigger_type" → triggerType
    @SerializedName("playing_loop") val playingLoop: Boolean,
    @SerializedName("campaign_id") val campaignId: String?,
    val duration: String,
    val content: List<Content>
)


data class Content(
    val id: String,
    val name: String,
    val mediaType: String,
    val zones: List<Zone>
)


data class Zone(
    val id: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val mediaItems: List<MediaItem>
)


data class MediaItem(
    val id: String,
    val mediaType: String,
    val mediaUrl: String?,
    val settings: MediaSettings
)


data class MediaSettings(
    val duration: String,
    val transition: String,
    val loop: Boolean
)
