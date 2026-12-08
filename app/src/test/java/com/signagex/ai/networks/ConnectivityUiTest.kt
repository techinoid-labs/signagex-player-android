package com.signagex.ai.networks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityUiTest {

    @Test
    fun `network lost with content on the screen - it plays on`() {
        assertFalse(ConnectivityUi.showConnecting(paired = true, hasPlaylist = true))
    }

    @Test
    fun `network lost with nothing to play - the connecting page, as before`() {
        assertTrue(ConnectivityUi.showConnecting(paired = true, hasPlaylist = false))
        assertTrue(ConnectivityUi.showConnecting(paired = false, hasPlaylist = false))
        assertTrue(ConnectivityUi.showConnecting(paired = false, hasPlaylist = true))
    }

    @Test
    fun `network back while content plays - left alone, no restart from the first item`() {
        assertFalse(ConnectivityUi.restartPlayback(showingConnecting = false, paired = true, hasPlaylist = true))
    }

    @Test
    fun `network back on the connecting page - playback starts`() {
        assertTrue(ConnectivityUi.restartPlayback(showingConnecting = true, paired = true, hasPlaylist = true))
    }

    @Test
    fun `network back with nothing playing - starts as before (pairing, first playlist)`() {
        assertTrue(ConnectivityUi.restartPlayback(showingConnecting = false, paired = false, hasPlaylist = false))
        assertTrue(ConnectivityUi.restartPlayback(showingConnecting = false, paired = true, hasPlaylist = false))
    }

    @Test
    fun `a screen stopped by the CMS stays stopped when the network drops or comes back`() {
        assertFalse(ConnectivityUi.showConnecting(paired = true, hasPlaylist = false, stopped = true))
        assertFalse(ConnectivityUi.restartPlayback(showingConnecting = false, paired = true, hasPlaylist = false, stopped = true))
        assertFalse(ConnectivityUi.restartPlayback(showingConnecting = false, paired = true, hasPlaylist = true, stopped = true))
    }
}
