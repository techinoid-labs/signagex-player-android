package com.signagex.ai.data.interactivity

import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.domain.model.interactivity.Interactivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Drives the real `create_interactivity` payload from the CMS through parsing, gating and input
 * matching.
 *
 * These are JVM tests rather than on-device checks because the signage boxes this player ships on
 * have no touch digitizer — `input tap` is never delivered to the window — so touch-region
 * geometry cannot be exercised on the hardware at all. The fixture is the payload exactly as the
 * CMS sent it, so a wire-format change breaks a test rather than a screen.
 */
class InteractivityMatcherTest {

    private val engine = RestrictionEngine()
    private lateinit var items: List<Interactivity>

    /** Panel size under test — deliberately not the 1920x1080 the payload authors against. */
    private val screenWidth = 1280
    private val screenHeight = 720

    @Before
    fun setUp() {
        val json = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("interactivity_payload.json")
        ) { "fixture missing" }.bufferedReader().readText()
        items = InteractivityMatcher.parse(json)
    }

    private fun named(name: String) = items.single { it.name == name }

    // ------------------------------------------------------------------ parsing

    @Test
    fun `parses every item in the payload`() {
        assertEquals(10, items.size)
    }

    /**
     * The snake_case fields the previous model missed entirely. `touch_region` and
     * `resolution_width` silently stayed false/0, and `schedule.period` was typed as a String
     * against a JSON object, which threw and lost the whole array.
     */
    @Test
    fun `reads the snake_case wire fields`() {
        val webApp = named("play webapp every hour")

        assertTrue(webApp.touchRegion)
        assertEquals(1920, webApp.resolutionWidth)
        assertEquals(1080, webApp.resolutionHeight)
        assertFalse(webApp.playOnTop)
        assertEquals(1, webApp.control.orEmpty().size)
        assertTrue(webApp.control!!.single().anyRegion)
        assertFalse(webApp.schedule!!.alwaysPlay)

        assertEquals(10, named("Interactivity timeout").interactivityTimeout)
        assertTrue(named("On Demand").onDemand)
        assertEquals(
            "04028f96-f329-4e78-ab6e-f98c742e18f0",
            named("Player Group Trigger | custom region play").playerGroupId,
        )
    }

    /** The lowercase values the old `when` on "Play"/"Enqueue"/"Stop" could never match. */
    @Test
    fun `reads trigger types as the CMS spells them`() {
        val types = items.mapNotNull { it.triggers?.firstOrNull()?.triggerType }.toSet()
        assertEquals(setOf("play", "stop", "enqueue_and_play"), types)
    }

    /**
     * The four `trigger_type` values the CMS can send, pinned against the wire spelling. The
     * player's dispatch has a branch per value; a new one arriving here as `null` would silently
     * fall through to "unknown trigger_type" instead of playing.
     */
    @Test
    fun `parses every trigger type the CMS can send`() {
        val json = """
            {"success":true,"message":"","interactivity":[
              {"id":"a1","name":"p","on_demand":true,"schedule":{"always_play":true},
               "triggers":[{"trigger_type":"play","duration":5,"content":[]}]},
              {"id":"a2","name":"s","on_demand":true,"schedule":{"always_play":true},
               "triggers":[{"trigger_type":"stop","duration":5,"content":[]}]},
              {"id":"a3","name":"e","on_demand":true,"schedule":{"always_play":true},
               "triggers":[{"trigger_type":"enqueue","duration":5,"content":[]}]},
              {"id":"a4","name":"ep","on_demand":true,"schedule":{"always_play":true},
               "triggers":[{"trigger_type":"enqueue_and_play","duration":5,"content":[]}]}
            ]}
        """.trimIndent()

        val parsed = InteractivityMatcher.parse(json)
        assertEquals(4, parsed.size)
        assertEquals(
            listOf("play", "stop", "enqueue", "enqueue_and_play"),
            parsed.map { it.triggers!!.single().triggerType },
        )
        // On-demand items are ordinary items otherwise — they must still be resolvable by id and
        // gated like anything else, because `run_interactivity` only carries an id.
        assertEquals(4, InteractivityMatcher.onDemand(parsed).size)
        parsed.forEach { assertTrue(InteractivityMatcher.isAllowedNow(engine, it)) }
    }

    /**
     * `run_interactivity` names a trigger by id alone. An id the screen has never heard of must
     * resolve to nothing rather than to the wrong item.
     */
    @Test
    fun `an unknown on-demand id resolves to nothing`() {
        assertNull(items.firstOrNull { it.id == "not-a-real-id" })
        assertEquals("On Demand", items.single { it.onDemand }.name)
    }

    @Test
    fun `reads nested restriction groups`() {
        val group = named("Player Trigger | stop with s").restrictionGroups!!.single()

        assertEquals("AND", group.operator)
        val restriction = group.restrictions!!.single()
        assertEquals("date", restriction.type)
        assertEquals("is-after", restriction.operator)
        assertEquals(listOf("2026-10-01"), restriction.values)
    }

    // ------------------------------------------------------------------- gating

    @Test
    fun `always_play passes without evaluating anything`() {
        assertTrue(
            InteractivityMatcher.isAllowedNow(
                engine, named("Player trigger | Play campaign with key press a")
            )
        )
    }

    /**
     * `every-hour` carries no values. The time evaluator's "no values means deny" rule would
     * black-hole it, so a recurrence has to be recognised as scheduling rather than gating.
     */
    @Test
    fun `an every-hour recurrence does not block playback`() {
        assertTrue(InteractivityMatcher.isAllowedNow(engine, named("play webapp every hour")))
    }

    @Test
    fun `player_tag restriction follows the tags it is given`() {
        val item = named("On Demand")

        assertTrue(InteractivityMatcher.isAllowedNow(engine, item, listOf("test")))
        assertTrue(InteractivityMatcher.isAllowedNow(engine, item, listOf("lobby-test-01")))
        assertFalse(InteractivityMatcher.isAllowedNow(engine, item, listOf("lobby")))
    }

    // ------------------------------------------------------------ key matching

    @Test
    fun `key press matches the configured binding`() {
        assertEquals(
            "Player trigger | Play campaign with key press a",
            InteractivityMatcher.matchKeyPress(engine, items, "a").firstOrNull()?.name,
        )
    }

    @Test
    fun `key press matching is case and whitespace insensitive`() {
        assertNotNull(InteractivityMatcher.matchKeyPress(engine, items, " A ").firstOrNull())
    }

    @Test
    fun `an unbound key matches nothing`() {
        assertNull(InteractivityMatcher.matchKeyPress(engine, items, "z").firstOrNull())
    }

    /**
     * Two items bind `a`. A key must resolve to exactly one of them, deterministically, rather
     * than to whichever the iteration order happens to reach.
     */
    @Test
    fun `a key bound twice resolves to the first item whose gate passes`() {
        val boundToA = items.filter { it.keyPress.orEmpty().contains("a") }
        assertEquals(2, boundToA.size)
        assertEquals(boundToA.first().id, InteractivityMatcher.matchKeyPress(engine, items, "a").firstOrNull()?.id)
    }

    // ---------------------------------------------------------- touch matching

    @Test
    fun `an any_region control accepts a touch anywhere`() {
        assertEquals(
            "play webapp every hour",
            InteractivityMatcher.matchTouch(engine, items, 5f, 5f, screenWidth, screenHeight).firstOrNull()?.name,
        )
    }

    /**
     * The custom region is authored at 537,270 1048x387 against 1920x1080. On a 1280x720 panel it
     * must land at 358,180 698x258. The old code scaled against a hard-coded 1920x1080 reference,
     * so on any other panel size the hit box was in the wrong place.
     */
    @Test
    fun `a custom region scales to the real panel`() {
        // Geometry must not depend on the fixture's after-14:04 wall-clock restriction.
        val onlyCustom = listOf(
            named("Player Group Trigger | custom region play").copy(restrictionGroups = emptyList())
        )

        // Centre of the region: x = 0.2797 + 0.5458/2, y = 0.25 + 0.3583/2.
        val insideX = 0.5526f * screenWidth
        val insideY = 0.4292f * screenHeight
        assertNotNull(
            InteractivityMatcher.matchTouch(
                engine, onlyCustom, insideX, insideY, screenWidth, screenHeight
            ).firstOrNull()
        )

        // Top-left corner is outside the region at every panel size.
        assertNull(
            InteractivityMatcher.matchTouch(engine, onlyCustom, 2f, 2f, screenWidth, screenHeight).firstOrNull()
        )
        // Just left of the region's left edge (0.2797 * 1280 = 358).
        assertNull(
            InteractivityMatcher.matchTouch(
                engine, onlyCustom, 350f, insideY, screenWidth, screenHeight
            ).firstOrNull()
        )
        // Just above its top edge (0.25 * 720 = 180).
        assertNull(
            InteractivityMatcher.matchTouch(
                engine, onlyCustom, insideX, 170f, screenWidth, screenHeight
            ).firstOrNull()
        )
    }

    @Test
    fun `items without a touch region are never matched by touch`() {
        val keyOnly = items.filter { !it.touchRegion }
        assertTrue(keyOnly.isNotEmpty())
        assertNull(
            InteractivityMatcher.matchTouch(engine, keyOnly, 100f, 100f, screenWidth, screenHeight).firstOrNull()
        )
    }

    @Test
    fun `a zero-sized screen matches nothing rather than dividing by zero`() {
        assertNull(InteractivityMatcher.matchTouch(engine, items, 10f, 10f, 0, 0).firstOrNull())
    }

    // -------------------------------------------------------- scheduled sources

    @Test
    fun `finds the clock-driven activations`() {
        assertEquals(
            listOf("play webapp every hour" to "every-hour"),
            InteractivityMatcher.recurring(items).map { (item, op) -> item.name to op },
        )
        assertEquals(1, InteractivityMatcher.specificTimes(items).size)
        assertEquals(10, InteractivityMatcher.idleTimeoutSeconds(items))
        assertEquals("On Demand", InteractivityMatcher.onDemand(items).single().name)
    }

    // ----------------------------------------------------------------- mapping

    @Test
    fun `maps a trigger onto a renderable campaign`() {
        val item = named("Player trigger | Play campaign with key press a")
        val campaign = InteractivityCampaignMapper.toCampaign(item, item.triggers!!.first())

        assertNotNull(campaign)
        assertEquals(2, campaign!!.zones.size)
        assertTrue("gating is done once, upstream", campaign.campaign_schedule.always_play)

        // trigger.duration is 1 while the zones run 11s and 15s — the longest zone wins.
        assertEquals("15", campaign.campaign_settings.duration)

        // Declared 1920x1080, zones span 1280x720: scale against what was actually authored, or
        // the content renders into the top-left quadrant.
        assertEquals(1280, campaign.resolution.width)
        assertEquals(720, campaign.resolution.height)

        // trigger.volume fills in for media items whose settings omit one.
        assertTrue(campaign.zones.all { zone -> zone.mediaItems.all { it.settings?.volume == 100 } })
    }

    @Test
    fun `a stop trigger carries no content and maps to nothing`() {
        val item = named("Player Trigger | stop with s")
        assertNull(InteractivityCampaignMapper.toCampaign(item, item.triggers!!.first()))
    }

    @Test
    fun `full-frame content keeps its declared resolution`() {
        val item = named("play webapp every hour")
        val campaign = InteractivityCampaignMapper.toCampaign(item, item.triggers!!.first())!!

        assertEquals(1920, campaign.resolution.width)
        assertEquals(1080, campaign.resolution.height)
    }

    /**
     * A composition media item has no `mediaUrl`. Gson leaves the declared-non-null field null, so
     * anything that rebuilds the item strictly — `MediaItem.copy()` — throws on exactly the items
     * that need normalizing. Mapping must survive it.
     */
    @Test
    fun `maps composition content that carries no mediaUrl`() {
        val item = named("Player Group Trigger | comp play any region")
        val campaign = InteractivityCampaignMapper.toCampaign(item, item.triggers!!.first())

        assertNotNull(campaign)
        assertEquals("composition", campaign!!.zones.single().mediaItems.single().mediaType)
    }
}

