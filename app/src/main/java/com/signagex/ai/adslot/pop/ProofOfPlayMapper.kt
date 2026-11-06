package com.signagex.ai.adslot.pop

import com.signagex.ai.adslot.playback.ResolvedAdPlay
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object ProofOfPlayMapper {

    private val isoUtcFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    fun toRequest(
        play: ResolvedAdPlay,
        playerCode: String,
        status: String,
        completionPercent: Int,
        durationSeconds: Int = play.durationSeconds,
        errorMessage: String? = null,
        playedAtEpochMs: Long = play.startedAtMs,
    ): ProofOfPlayRequest {
        val item = play.slot.items.orEmpty().minByOrNull { it.sort_order }
        val media = play.resolvedMedia
        val creativeUrl = media.mediaUrl

        return ProofOfPlayRequest(
            player_code = playerCode,
            ad_campaign_id = play.slot.ad_campaign_id,
            campaign_id = play.layoutCampaignId.orEmpty(),
            ad_campaign_item_id = item?.ad_campaign_item_id
                ?: play.slot.ad_campaign_item_id.orEmpty(),
            content_id = item?.content_id.orEmpty(),
            slot_timeline_id = play.slot.slot_timeline_id,
            ad_zone_id = play.slot.ad_zone_id,
            zone_id = play.zoneId,
            zone_name = play.zoneName,
            creative_name = extractCreativeName(creativeUrl),
            creative_url = creativeUrl,
            media_type = media.mediaType,
            status = status,
            duration_seconds = durationSeconds,
            completion_percent = completionPercent,
            played_at = formatPlayedAt(playedAtEpochMs),
            error_message = errorMessage,
            client_event_id = play.clientEventId,
        )
    }

    fun extractCreativeName(url: String): String {
        return url.substringBefore("?").substringAfterLast("/").ifBlank { "unknown" }
    }

    fun formatPlayedAt(epochMs: Long): String = isoUtcFormat.format(epochMs)
}
