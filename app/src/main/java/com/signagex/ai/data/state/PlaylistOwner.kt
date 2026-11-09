package com.signagex.ai.data.state

import org.json.JSONObject

/**
 * Which pairing the cached playlist (PREF_DEVICE_PLAYLIST) was received for.
 *
 * A screen moved to another organisation used to keep playing the previous organisation's
 * campaigns: the cache is only cleared by an MQTT delete, and the CMS never pushes an empty
 * playlist to a player with nothing published (the periodic re-send is skipped when there is
 * no content). So a device whose old player was deleted while it was offline, and that was then
 * paired to a new organisation, looped the old content until the new owner published something.
 *
 * The cache is stamped with the player code and the CMS player id it arrived under. When the
 * screen is paired as a different code or a different player record, the cache belongs to
 * someone else and must go. Nothing here reacts to a failed request — only a definite change of
 * identity — so offline playback of the screen's own content is untouched.
 */
object PlaylistOwner {
    const val PREF_PLAYLIST_OWNER = "device.details.playlist.owner"

    private const val SEPARATOR = "|"

    fun of(playerCode: String?, playerId: String?): String =
        playerCode.orEmpty().trim() + SEPARATOR + playerId.orEmpty().trim()

    /** The CMS player id inside a cached `player/connection` / `action_setup_player` body. */
    fun playerIdFromDetails(detailsJson: String?): String? {
        if (detailsJson.isNullOrBlank()) return null
        return try {
            JSONObject(detailsJson).optJSONObject("data")
                ?.takeUnless { it.isNull("id") }
                ?.optString("id")
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * True when a playlist stamped [stored] cannot belong to the pairing [current].
     *
     * A part that is unknown on either side (an older install with no stamp, or a response
     * without the player record) is not evidence of a change, so it never causes a wipe.
     */
    fun belongsElsewhere(stored: String?, current: String): Boolean {
        if (stored.isNullOrEmpty()) return false
        val (storedCode, storedId) = split(stored)
        val (currentCode, currentId) = split(current)
        if (storedCode.isNotEmpty() && currentCode.isNotEmpty() && !storedCode.equals(currentCode, ignoreCase = true)) return true
        if (storedId.isNotEmpty() && currentId.isNotEmpty() && storedId != currentId) return true
        return false
    }

    private fun split(owner: String): Pair<String, String> {
        val i = owner.indexOf(SEPARATOR)
        return if (i < 0) owner to "" else owner.substring(0, i) to owner.substring(i + 1)
    }
}
