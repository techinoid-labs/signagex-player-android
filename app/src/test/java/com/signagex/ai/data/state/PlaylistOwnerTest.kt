package com.signagex.ai.data.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistOwnerTest {
    @Test
    fun `screen paired under a new code drops the old organisation's playlist`() {
        val oldPairing = PlaylistOwner.of("a1b2c3", "player-afeef")
        val newPairing = PlaylistOwner.of("6432ce", "player-tech-solution")
        assertTrue(PlaylistOwner.belongsElsewhere(oldPairing, newPairing))
    }

    @Test
    fun `same code but a new player record is a different pairing`() {
        assertTrue(PlaylistOwner.belongsElsewhere(PlaylistOwner.of("6432ce", "old-id"), PlaylistOwner.of("6432ce", "new-id")))
    }

    @Test
    fun `the screen's own playlist is kept`() {
        val own = PlaylistOwner.of("6432ce", "player-1")
        assertFalse(PlaylistOwner.belongsElsewhere(own, PlaylistOwner.of("6432CE", "player-1")))
    }

    @Test
    fun `an unknown part is never treated as a change`() {
        // Older installs have no stamp at all.
        assertFalse(PlaylistOwner.belongsElsewhere(null, PlaylistOwner.of("6432ce", "p")))
        assertFalse(PlaylistOwner.belongsElsewhere("", PlaylistOwner.of("6432ce", "p")))
        // Stamped before the player record was known, or a response without it.
        assertFalse(PlaylistOwner.belongsElsewhere(PlaylistOwner.of("6432ce", null), PlaylistOwner.of("6432ce", "p")))
        assertFalse(PlaylistOwner.belongsElsewhere(PlaylistOwner.of("6432ce", "p"), PlaylistOwner.of("6432ce", null)))
    }

    @Test
    fun `reads the player id from the cached details`() {
        assertEquals("abc", PlaylistOwner.playerIdFromDetails("""{"paired":true,"data":{"id":"abc","name":"TC Player"}}"""))
        assertNull(PlaylistOwner.playerIdFromDetails("""{"paired":false,"data":{"id":null}}"""))
        assertNull(PlaylistOwner.playerIdFromDetails("""{"paired":false}"""))
        assertNull(PlaylistOwner.playerIdFromDetails("not json"))
        assertNull(PlaylistOwner.playerIdFromDetails(""))
    }
}
