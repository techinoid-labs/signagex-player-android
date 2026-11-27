package com.signagex.ai.playlist

import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution

/**
 * The coordinate space a campaign's zones are drawn in, which the player scales to the screen
 * (or to the enclosing zone, for a nested campaign).
 *
 * The backend sends two sizes with every campaign:
 * - `canvas`: the layout's real canvas, the space its zones are stored in. A portrait 1080
 *   layout is 1080x1920.
 * - `resolution`: the older value. For preset layouts it is always the landscape preset
 *   (1920x1080), whatever the orientation.
 *
 * The player used to scale from `resolution` only. A portrait layout then had its 1080x1920
 * zones mapped onto 1920x1080: the zones sat squeezed to one side and their lower half ran off
 * the bottom of the screen, and a rotation did not help. Nested campaigns had a different
 * problem: they had no size at all, so the player used the furthest zone edge, which shifts and
 * stretches any layout whose zones do not reach the canvas edges.
 *
 * Order of preference:
 * 1. `canvas`, when every zone fits inside it (it is what the CMS preview uses).
 * 2. The [fallback] (the campaign's `resolution`), when every zone fits inside it. This covers
 *    payloads without a canvas and any old layout whose zones were saved in another space.
 * 3. Otherwise the first usable size grown to the furthest zone edge, so nothing is cut off.
 *    With no usable size at all, the furthest zone edge (what nested campaigns always used).
 */
object ZoneCanvas {

    /** Editors round zone edges; a zone this far past the canvas edge still counts as inside. */
    private const val EDGE_TOLERANCE_RATIO = 0.01f
    private const val EDGE_TOLERANCE_PX = 2

    fun resolve(canvas: Resolution?, fallback: Resolution?, zones: List<CampaignZone>): Resolution {
        val right = zones.maxOfOrNull { it.x + it.width } ?: 0
        val bottom = zones.maxOfOrNull { it.y + it.height } ?: 0

        val usableCanvas = canvas?.takeIf { it.isUsable() }
        val usableFallback = fallback?.takeIf { it.isUsable() }

        if (usableCanvas != null && fits(usableCanvas, right, bottom)) return usableCanvas
        if (usableFallback != null && fits(usableFallback, right, bottom)) return usableFallback

        val base = usableCanvas ?: usableFallback
        if (base != null) {
            return Resolution(maxOf(base.width, right), maxOf(base.height, bottom))
        }
        return Resolution(right.coerceAtLeast(1), bottom.coerceAtLeast(1))
    }

    private fun Resolution.isUsable(): Boolean = width > 0 && height > 0

    private fun fits(size: Resolution, right: Int, bottom: Int): Boolean =
        right <= size.width + tolerance(size.width) && bottom <= size.height + tolerance(size.height)

    private fun tolerance(edge: Int): Int =
        maxOf(EDGE_TOLERANCE_PX, (edge * EDGE_TOLERANCE_RATIO).toInt())
}
