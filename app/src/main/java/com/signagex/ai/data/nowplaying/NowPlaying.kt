package com.signagex.ai.data.nowplaying

import org.json.JSONObject

/**
 * The `now_playing` wire contract: what is on screen right now, published on the player's own
 * topic the moment it changes, so the CMS "Playing Loop" can show exactly that instead of
 * estimating from loop durations.
 *
 * ```
 * {"action":"now_playing","sender":"android","data":{
 *   "key":"<payload campaign_id | interactivity_<id> | no_content | off_hours>",
 *   "name":"...", "reason":"scheduled|interactivity|on_demand|trigger|api|off_hours|no_content",
 *   "child_index":<int|null>, "child_id":"<media item id|null>", "child_name":"...|null",
 *   "media_url":"<url|null>", "media_type":"image|video|...|null",
 *   "started_at":<device epoch ms>, "duration_s":<number|null>, "zone_count":<int|null>,
 *   "sent_at":<device epoch ms>}}
 * ```
 * `child_index` is the position in the layout's first zone; the CMS only uses it for playlist
 * entries (a campaign is one loop entry whatever its zones show).
 * The CMS asks for the current state with `{"action":"request_now_playing"}`.
 */
object NowPlaying {
    const val ACTION = "now_playing"
    const val ACTION_REQUEST = "request_now_playing"

    const val REASON_OFF_HOURS = "off_hours"
    const val REASON_NO_CONTENT = "no_content"
    const val KEY_OFF_HOURS = "off_hours"
    const val KEY_NO_CONTENT = "no_content"

    /** Interactivity content is keyed apart from loop items, whose ids it could collide with. */
    const val INTERACTIVITY_PREFIX = "interactivity_"

    /** Playback type of content built from an interactivity (InteractivityCampaignMapper). */
    const val INTERACTIVITY_PLAYBACK_TYPE = "create_interactivity"

    /** What is on screen. [childIndex] is the position in the layout's main (first) zone. */
    data class State(
        val key: String,
        val name: String?,
        val reason: String,
        val childIndex: Int? = null,
        val childId: String? = null,
        val childName: String? = null,
        val mediaUrl: String? = null,
        val mediaType: String? = null,
        val startedAt: Long,
        val durationS: Number? = null,
        /** Regions of the layout: more than one means the main zone is only part of the screen. */
        val zoneCount: Int? = null,
    )

    /** The key the CMS knows the layout by. */
    fun keyFor(campaignId: String, playbackType: String?): String =
        if (playbackType == INTERACTIVITY_PLAYBACK_TYPE && !campaignId.startsWith(INTERACTIVITY_PREFIX)) {
            INTERACTIVITY_PREFIX + campaignId
        } else {
            campaignId
        }

    fun build(state: State, sentAt: Long): JSONObject {
        val data = JSONObject()
            .put("key", state.key)
            .put("name", state.name.orNull())
            .put("reason", state.reason)
            .put("child_index", state.childIndex ?: JSONObject.NULL)
            .put("child_id", state.childId.orNull())
            .put("child_name", state.childName.orNull())
            .put("media_url", state.mediaUrl.orNull())
            .put("media_type", state.mediaType.orNull())
            .put("started_at", state.startedAt)
            .put("duration_s", state.durationS?.takeIf { it.toDouble() > 0 } ?: JSONObject.NULL)
            .put("zone_count", state.zoneCount ?: JSONObject.NULL)
            .put("sent_at", sentAt)
        return JSONObject()
            .put("action", ACTION)
            .put("sender", "android")
            .put("data", data)
    }

    private fun String?.orNull(): Any = this?.takeIf { it.isNotBlank() } ?: JSONObject.NULL

    /**
     * Drops a report of the same key + child within [windowMs] of the last one: re-delivered
     * UI states and back-to-back zone restarts would otherwise publish the same item twice.
     */
    class Throttle(private val windowMs: Long = 300L) {
        private var lastKey: String? = null
        private var lastChild: Int? = null
        private var lastAt = Long.MIN_VALUE

        @Synchronized
        fun shouldSend(key: String, childIndex: Int?, nowMs: Long): Boolean {
            val duplicate = key == lastKey && childIndex == lastChild &&
                lastAt != Long.MIN_VALUE && nowMs - lastAt in 0 until windowMs
            if (duplicate) return false
            lastKey = key
            lastChild = childIndex
            lastAt = nowMs
            return true
        }
    }
}