class InteractivityPhase1Test {
    private fun item(id: String, propagate: Boolean = false, keys: List<String>? = null, api: List<String>? = null, pause: Boolean = false) =
        com.signagex.ai.domain.model.interactivity.Interactivity(
            id = id, name = id, propagate = propagate, keyPress = keys, localApi = api, pause = pause,
            schedule = com.signagex.ai.domain.model.interactivity.InteractivitySchedule(alwaysPlay = true),
        )

    @org.junit.Test
    fun `first match takes the event unless it propagates`() {
        val a = item("a", propagate = false); val b = item("b"); val c = item("c", propagate = true); val d = item("d")
        org.junit.Assert.assertEquals(listOf("a"), InteractivityMatcher.propagated(listOf(a, b)).map { it.id })
        org.junit.Assert.assertEquals(listOf("c", "d"), InteractivityMatcher.propagated(listOf(c, d, a)).map { it.id })
        org.junit.Assert.assertTrue(InteractivityMatcher.propagated(emptyList()).isEmpty())
    }

    @org.junit.Test
    fun `local api matches contains and regex, case-insensitively`() {
        org.junit.Assert.assertTrue(InteractivityMatcher.localApiMatches("brazil-goal", "BRAZIL-GOAL-2"))
        org.junit.Assert.assertTrue(InteractivityMatcher.localApiMatches("""^door-\d+$""", "door-12"))
        org.junit.Assert.assertFalse(InteractivityMatcher.localApiMatches("goal", "kickoff"))
        org.junit.Assert.assertFalse(InteractivityMatcher.localApiMatches(" ", "anything"))
        org.junit.Assert.assertFalse(InteractivityMatcher.localApiMatches("[", "x"))
    }

    @org.junit.Test
    fun `paused items are dropped when the payload is parsed`() {
        val json = """{"interactivity":[{"id":"on","key_press":["a"]},{"id":"off","pause":true,"key_press":["a"]}]}"""
        org.junit.Assert.assertEquals(listOf("on"), InteractivityMatcher.parse(json).map { it.id })
    }

    @org.junit.Test
    fun `local api routes`() {
        org.junit.Assert.assertEquals(202, LocalApiServer.route(null, "POST", "/trigger/brazil%20goal").first)
        org.junit.Assert.assertEquals("brazil goal", LocalApiServer.route(null, "GET", "/trigger/brazil%20goal").second.getString("value"))
        org.junit.Assert.assertEquals(400, LocalApiServer.route(null, "POST", "/trigger/").first)
        org.junit.Assert.assertEquals(202, LocalApiServer.route(null, "POST", "/campaign/current/stop").first)
        org.junit.Assert.assertEquals(404, LocalApiServer.route(null, "GET", "/nope").first)
        org.junit.Assert.assertEquals(405, LocalApiServer.route(null, "DELETE", "/trigger/x").first)
    }
}
