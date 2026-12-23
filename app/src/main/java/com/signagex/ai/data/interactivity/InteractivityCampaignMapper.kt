package com.signagex.ai.data.interactivity

import android.util.Log
import com.signagex.ai.FragmentFactory
import com.signagex.ai.FragmentFactory.getMediaTypeFromUrl
import com.signagex.ai.domain.model.campaign.Campaign
import com.signagex.ai.domain.model.campaign.CampaignSchedule
import com.signagex.ai.domain.model.campaign.CampaignSettings
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.interactivity.Interactivity
import com.signagex.ai.domain.model.interactivity.Trigger

/**
 * Turns an interactivity trigger into the [Campaign] the existing renderer already knows how to
 * display, so interactive content goes through exactly the same zone/fragment pipeline as
 * scheduled content instead of growing a parallel one.
 */
object InteractivityCampaignMapper {

    private const val TAG = "InteractivityMapper"
    const val PLAYBACK_TYPE = "create_interactivity"

    /** Used when neither the content nor the trigger states a usable duration. */
    private const val FALLBACK_DURATION_SECONDS = 10
    const val MAX_REPEAT = 100

    fun toCampaign(interactivity: Interactivity, trigger: Trigger): Campaign? {
        val zones = trigger.content.orEmpty().flatMap { it.zones.orEmpty() }

        if (zones.isEmpty()) {
            Log.w(TAG, "'${interactivity.name}' trigger has no renderable zones")
            return null
        }

        normalizeMediaTypes(zones)
        nameLibraryItems(zones)
        applyTriggerAudio(zones, trigger)

        val duration = displayDurationSeconds(zones, trigger)
        Log.i(TAG, "'${interactivity.name}' -> ${zones.size} zone(s), ${duration}s")

        return Campaign(
            playback_type = PLAYBACK_TYPE,
            campaign_id = interactivity.id,
            campaign_name = interactivity.name.orEmpty(),
            is_paused = false,
            resolution = authoringResolution(interactivity, zones),
            // Already gated by InteractivityStore.isAllowedNow(). Re-stating the restrictions here
            // would have them re-evaluated by the campaign scheduler as a flat AND list, which
            // cannot express the OR groups the CMS can author — a gate that passed once would
            // then fail on the second look and the content would never reach the glass.
            campaign_schedule = CampaignSchedule(always_play = true, period = null),
            campaign_settings = CampaignSettings(
                transition = trigger.transition.orEmpty(),
                duration = duration.toString(),
                loop = trigger.playingLoop,
            ),
            zones = zones,
        )
    }

    /**
     * The canvas the zones were laid out against, which the renderer scales to the real panel.
     *
     * `resolution_width`/`resolution_height` describe the interactivity, not the content inside
     * it, and a `content` entry carries no resolution of its own. The "2 Layout Campaign" in the
     * sample payload is a case in point: it declares 1920x1080 while its zones span only
     * 1280x720, so scaling against the declared value renders it into the top-left quadrant with
     * two thirds of the screen black.
     *
     * Falling back to the zones' own bounding box when it is smaller recovers the authoring
     * canvas. For content that genuinely fills the frame — compositions, web apps, playlists, all
     * of which ship a single 0,0,1920,1080 zone — the box equals the declared resolution and this
     * changes nothing.
     *
     * This is a workaround. The real fix is a `resolution` on each `content` entry.
     */
    private fun authoringResolution(
        interactivity: Interactivity,
        zones: List<CampaignZone>,
    ): Resolution {
        val declaredWidth = interactivity.resolutionWidth.takeIf { it > 0 } ?: DEFAULT_WIDTH
        val declaredHeight = interactivity.resolutionHeight.takeIf { it > 0 } ?: DEFAULT_HEIGHT

        val boxWidth = zones.maxOfOrNull { it.x + it.width } ?: 0
        val boxHeight = zones.maxOfOrNull { it.y + it.height } ?: 0
        if (boxWidth <= 0 || boxHeight <= 0) return Resolution(declaredWidth, declaredHeight)

        val width = minOf(declaredWidth, boxWidth)
        val height = minOf(declaredHeight, boxHeight)
        if (width != declaredWidth || height != declaredHeight) {
            Log.i(
                TAG,
                "'${interactivity.name}' declares ${declaredWidth}x$declaredHeight but its zones " +
                    "only span ${boxWidth}x$boxHeight — scaling against ${width}x$height"
            )
        }
        return Resolution(width, height)
    }

