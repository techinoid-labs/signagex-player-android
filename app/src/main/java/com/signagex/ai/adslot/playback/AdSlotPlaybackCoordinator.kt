package com.signagex.ai.adslot.playback

import android.util.Log
import com.signagex.ai.adslot.model.MEDIA_TYPE_AD_SLOT
import com.signagex.ai.adslot.schedule.AdSlotScheduleEvaluator
import com.signagex.ai.adslot.schedule.DaypartResolver
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.domain.model.common.Schedule
import com.signagex.ai.domain.model.common.Settings
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdSlotPlaybackCoordinator @Inject constructor(
    private val scheduleEvaluator: AdSlotScheduleEvaluator,
) {

    fun prepare(
        media: MediaItem,
        zoneId: Int,
        layoutCampaignId: String? = null,
        zoneName: String? = null,
    ): AdSlotPlayDecision {
        if (media.mediaType != MEDIA_TYPE_AD_SLOT) {
            return AdSlotPlayDecision.NotAdSlot
        }

        val slot = media.ad_slot
        if (slot == null) {
            Log.w(TAG, "ad_slot media missing ad_slot payload: ${media.id}")
            return AdSlotPlayDecision.Skipped
        }

        if (!scheduleEvaluator.shouldPlay(slot)) {
            return AdSlotPlayDecision.Skipped
        }

        val item = slot.items.orEmpty().minByOrNull { it.sort_order }
        if (item == null || item.mediaUrl.isNullOrBlank()) {
            Log.w(TAG, "no playable item in slot ${slot.slot_timeline_id}")
            return AdSlotPlayDecision.Skipped
        }

        val resolvedType = media.content_media_type?.takeIf { it.isNotBlank() }
            ?: item.mediaType?.takeIf { it.isNotBlank() }
            ?: "image/jpeg"

        val duration = item.duration_seconds
            ?: slot.schedule?.ad_duration_seconds
            ?: media.settings?.duration
            ?: 10

        val resolvedMedia = buildResolvedMedia(
            media = media,
            resolvedType = resolvedType,
            mediaUrl = item.mediaUrl!!,
            duration = duration,
        )

        val daypart = DaypartResolver.currentDaypart()
        return AdSlotPlayDecision.Allowed(
            ResolvedAdPlay(
                originalMediaId = media.id,
                slot = slot,
                resolvedMedia = resolvedMedia,
                zoneId = zoneId,
                zoneName = zoneName ?: "Zone $zoneId",
                layoutCampaignId = layoutCampaignId,
                daypart = daypart,
                durationSeconds = duration,
            )
        )
    }

    private fun buildResolvedMedia(
        media: MediaItem,
        resolvedType: String,
        mediaUrl: String,
        duration: Int,
    ): MediaItem {
        // Never use MediaItem.copy() — Gson may leave zones/settings null at runtime.
        return MediaItem(
            settings = buildSettings(media, duration),
            schedule = media.schedule,
            mediaType = resolvedType,
            mediaUrl = mediaUrl,
            zones = emptyList(),
            id = safeMediaId(media),
            content_media_type = media.content_media_type ?: resolvedType,
            ad_slot = null,
        )
    }

    private fun buildSettings(media: MediaItem, duration: Int): Settings {
        val existing = media.settings
        return Settings(
            duration = duration,
            transition = existing?.transition ?: "",
            ratio = existing?.ratio ?: "",
            volume = existing?.volume ?: 0,
            loop = existing?.loop ?: false,
            other_media_default_volume = existing?.other_media_default_volume ?: 0,
            is_paused = existing?.is_paused ?: false,
            text = existing?.text,
            fontSize = existing?.fontSize,
            fontFamily = existing?.fontFamily,
            strokeWidth = existing?.strokeWidth,
            fill = existing?.fill,
            editing = existing?.editing,
            html = existing?.html,
            remoteSrc = existing?.remoteSrc,
            rotation = existing?.rotation,
        )
    }

    private fun safeMediaId(media: MediaItem): String {
        return try {
            val id = media.id
            if (id.isNullOrBlank()) "ad_slot" else id
        } catch (_: Exception) {
            "ad_slot"
        }
    }

    companion object {
        private const val TAG = "AdSlotPlaybackCoordinator"
    }
}
