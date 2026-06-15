package com.signagex.ai.playlist

import android.content.Context
import android.util.Log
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

    /**
     * Creates a FrameLayout for a nested campaign zone, correctly scaled so that the full
     * nested campaign canvas fits inside the parent zone's pixel area.
     *
     * @param pZone                  The parent zone (in the main campaign's coordinate space)
     * @param nZone                  The nested zone to position (in the nested campaign's coordinate space)
     * @param context                Android context
     * @param parentCampaignRes      Resolution of the main/parent campaign (e.g. 1280×720)
     * @param nestedCampaignWidth    Total canvas width of the nested campaign (derived from nested zones)
     * @param nestedCampaignHeight   Total canvas height of the nested campaign (derived from nested zones)
     */
    fun nestedFrameLayout(
        pZone: CampaignZone,
        nZone: CampaignZone,
        context: Context,
        parentCampaignRes: Resolution = Resolution(1280, 720),
        nestedCampaignWidth: Int = 1280,
        nestedCampaignHeight: Int = 720,
    ): FrameLayout {
        val screenDimens = ScreenUtils.getDeviceResolution(context)

        // Pixel dimensions of the parent zone on screen
        val pZonePixelWidth = pZone.width.toFloat() * screenDimens.first / parentCampaignRes.width
        val pZonePixelHeight = pZone.height.toFloat() * screenDimens.second / parentCampaignRes.height

        // Scale nested zones from their own coordinate space to the parent zone's pixel space
        val widthScale = pZonePixelWidth / nestedCampaignWidth
        val heightScale = pZonePixelHeight / nestedCampaignHeight

        Log.d(TAG, "nestedFrameLayout: pZone=${pZone.width}x${pZone.height}, " +
                "pZonePixels=${pZonePixelWidth.toInt()}x${pZonePixelHeight.toInt()}, " +
                "nestedCanvas=${nestedCampaignWidth}x${nestedCampaignHeight}, " +
                "scale=${widthScale}x${heightScale}")

        val scaledX = (nZone.x * widthScale).roundToInt()
        val scaledY = (nZone.y * heightScale).roundToInt()
        val scaledWidth = (nZone.width * widthScale).roundToInt()
        val scaledHeight = (nZone.height * heightScale).roundToInt()

        val frameLayout = FrameLayout(context)
        val layoutParams = ViewGroup.LayoutParams(scaledWidth, scaledHeight)
        frameLayout.layoutParams = layoutParams
        frameLayout.id = View.generateViewId()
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