    /**
     * How long the interactivity stays on screen.
     *
     * The zone that takes longest to play through decides, because the campaign is only finished
     * once every zone is. `trigger.duration` is only a fallback: the CMS sends `duration: 1` next
     * to content whose own media items run for 15s, so trusting it would cut playback off almost
     * immediately.
     */
    fun displayDurationSeconds(zones: List<CampaignZone>, trigger: Trigger): Int {
        val longestZone = zones.maxOfOrNull { zone ->
            zone.mediaItems.sumOf { it.settings?.duration ?: 0 }
        } ?: 0

        val once = when {
            longestZone > 0 -> longestZone
            trigger.duration > 0 -> trigger.duration
            else -> FALLBACK_DURATION_SECONDS
        }
        // "Repeat N times": the content plays N full times before the next action.
        return once * (trigger.repeat ?: 1).coerceIn(1, MAX_REPEAT)
    }

    /**
     * Plays [content] inside one region of [host] (the campaign on screen) instead of full
     * screen: [host] keeps every other region, and the named one shows the trigger's media.
     * Matches the region's CMS name (case-insensitive) or its number. Null when [host] has no
     * such region, so the caller falls back to full screen.
     */
    fun intoRegion(host: Campaign, content: Campaign, region: String?): Campaign? {
        val wanted = region?.trim().orEmpty()
        if (wanted.isEmpty()) return null
        val target = host.zones.firstOrNull { it.name?.trim().equals(wanted, ignoreCase = true) }
            ?: host.zones.firstOrNull { it.id.toString() == wanted }
            ?: return null
        val media = content.zones.flatMap { it.mediaItems }
        if (media.isEmpty()) return null
        return content.copy(
            resolution = host.resolution,
            zones = host.zones.map { if (it === target) it.copy(mediaItems = media) else it },
        )
    }

    /**
     * Pushes the trigger's volume onto media items that did not state one of their own.
     *
     * Gson writes 0 into a non-null Int it never saw a value for, so an item whose `settings`
     * omits `volume` is indistinguishable from one asking for silence — and today both play muted.
     * Treating 0 as "not sent" can therefore only un-mute content that is silent either way.
     *
     * `other_volume` is carried into `other_media_default_volume` for completeness; nothing in the
     * player consumes it yet, so cross-zone ducking is still a no-op.
     */
    private fun applyTriggerAudio(zones: List<CampaignZone>, trigger: Trigger) {
        if (trigger.volume <= 0 && trigger.otherVolume <= 0) return

        for (zone in zones) {
            for (media in zone.mediaItems) {
                val settings = media.settings ?: continue
                media.settings = settings.copy(
                    volume = settings.volume?.takeIf { it > 0 } ?: trigger.volume,
                    other_media_default_volume = settings.other_media_default_volume
                        .takeIf { it > 0 } ?: trigger.otherVolume,
                )
            }
        }
    }

    /**
     * SGX-051's fix, applied to the interactivity path too: rewrite the generic `"content"` media
     * type into a concrete one. [FragmentFactory.create] has no branch for `"content"` and renders
     * nothing, and the conversion used to skip this entirely — only campaign payloads were
     * normalized.
     */
    private fun normalizeMediaTypes(zones: List<CampaignZone>) {
        for (zone in zones) {
            for (media in zone.mediaItems) {
                if (media.mediaType == FragmentFactory.MEDIA_TYPE_CONTENT) {
                    media.mediaType = getMediaTypeFromUrl(media.mediaUrl)
                }
                media.zones?.takeIf { it.isNotEmpty() }?.let { normalizeMediaTypes(it) }
            }
        }
    }

    /**
     * Proof of play for trigger content. The backend sends a trigger's library items with their
     * id as `id` and no `item_id` (create_interactivity), and plays are reported by `item_id`,
     * so trigger plays (Run now, Local API, touch, key, time) were never reported. Copies `id`
     * into `item_id` for library items; web apps report by their instance URL, and ads and nested
     * layouts are left alone.
     */
    internal fun nameLibraryItems(zones: List<CampaignZone>) {
        for (zone in zones) {
            for (media in zone.mediaItems) {
                val nested = media.zones
                if (!nested.isNullOrEmpty()) {
                    nameLibraryItems(nested)
                    continue
                }
                if (!media.item_id.isNullOrBlank()) continue
                val type = (media.mediaType as String?)?.trim()?.lowercase().orEmpty()
                if (type == FragmentFactory.WEB_APP_INSTANCE || type == AD_SLOT) continue
                val id = (media.id as String?)?.trim().orEmpty()
                if (UUID_RE.matches(id)) media.item_id = id
            }
        }
    }

    private const val AD_SLOT = "ad_slot"
    private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private const val DEFAULT_WIDTH = 1920
    private const val DEFAULT_HEIGHT = 1080
}
