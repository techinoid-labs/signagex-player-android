package com.signagex.ai.domain

import java.io.Serializable


data class PlayerModel(
    val player_code: String,
    val platform: String,
    val paired: Boolean = false,
    val mac_addresses: String,
    val settings: Setting,
    val player_name: String,
    val update_playlist: String


)

data class Setting(
    val volume: Int,
    val reboot: Reboot?,
    val brightness: Brightness?,
    val screen_rotation: String?,
    val mute_audio: Boolean,
    val touch_feedback: Boolean,
    val network_reset: Boolean,
    val keep_screen_powered_on: String?,
    val hide_no_campaign_messages: Boolean

)

data class DefaultSettings(
    val duration: String,
    val transition: String,
    val volume: String,
    val other_media_default_volume: String,
) : Serializable

data class Reboot(
    val day: String?,
    val time: String?
)

data class Brightness(
    val value: Int,
    val mode: String?,
    val timeout: Int?
)
