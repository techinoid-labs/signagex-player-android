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
import androidx.core.view.doOnLayout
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
     * Creates a FrameLayout for one zone of a nested campaign, scaled so that the whole nested
     * campaign canvas maps onto [containerWidthPx] x [containerHeightPx] — the pixel size of the
     * container this nested campaign is being rendered into.
     *
     * SGX-055: the container size is passed in, it is NOT derived from the screen resolution any
     * more. The old version computed the parent zone's pixel size as
     * `pZone.width / parentCampaignRes.width * screenWidth`, which is only true at the FIRST
     * level of nesting. A campaign nested inside a campaign nested inside a campaign has zone
     * coordinates expressed in ITS OWN parent's canvas, not in the root campaign's 1280x720, so
     * from depth 2 downwards every zone came out roughly 2x too large and was clipped by its
     * container: on the 3-level test campaign only "A", "C" and "E" were visible — "B" and "D"
     * were pushed off the right edge of their zone. Measuring the container instead makes the
     * maths identical at every depth.
     *
     * @param nZone                  The nested zone to position (in the nested campaign's coordinate space)
     * @param context                Android context
     * @param containerWidthPx       Measured width of the view this nested campaign renders into
     * @param containerHeightPx      Measured height of the view this nested campaign renders into
     * @param nestedCampaignWidth    Total canvas width of the nested campaign (derived from nested zones)
     * @param nestedCampaignHeight   Total canvas height of the nested campaign (derived from nested zones)
     */
    fun nestedFrameLayout(
        nZone: CampaignZone,
        context: Context,
        containerWidthPx: Int,
        containerHeightPx: Int,
        nestedCampaignWidth: Int,
        nestedCampaignHeight: Int,
    ): FrameLayout {
        // SGX-053: the nested canvas is mapped onto the container's SHAPE, so the zone is
        // always filled edge to edge — the same thing the CMS preview does.
        //
        // The two scales are independent on purpose. A nested campaign is authored on its own
        // canvas (typically 1280x720, 16:9) and then dropped into a zone of a completely
        // different shape — zone 2 of the test campaign is 647x720, i.e. 0.9:1 portrait, which
        // lands as 970x1080 on a 1080p screen. A 16:9 layout cannot fill a 0.9:1 box while
        // keeping its aspect: a uniform fit leaves ~50% of the zone as black bars (measured:
        // 267px top and bottom), and a uniform cover pushes half the nested layout off screen.
        // Treating the nested zone coordinates as proportions of the container is the only
        // option that fills the zone AND keeps every nested zone on screen.
        //
        // The distortion this introduces is absorbed by the media, not the layout: images and
        // video crop to fill their zone (ImageFragment / ExoPlayerFragment), so nothing shows
        // a letterbox. That is what makes the player match the CMS preview.
        val widthScale = containerWidthPx.toFloat() / nestedCampaignWidth.coerceAtLeast(1)
        val heightScale = containerHeightPx.toFloat() / nestedCampaignHeight.coerceAtLeast(1)

        val scaledX = (nZone.x * widthScale).roundToInt()
        val scaledY = (nZone.y * heightScale).roundToInt()
        val scaledWidth = (nZone.width * widthScale).roundToInt()
        val scaledHeight = (nZone.height * heightScale).roundToInt()

        Log.d(
            TAG,
            "nestedFrameLayout: zone=${nZone.id} src=${nZone.x},${nZone.y} ${nZone.width}x${nZone.height} " +
                "canvas=${nestedCampaignWidth}x${nestedCampaignHeight} " +
                "container=${containerWidthPx}x${containerHeightPx} " +
                "scale=${widthScale}x${heightScale} -> ${scaledX},${scaledY} ${scaledWidth}x${scaledHeight}",
        )

        val frameLayout = FrameLayout(context)
        val layoutParams = ViewGroup.LayoutParams(scaledWidth, scaledHeight)
        frameLayout.layoutParams = layoutParams
        frameLayout.id = View.generateViewId()
        frameLayout.x = scaledX.toFloat()
        frameLayout.y = scaledY.toFloat()

        return frameLayout
    }

    fun createLayout(zone: CampaignZone, campaignRes: Resolution, container: FrameLayout): FrameLayout {
        val position = Position(zone.x, zone.y, zone.width, zone.height)
        val layout = createFrameLayout(
            LayoutDetails(position, campaignRes, container.context, Resolution(container.width, container.height))
        )
        // Display.getMetrics excludes system bars even when the player is immersive.
        // Scale against the measured playback container, including on the first layout.
        val place: (Int, Int) -> Unit = { width, height ->
            val widthScale = width.toFloat() / campaignRes.width
            val heightScale = height.toFloat() / campaignRes.height
            layout.layoutParams = FrameLayout.LayoutParams(
                (zone.width * widthScale).roundToInt(),
                (zone.height * heightScale).roundToInt()
            )
            layout.x = (zone.x * widthScale).roundToInt().toFloat()
            layout.y = (zone.y * heightScale).roundToInt().toFloat()
            Log.d(TAG, "Playback container=${width}x${height}, zone=${layout.layoutParams.width}x${layout.layoutParams.height}")
        }
        container.doOnLayout { place(container.width, container.height) }
        followContainerSize(layout, container, place)
        return layout
    }

    /**
     * Places [nZone] inside a container of [containerWidthPx] x [containerHeightPx], with the
     * same proportional maths as [nestedFrameLayout]. Used again whenever the container changes
     * size (see [followContainerSize]).
     */
    fun placeNestedZone(
        view: View,
        nZone: CampaignZone,
        containerWidthPx: Int,
        containerHeightPx: Int,
        nestedCampaignWidth: Int,
        nestedCampaignHeight: Int,
    ) {
        val widthScale = containerWidthPx.toFloat() / nestedCampaignWidth.coerceAtLeast(1)
        val heightScale = containerHeightPx.toFloat() / nestedCampaignHeight.coerceAtLeast(1)
        view.layoutParams = FrameLayout.LayoutParams(
            (nZone.width * widthScale).roundToInt(),
            (nZone.height * heightScale).roundToInt(),
        )
        view.x = (nZone.x * widthScale).roundToInt().toFloat()
        view.y = (nZone.y * heightScale).roundToInt().toFloat()
    }

    /**
     * Calls [place] with the container's new size whenever [container] is laid out at a
     * different size while [layout] is on screen.
     *
     * Zones used to be sized once, on the first layout. A screen rotation from the CMS swaps the
     * playback area's width and height while content keeps playing, so every zone kept its old
     * landscape pixel size inside the now-portrait area until the next publish rebuilt it. The
     * media inside a zone (image, video, web page) already follows the zone's size, so resizing
     * the zone is enough; playback is not restarted.
     *
     * The listener is removed when [layout] leaves the window, so campaigns replaced on the same
     * container do not leave listeners behind.
     */
    fun followContainerSize(layout: View, container: View, place: (width: Int, height: Int) -> Unit) {
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0) return@OnLayoutChangeListener
            if (width == oldRight - oldLeft && height == oldBottom - oldTop) return@OnLayoutChangeListener
            // Posted: changing layout params inside a layout pass is ignored until the next one.
            layout.post { if (layout.isAttachedToWindow) place(width, height) }
        }
        container.addOnLayoutChangeListener(listener)
        layout.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                container.removeOnLayoutChangeListener(listener)
                v.removeOnAttachStateChangeListener(this)
            }
        })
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
