package com.signagex.ai.data.pop

import com.signagex.ai.data.pop.PlayRules.Ending
import com.signagex.ai.data.pop.PlayRules.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayRulesTest {

    @Test
    fun aTurnThatRunsOutIsCompleted() {
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.NATURAL, 10_000, 10, isVideo = false))
        // A video that ends a little early on its own (decoder rounding) is still completed.
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.NATURAL, 9_400, 10, isVideo = true))
    }

    @Test
    fun cutShortIsPartialWithItsShare() {
        assertEquals(Outcome.Partial(40), PlayRules.decide(Ending.CUT, 4_000, 10, isVideo = false))
        assertEquals(Outcome.Partial(25), PlayRules.decide(Ending.CUT, 5_000, 20, isVideo = true))
    }

    @Test
    fun tooShortIsNothing() {
        assertEquals(Outcome.Nothing, PlayRules.decide(Ending.CUT, 999, 10, isVideo = false))
        assertEquals(Outcome.Partial(10), PlayRules.decide(Ending.CUT, 1_000, 10, isVideo = false))
        assertEquals("video needs 2 s", Outcome.Nothing, PlayRules.decide(Ending.CUT, 1_999, 10, isVideo = true))
        assertEquals(Outcome.Partial(10), PlayRules.decide(Ending.CUT, 2_000, 20, isVideo = true))
        assertEquals("negative clock skew", Outcome.Nothing, PlayRules.decide(Ending.CUT, -5_000, 10, isVideo = false))
    }

    @Test
    fun cutAfterTheFullTurnIsCompleted() {
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.CUT, 10_500, 10, isVideo = false))
    }

    @Test
    fun alwaysOnItemsUseTheFiveMinuteSlice() {
        assertEquals(300, PlayRules.ALWAYS_ON_SLICE_SECONDS)
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.NATURAL, 300_000, null, isVideo = false))
        // Taken off 90 s into a slice: 30 % of it.
        assertEquals(Outcome.Partial(30), PlayRules.decide(Ending.CUT, 90_000, null, isVideo = false))
    }

    @Test
    fun aWebAppThatAsksForPartialIsPartialEvenWhenItsTimeRanOut() {
        assertEquals(Outcome.Partial(99), PlayRules.decide(Ending.NATURAL, 12_000, 10, isVideo = false, partialRequested = true))
        assertEquals(Outcome.Partial(50), PlayRules.decide(Ending.NATURAL, 5_000, 10, isVideo = false, partialRequested = true))
        assertEquals(Outcome.Nothing, PlayRules.decide(Ending.NATURAL, 500, 10, isVideo = false, partialRequested = true))
    }

    @Test
    fun theEndOfTheLayoutsTimeIsTheEndOfTheTurn() {
        // Alone in its zone in a 30 s turn of the screen loop: one play in full, even a little short.
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.TURN_OVER, 29_400, 30, isVideo = false))
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.TURN_OVER, 27_000, 30, isVideo = true))
        // The layout ended well before the item's own turn (a zone longer than its campaign).
        assertEquals(Outcome.Partial(66), PlayRules.decide(Ending.TURN_OVER, 8_000, 12, isVideo = true))
        // Too short is still nothing.
        assertEquals(Outcome.Nothing, PlayRules.decide(Ending.TURN_OVER, 500, 30, isVideo = false))
        // A web app that asked for partial keeps it.
        assertEquals(Outcome.Partial(50), PlayRules.decide(Ending.TURN_OVER, 15_000, 30, isVideo = false, partialRequested = true))
        // No turn length at all: the item was on screen for the whole time.
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.TURN_OVER, 40_000, null, isVideo = false))
    }

    @Test
    fun aZoneTakenDownNearItsLayoutsEndLeftAtTheEndOfItsTurn() {
        val end = 100_000L
        assertEquals(Ending.TURN_OVER, PlayRules.endingAtTeardown(end, end))
        assertEquals(Ending.TURN_OVER, PlayRules.endingAtTeardown(end + 5_000, end))
        assertEquals("the layout timer starts a moment before the zones", Ending.TURN_OVER, PlayRules.endingAtTeardown(end - 2_500, end))
        assertEquals("a republish mid-turn is a cut", Ending.CUT, PlayRules.endingAtTeardown(end - 10_000, end))
        assertEquals("no end to the layout's time", Ending.CUT, PlayRules.endingAtTeardown(end, null))
    }

    @Test
    fun percentStaysBetween1And99() {
        assertEquals(1, PlayRules.percent(1, 1_000_000))
        assertEquals(99, PlayRules.percent(5_000, 5_000))
        assertEquals(99, PlayRules.percent(9_000, 5_000))
        assertEquals("a zero turn never divides by zero", 99, PlayRules.percent(1_000, 0))
    }

    @Test
    fun videoAndAudioAreVideoTypes() {
        assertTrue(PlayRules.isVideoType("video"))
        assertTrue(PlayRules.isVideoType("video/mp4"))
        assertTrue(PlayRules.isVideoType(" Video/WebM "))
        assertTrue(PlayRules.isVideoType("audio/mpeg"))
        assertFalse(PlayRules.isVideoType("image/png"))
        assertFalse(PlayRules.isVideoType("web_app_instance"))
        assertFalse(PlayRules.isVideoType(null))
    }

    @Test
    fun libraryMediaReportsItsItemId() {
        assertEquals(PopTarget("c-1", null), PopTarget.resolve("image/png", "https://cdn/x.png", "c-1", "camp-1"))
        assertEquals(PopTarget("c-2", null), PopTarget.resolve("video/mp4", null, " c-2 ", null))
    }

    @Test
    fun webAppsReportTheirInstanceId() {
        val url = "https://api.example/v1/web-app-instance-offline/inst-9/download?v=3"
        assertEquals(PopTarget("inst-9", "web_app"), PopTarget.resolve("web_app_instance", url, null, "camp-1"))
        // Without an item id, the offline path alone marks a web app.
        assertEquals(PopTarget("inst-9", "web_app"), PopTarget.resolve("text/html", url, null, null))
        // A web app published on its own: the id comes from the campaign key.
        assertEquals(PopTarget("inst-7", "web_app"), PopTarget.resolve("web_app_instance", null, null, "web_app_instance_inst-7"))
    }

    @Test
    fun itemsWithoutAnIdAreNotReported() {
        assertNull("text / composition", PopTarget.resolve("text", null, null, "camp-1"))
        assertNull(PopTarget.resolve("image/png", "https://cdn/x.png", "  ", null))
        assertNull("web app with no id anywhere", PopTarget.resolve("web_app_instance", null, null, "camp-1"))
        assertNull(PopTarget.resolve("web_app_instance", null, null, "web_app_instance_"))
    }

    @Test
    fun instanceIdIgnoresQueryHashAndDownload() {
        assertEquals("abc", PopTarget.instanceIdFrom("http://h/v1/web-app-instance-offline/abc"))
        assertEquals("abc", PopTarget.instanceIdFrom("http://h/v1/web-app-instance-offline/abc/"))
        assertEquals("abc", PopTarget.instanceIdFrom("http://h/v1/web-app-instance-offline/abc#top"))
        assertNull(PopTarget.instanceIdFrom("http://h/v1/web-app-instance-offline/"))
        assertNull(PopTarget.instanceIdFrom("http://h/content/abc.png"))
        assertNull(PopTarget.instanceIdFrom(null))
    }

    @Test
    fun anItemAloneWithNoTurnLengthIsAlwaysOn() {
        val t = PlayRules.singleItemTiming(itemSeconds = 10, turnSeconds = null)
        assertEquals(null, t.expectedSeconds)
        assertEquals(PlayRules.ALWAYS_ON_SLICE_SECONDS, t.sliceSeconds)
    }

    @Test
    fun anItemAloneInATurnNoLongerThanItIsOnePlay() {
        assertEquals(PlayRules.SingleItemTiming(10, null), PlayRules.singleItemTiming(itemSeconds = 12, turnSeconds = 10))
        assertEquals(PlayRules.SingleItemTiming(10, null), PlayRules.singleItemTiming(itemSeconds = 10, turnSeconds = 10))
    }

    @Test
    fun anItemAloneInALongerTurnCountsEachShowing() {
        // "Play twice" of a 10 s image, an 8 s image alone in a 28 s zone, a looping 12 s video.
        assertEquals(PlayRules.SingleItemTiming(10, 10), PlayRules.singleItemTiming(itemSeconds = 10, turnSeconds = 20))
        assertEquals(PlayRules.SingleItemTiming(8, 8), PlayRules.singleItemTiming(itemSeconds = 8, turnSeconds = 28))
        assertEquals(PlayRules.SingleItemTiming(12, 12), PlayRules.singleItemTiming(itemSeconds = 12, turnSeconds = 60))
    }

    @Test
    fun theLastShowingCutByTheTurnsEndIsPartialUnlessNearlyFull() {
        // 8 s image alone in a 28 s turn: showings close at 8, 16, 24; the turn ends at 28.
        assertEquals(Outcome.Partial(50), PlayRules.decide(Ending.TURN_OVER, 4_000, 8, isVideo = false))
        assertEquals(Outcome.Completed, PlayRules.decide(Ending.TURN_OVER, 6_000, 8, isVideo = false))
    }
}
