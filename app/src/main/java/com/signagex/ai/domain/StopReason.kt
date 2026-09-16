package com.signagex.ai.domain

import androidx.annotation.StringRes
import com.signagex.ai.R

/**
 * The `reason` the backend sends alongside `action_stop_player` on `POST player/connection`.
 *
 * Before this existed, five completely different situations produced a byte-identical stop
 * response, so the player fell back to showing its pairing code — which invites an action that
 * is guaranteed to be refused while the stop holds, and which reads to whoever is standing at
 * the screen as though the screen had been wiped. Nothing is deleted on a stop: the player
 * record, its groups, its content assignments and its settings all survive, so the player keeps
 * its cache and simply waits.
 *
 * [from] never fails. The backend adds reasons without a coordinated player release, so an
 * unrecognised value — and an absent one — resolves to [UNKNOWN], a plain "playback stopped"
 * message. A stop must never crash or wedge the player just because it arrived with a word
 * this build has not been taught.
 */
enum class StopReason(
    private val wireValue: String?,
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
) {
    /** An administrator removed THIS screen's licence. The account is fine. */
    LICENCE_REMOVED(
        "licence_removed",
        R.string.stop_licence_removed_title,
        R.string.stop_licence_removed_message,
    ),

    /** The organisation's subscription lapsed. */
    ORG_EXPIRED(
        "org_expired",
        R.string.stop_org_expired_title,
        R.string.stop_org_expired_message,
    ),

    /** The organisation's free trial ran out. Nothing failed — it can be upgraded. */
    DEMO_EXPIRED(
        "demo_expired",
        R.string.stop_demo_expired_title,
        R.string.stop_demo_expired_message,
    ),

    /** The organisation was suspended. */
    ORG_INACTIVE(
        "org_inactive",
        R.string.stop_org_inactive_title,
        R.string.stop_org_inactive_message,
    ),

    /** This screen's account is fine; the parent reseller that funds its licence lapsed. */
    ORG_SUSPENDED(
        "org_suspended",
        R.string.stop_org_suspended_title,
        R.string.stop_org_suspended_message,
    ),

    /** Absent, empty, or a reason added after this build shipped. */
    UNKNOWN(
        null,
        R.string.stop_unknown_title,
        R.string.stop_unknown_message,
    );

    companion object {
        /** The `action` value that means "stop", as sent by `POST player/connection`. */
        const val ACTION_STOP_PLAYER = "action_stop_player"

        fun from(reason: String?): StopReason {
            val value = reason?.trim()?.lowercase().orEmpty()
            if (value.isEmpty()) return UNKNOWN
            return entries.firstOrNull { it.wireValue == value } ?: UNKNOWN
        }
    }
}
