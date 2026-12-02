package com.signagex.ai.playlist

import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.domain.model.common.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P16: items paused in the playlist editor are skipped, unless every item is paused. */
class PausedItemsTest {

    private fun item(id: String, paused: Boolean?) = MediaItem(
        settings = paused?.let { Settings(duration = 10, other_media_default_volume = 0, is_paused = it) },
        mediaType = "image/png",
        mediaUrl = "https://x/$id.png",
        id = id,
    )

    @Test
    fun `paused items are skipped when something else plays`() {
        val items = listOf(item("a", false), item("b", true), item("c", null))
        assertTrue(PausedItems.anyPlaying(items))
        assertFalse(PausedItems.skip(items[0], zoneHasPlaying = true))
        assertTrue(PausedItems.skip(items[1], zoneHasPlaying = true))
        assertFalse("no settings: not paused", PausedItems.skip(items[2], zoneHasPlaying = true))
        assertEquals(2, PausedItems.playingCount(items))
    }

    @Test
    fun `a zone whose items are all paused keeps them`() {
        val items = listOf(item("a", true), item("b", true))
        assertFalse(PausedItems.anyPlaying(items))
        assertFalse(PausedItems.skip(items[0], zoneHasPlaying = PausedItems.anyPlaying(items)))
        assertEquals(2, PausedItems.playingCount(items))
    }

    @Test
    fun `one playing item among paused ones plays alone`() {
        assertEquals(1, PausedItems.playingCount(listOf(item("a", true), item("b", false))))
    }
}
