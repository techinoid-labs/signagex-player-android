package com.signagex.ai.playlist

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.signagex.ai.data.model.LayoutDetails
import com.signagex.ai.data.model.Position
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.utils.ScreenUtils
import kotlin.math.roundToInt

object ZoneManager {
    private const val TAG = "ZoneManager"

    fun createFrameLayout(
        layoutDetails: LayoutDetails,
    ): FrameLayout {
        val frameLayout = FrameLayout(layoutDetails.context)

        val widthScale =
            layoutDetails.screenDimen.width.toFloat() / layoutDetails.zoneRes.width.toFloat()

        val heightScale =
            layoutDetails.screenDimen.height.toFloat() / layoutDetails.zoneRes.height.toFloat()

        // Apply scaling to position and size
        val scaledX = (layoutDetails.position.x * widthScale).roundToInt()
        val scaledY = (layoutDetails.position.y * heightScale).roundToInt()

        val scaledWidth = (layoutDetails.position.width * widthScale).roundToInt()
        val scaledHeight = (layoutDetails.position.height * heightScale).roundToInt()

        // Set layout parameters with the scaled dimensions
        val layoutParams = ViewGroup.LayoutParams(scaledWidth, scaledHeight)
        frameLayout.layoutParams = layoutParams
        frameLayout.id = View.generateViewId()
        frameLayout.x = scaledX.toFloat()
        frameLayout.y = scaledY.toFloat()

//        frameLayout.setBackgroundColor(android.graphics.Color.parseColor(getColor()))


        return frameLayout
    }

    fun nestedFrameLayout(
        pZone: CampaignZone,
        nZone: CampaignZone,
        context: Context, // todo send canvas dimens here
    ): FrameLayout {
        val frameLayout = FrameLayout(context)

        val widthScale = pZone.width.toFloat() / 1920
        val heightScale = pZone.height.toFloat() / 1080

        val scaledX = (nZone.x * widthScale).roundToInt()
        val scaledY = (nZone.y * heightScale).roundToInt()

        val scaledWidth = (nZone.width * widthScale).roundToInt()
        val scaledHeight = (nZone.height * heightScale).roundToInt()

        val layoutParams = ViewGroup.LayoutParams(scaledWidth, scaledHeight)
        frameLayout.layoutParams = layoutParams

        frameLayout.id = View.generateViewId()
//        frameLayout.setBackgroundColor(android.graphics.Color.parseColor(getColor()))
        frameLayout.x = scaledX.toFloat()
        frameLayout.y = scaledY.toFloat()

        return frameLayout
    }

    fun createLayout(zone: CampaignZone, campaignRes: Resolution, context: Context): FrameLayout {
        val position = Position(zone.x, zone.y, zone.width, zone.height)

        val screenDimens = ScreenUtils.getDeviceResolution(context)
        val zoneReso = Resolution(campaignRes.width, campaignRes.height)

        val screenResolution = Resolution(screenDimens.first, screenDimens.second)

        val layoutDetails = LayoutDetails(position, zoneReso, context, screenResolution)
        return createFrameLayout(layoutDetails)
    }

    private fun getColor(): String {
        return String.format(
            "#%02X%02X%02X",
            kotlin.random.Random.nextInt(0, 256),
            kotlin.random.Random.nextInt(0, 256),
            kotlin.random.Random.nextInt(0, 256)
        )
    }

}
