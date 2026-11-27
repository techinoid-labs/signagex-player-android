package com.signagex.ai.data.restriction

/**
 * Everything [RestrictionEngine] needs to answer a `player_tag` / `player_name` / `player_os`
 * restriction — i.e. the identity of the screen the restriction is being evaluated on.
 *
 * The CMS sends these restrictions to the player rather than resolving them server-side
 * (see `campaign-restriction-player.formatter.ts`, which forwards `{type, operator, values}`
 * verbatim), so the player has to know who it is. Before SGX-056 it did not, and every
 * `player_tag` restriction was treated as an unknown type and silently failed the whole
 * campaign — the screen went to "No Scheduled Content Found" and stayed there.
 *
 * [tags] comes off the campaign payload's own `player_tags` array, which the CMS fills with
 * THIS player's tags. [name] and [os] come from the pairing response (`PlayerModel`).
 */
data class PlayerContext(
    val tags: List<String> = emptyList(),
    val name: String? = null,
    val os: String = DEFAULT_OS,
    /** The CMS location name of this screen (players.location_name, or a hand-set one). */
    val locationName: String? = null,
) {
    companion object {
        /** What the CMS's Player OS picker calls this platform. */
        const val DEFAULT_OS = "Android"

        val EMPTY = PlayerContext()
    }
}
