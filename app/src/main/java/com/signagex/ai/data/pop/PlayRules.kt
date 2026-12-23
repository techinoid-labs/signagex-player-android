package com.signagex.ai.data.pop

/**
 * What a finished play is worth (proof of play contract v3 §4.1 and §7.3, decision D1).
 * Kept free of Android so every rule is unit tested.
 */
object PlayRules {
    /** D1: an item alone in a zone (no turn length) sends one completed play per slice. */
    const val ALWAYS_ON_SLICE_SECONDS = 300

    /** Under this on screen, a cut-short image or web app is not a play. */
    const val MIN_SHOWN_MS = 1_000L

    /** Under this on screen, a cut-short video is not a play. */
    const val MIN_VIDEO_SHOWN_MS = 2_000L

    /**
     * The layout's own timer starts a moment before its zones do (they are built after it is
     * handed over), so a zone taken down within this of its layout's end left at the end of its
     * turn, not early.
     */
    const val TURN_END_GRACE_MS = 3_000L

    /**
     * How an item alone in its zone is counted. Nothing re-renders it, so it stays on screen
     * for its layout's whole time:
     * - no turn length (the screen's only campaign, an endless on-demand repeat): always on,
     *   one play per [ALWAYS_ON_SLICE_SECONDS] (D1);
     * - a turn no longer than the item: one play for the turn;
     * - a turn that holds several showings (an image held on, a video looping, "play twice"):
     *   one play per showing, as the other players count it (contract: "a looping video counts
     *   once per loop").
     *
     * @property expectedSeconds the length of one play (null = an always-on slice).
     * @property sliceSeconds how often a play is closed while the item stays up; null = only
     *           when its turn ends.
     */
    data class SingleItemTiming(val expectedSeconds: Int?, val sliceSeconds: Int?)

    fun singleItemTiming(itemSeconds: Int, turnSeconds: Int?): SingleItemTiming = when {
        turnSeconds == null -> SingleItemTiming(null, ALWAYS_ON_SLICE_SECONDS)
        itemSeconds <= 0 || itemSeconds >= turnSeconds -> SingleItemTiming(turnSeconds, null)
        else -> SingleItemTiming(itemSeconds, itemSeconds)
    }

    /** How a play ended. */
    enum class Ending {
        /** The item's own time ran out (its turn, or a 300 s slice of an always-on item). */
        NATURAL,

        /** Taken off screen early: layout rebuilt, schedule change, app hidden, zone cleared. */
        CUT,

        /**
         * The layout's time on screen ran out (the screen loop moved on, an on-demand run or a
         * trigger's time ended) and took the item with it. Its own turn is judged with
         * [TURN_END_GRACE_MS]: a few hundred ms short is still in full.
         */
        TURN_OVER,
    }

    sealed class Outcome {
        object Completed : Outcome()
        data class Partial(val percent: Int) : Outcome()

        /** Too short to be a play: nothing is sent. */
        object Nothing : Outcome()
    }

    /**
     * @param expectedSeconds the item's turn; null for an always-on item (D1 slices instead).
     * @param partialRequested a web app ended the item and asked for a partial play.
     */
    fun decide(
        ending: Ending,
        elapsedMs: Long,
        expectedSeconds: Int?,
        isVideo: Boolean,
        partialRequested: Boolean = false,
    ): Outcome {
        val shown = elapsedMs.coerceAtLeast(0)
        val minimum = if (isVideo) MIN_VIDEO_SHOWN_MS else MIN_SHOWN_MS
        val fullMs = (expectedSeconds ?: ALWAYS_ON_SLICE_SECONDS).coerceAtLeast(1) * 1000L

        if (ending == Ending.NATURAL && !partialRequested) return Outcome.Completed
        if (shown < minimum) return Outcome.Nothing
        if (ending == Ending.TURN_OVER && !partialRequested) {
            // An item with no turn of its own (alone in its zone) is on screen for the layout's
            // whole time: in full. Otherwise the layout may end before the item's turn does.
            if (expectedSeconds == null || shown + TURN_END_GRACE_MS >= fullMs) return Outcome.Completed
        }
        if (!partialRequested && shown >= fullMs) return Outcome.Completed
        return Outcome.Partial(percent(shown, fullMs))
    }

    /**
     * How a zone that is being taken down ended: [Ending.TURN_OVER] at (or just before) the end
     * of its layout's time, [Ending.CUT] before that or when the layout has no end (it stays
     * until something else replaces it). Times are on one monotonic clock.
     */
    fun endingAtTeardown(nowMs: Long, turnEndsAtMs: Long?): Ending =
        if (turnEndsAtMs != null && nowMs >= turnEndsAtMs - TURN_END_GRACE_MS) Ending.TURN_OVER else Ending.CUT

    /** 1-99: a partial play is never 0 % (it passed the minimum) nor 100 % (it was cut). */
    fun percent(shownMs: Long, fullMs: Long): Int =
        ((shownMs * 100) / fullMs.coerceAtLeast(1)).toInt().coerceIn(1, 99)

    /** Video and audio share the stricter minimum. */
    fun isVideoType(mediaType: String?): Boolean {
        val t = mediaType?.trim()?.lowercase().orEmpty()
        return t == "video" || t.startsWith("video/") || t.startsWith("audio/")
    }
}

/**
 * What a play is reported as: a library item (`content_id` = its `item_id`), or a web app /
 * Photo Wall (`entity_type` `web_app`, `content_id` = the instance id; the server decides
 * whether it is a Photo Wall). Null when the item cannot be reported (text, sticker without an
 * item id, composition): those never had proof of play.
 */
data class PopTarget(val contentId: String, val entityType: String?) {
    companion object {
        const val ENTITY_WEB_APP = "web_app"
        const val MEDIA_TYPE_WEB_APP = "web_app_instance"
        private const val WEB_APP_PATH = "/web-app-instance-offline/"
        private const val WEB_APP_CAMPAIGN_PREFIX = "web_app_instance_"

        fun resolve(mediaType: String?, mediaUrl: String?, itemId: String?, campaignId: String?): PopTarget? {
            val instanceFromUrl = instanceIdFrom(mediaUrl)
            val isWebApp = mediaType == MEDIA_TYPE_WEB_APP ||
                (instanceFromUrl != null && itemId.isNullOrBlank())
            if (isWebApp) {
                val id = instanceFromUrl
                    ?: campaignId?.takeIf { it.startsWith(WEB_APP_CAMPAIGN_PREFIX) }
                        ?.removePrefix(WEB_APP_CAMPAIGN_PREFIX)?.takeIf { it.isNotBlank() }
                    ?: return null
                return PopTarget(id, ENTITY_WEB_APP)
            }
            val content = itemId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return PopTarget(content, null)
        }

        /** `…/v1/web-app-instance-offline/<id>[/download][?v=…]` → `<id>`. */
        fun instanceIdFrom(url: String?): String? {
            val path = url?.substringBefore('?')?.substringBefore('#') ?: return null
            val index = path.indexOf(WEB_APP_PATH)
            if (index < 0) return null
            return path.substring(index + WEB_APP_PATH.length).trim('/').substringBefore('/')
                .takeIf { it.isNotEmpty() }
        }
    }
}
