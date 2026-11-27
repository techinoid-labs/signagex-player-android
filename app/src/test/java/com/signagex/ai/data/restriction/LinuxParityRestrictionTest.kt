package com.signagex.ai.data.restriction

import com.signagex.ai.domain.model.campaign.Restriction
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Restriction behaviour aligned with the Linux player (2026-11-25 parity audit): location
 * rules, backend "don't play when" (NOT) rules, rules saved without a value, and an item with
 * always_play=false but no rules.
 */
class LinuxParityRestrictionTest {

    private val engine = RestrictionEngine()

    private fun rule(type: String, operator: String, vararg values: String, logic: String? = null) =
        Restriction(type = type, operator = operator, values = values.toList(), logic_operator = logic)

    private fun passes(r: Restriction) = engine.evaluateRestriction(r, null)

    @After
    fun tearDown() {
        RestrictionEngine.locationSource = null
        RestrictionEngine.attributeSource = null
    }

    @Test
    fun `location name matches ignoring case and spaces`() {
        engine.mergePlayerIdentity(tags = null, name = null, os = null, locationName = "Main Lobby")
        assertTrue(passes(rule("location", "is-inside", " main lobby ")))
        assertFalse(passes(rule("location", "is-inside", "Car Park")))
        assertTrue(passes(rule("location", "is-not-inside", "Car Park")))
        assertFalse(passes(rule("location", "is-not-inside-any", "Car Park", "Main Lobby")))
        assertTrue(passes(rule("location", "is-inside-any", "Car Park", "Main Lobby")))
    }

    @Test
    fun `location without a name on the screen does not block`() {
        assertTrue(passes(rule("location", "is-inside", "Main Lobby")))
    }

    @Test
    fun `coordinate location uses distance and radius`() {
        // About 1.1 km north of the target.
        RestrictionEngine.locationSource = { 51.5172 to -0.1276 }
        assertFalse(passes(rule("location", "is-inside", "51.5072", "-0.1276")))
        assertTrue(passes(rule("location", "is-inside", "51.5072", "-0.1276", "2000")))
        assertTrue(passes(rule("location", "is-not-inside", "51.5072", "-0.1276")))
    }

    @Test
    fun `coordinate location without coordinates does not block`() {
        RestrictionEngine.locationSource = { null }
        assertTrue(passes(rule("location", "is-inside", "51.5072", "-0.1276")))
    }

    @Test
    fun `NOT from the backend negates the rule`() {
        RestrictionEngine.attributeSource = { mapOf("promo_mode" to "on") }
        assertTrue(passes(rule("player_attribute", "is", "promo_mode", "on")))
        assertFalse(passes(rule("player_attribute", "is", "promo_mode", "on", logic = "NOT")))
        assertTrue(passes(rule("player_attribute", "is", "promo_mode", "off", logic = "not")))
    }

    @Test
    fun `text rules saved without a value restrict nothing`() {
        engine.mergePlayerIdentity(tags = listOf("Lobby"), name = "Screen 1", os = "Android")
        assertTrue(passes(rule("player_tag", "is")))
        assertTrue(passes(rule("player_name", "contains")))
        assertTrue(passes(rule("player_os", "is-not")))
        // empty / not-empty never take a value.
        assertFalse(passes(rule("player_tag", "empty")))
        assertTrue(passes(rule("player_tag", "not-empty")))
    }

    @Test
    fun `no rules and always_play false plays`() {
        assertTrue(engine.isMediaScheduled(alwaysPlay = false, restrictions = emptyList()))
        assertTrue(engine.isMediaScheduled(alwaysPlay = false, restrictions = null))
    }

    @Test
    fun `an empty tag list from the CMS clears the screen's tags`() {
        engine.mergePlayerIdentity(tags = listOf("Lobby"), name = null, os = null)
        assertTrue(passes(rule("player_tag", "is", "lobby")))
        engine.mergePlayerIdentity(tags = emptyList(), name = null, os = null)
        assertFalse(passes(rule("player_tag", "is", "lobby")))
        // Not sent at all keeps what is known.
        engine.mergePlayerIdentity(tags = listOf("Lobby"), name = null, os = null)
        engine.mergePlayerIdentity(tags = null, name = null, os = null)
        assertTrue(passes(rule("player_tag", "is", "lobby")))
    }
}
