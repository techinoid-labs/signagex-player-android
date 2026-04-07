package com.signagex.ai.data.model

import android.content.Context
import com.signagex.ai.domain.DefaultSettings
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.Schedule
import com.signagex.ai.domain.model.common.Settings
import java.io.Serializable


data class Zone(
    var whichPlaylist: Int,
    var position: Position,
    val mediaList: List<Media>,
    var zoneId: Int = -1,
    var campaignResolution: Resolution,
    var isNestedZone: Boolean = false,
    var parentPosition: Position? = null,
) : Serializable


data class Media(
    var type: String,
    var path: String,
    var id: String,
    var zoneId: Int,
    var whichPlaylist: Int,
    var schedule: Schedule? = null,
    var settings: Settings? = null,
    var defaultSettings: DefaultSettings? = null,
    var playbackName: String = "",
) : Serializable


data class Position(
    var x: Int, var y: Int, var width: Int, var height: Int,
) : Serializable


data class DateRange(
    val start: String, val end: String,
) : Serializable

data class LayoutDetails(
    val position: Position, // zone position details
    val zoneRes: Resolution, // campaign resolution
    val context: Context,
    val screenDimen: Resolution, // screen dimens
)
