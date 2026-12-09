package com.signagex.ai.data.mqtt

/**
 * Pairing over MQTT: what a screen waiting to be paired sends, and how it treats a replayed delete.
 *
 * When a code is typed into the CMS, the backend waits about 15 s for the screen to answer on
 * `{code}`. Since 1.0.30 `player_details` is no longer retained and goes out once per connection
 * (on subscribe), so a brand-new screen whose code was typed in later had nothing more to say and
 * pairing failed ("MQTT response failed"). Windows, Linux, Tizen and Chrome re-send their details
 * on every pairing poll while unpaired; Android now re-sends them every [INTERVAL_MS], which is
 * inside the CMS's wait, for as long as the last `player/connection` says the screen is waiting
 * to be paired. A stopped screen ([STOP_ACTION]) is not waiting to be paired and stays quiet.
 *
 * After a delete the CMS leaves `action_delete` retained on `{code}`. Every re-subscribe replayed
 * it, and applying it reconnects, so a removed screen wiped itself and reconnected about every
 * 2.5 s for as long as it stayed unpaired. A retained delete is still applied once (a screen that
 * was off when it was removed must still be wiped); a replay of it before the screen has been
 * paired again is skipped. A live delete is always applied.
 */
object PairingAnnounce {

    /** How often a screen waiting to be paired re-sends `player_details`. */
    const val INTERVAL_MS = 10_000L

    /** The `player/connection` action for a screen the backend has stopped (it stays paired). */
    const val STOP_ACTION = "action_stop_player"

    /** Pref: a delete was applied and the screen has not been paired since. */
    const val PREF_DELETED_SINCE_PAIRED = "pairing.deleted_since_paired"

    /** True while the screen should show its code and keep announcing itself. */
    fun awaitingPairing(paired: Boolean, action: String?): Boolean =
        !paired && action != STOP_ACTION

    /** Whether to carry out an `action_delete`. */
    fun applyDelete(retained: Boolean, deletedSincePaired: Boolean): Boolean =
        !retained || !deletedSincePaired
}
