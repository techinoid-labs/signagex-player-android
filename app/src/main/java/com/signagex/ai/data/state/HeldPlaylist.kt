package com.signagex.ai.data.state

import org.json.JSONObject

/**
 * Connectivity (content_update_interval): data saving mode, the download schedule and the
 * Wi-Fi / wired restriction mean "new content downloads only when allowed; until then the device
 * keeps playing what it already has" (CMS help).
 *
 * A `publish_campaign` that needs files this screen does not have, received while downloads are
 * not allowed, is therefore HELD under [PREF_HELD_PLAYLIST] instead of replacing the cached
 * playlist. Before, it replaced it at once: playback then skipped every campaign whose files were
 * missing, so an edited or swapped campaign left the screen with nothing to play until the window
 * opened.
 *
 * - A publish whose files are all on the screen (reordered, removed, re-timed) applies at once,
 *   and makes an older held one obsolete.
 * - The newest publish replaces an older held one. It is kept in prefs across a restart.
 * - It is answered `content_synced` "held" at once (the CMS shows Syncing), and applied (and only
 *   then acknowledged "ok", see [ContentSyncAck.holdPending]) once downloads are allowed:
 *   PlayerConfigRuntime checks every 30 s.
 * - Unpairing or a new pairing drops it with the cached playlist.
 *
 * Same contract as the Windows, Linux and Tizen players.
 */
object HeldPlaylist {
    const val PREF_HELD_PLAYLIST = "PREF_HELD_PLAYLIST"

    /** Hold this publish? Only while downloads are not allowed and it needs a missing file. */
    fun shouldHold(downloadsAllowed: Boolean, missingFiles: Int): Boolean =
        !downloadsAllowed && missingFiles > 0

    /**
     * The content-state fields (content_change_at, content_synced_at, sync status / file counts)
     * that `player_details` / `player_state` may carry, given whether a publish is held now.
     *
     * While one is held these fields describe the OLD content the screen keeps playing. The
     * backend stamps content_change_at itself when it publishes; a snapshot carrying the older
     * value of the held content used to overwrite that stamp, so the CMS read "Synced" on the
     * previous sync while the new content waited, and the real acknowledgement sent when the held
     * publish was applied was then ignored. So while held they are left out entirely: the CMS keeps
     * what it has. Once the held publish is applied they are reported again, as before.
     */
    fun reportableContentState(state: JSONObject, held: Boolean): JSONObject =
        if (held) JSONObject() else state
}
