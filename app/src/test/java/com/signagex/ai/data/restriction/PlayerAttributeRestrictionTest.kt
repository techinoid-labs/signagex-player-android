package com.signagex.ai.data.restriction

import com.signagex.ai.domain.model.campaign.Restriction
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `player_attribute` restrictions (backend PLAYER_PLUGIN_CONTRACT §4): values[0] is the key. */
class PlayerAttributeRestrictionTest {

    private val engine = RestrictionEngine()

    private fun rule(operator: String, vararg values: String) =
        Restriction(type = "player_attribute", operator = operator, values = values.toList())

    private fun with(attrs: Map<String, Any>) {
        RestrictionEngine.attributeSource = { attrs }
    }

    private fun passes(r: Restriction) = engine.evaluateRestriction(r, null)

    @After
    fun tearDown() {
        RestrictionEngine.attributeSource = null
    }

    @Test
    fun `numbers compare numerically`() {
        with(mapOf("temperature" to 24.7))
        assertFalse(passes(rule("greater-than", "temperature", "25")))
        assertTrue(passes(rule("less-than", "temperature", "25")))
        assertTrue(passes(rule("is-between", "temperature", "20", "25")))
        assertTrue(passes(rule("is", "temperature", "24.70")))
        with(mapOf("temperature" to 30))
        assertTrue(passes(rule("greater-than", "temperature", "25")))
    }

    @Test
    fun `text is exact and case-sensitive`() {
        with(mapOf("weather_condition" to "rain"))
        assertTrue(passes(rule("is", "weather_condition", "rain")))
        assertFalse(passes(rule("is", "weather_condition", "Rain")))
        assertTrue(passes(rule("is-not", "weather_condition", "snow")))
        assertTrue(passes(rule("contains", "weather_condition", "ai")))
    }

    @Test
    fun `without a value only empty matches`() {
        with(emptyMap())
        assertTrue(passes(rule("empty", "promo_mode")))
        assertFalse(passes(rule("not-empty", "promo_mode")))
        assertFalse(passes(rule("is", "promo_mode", "true")))
        assertFalse(passes(rule("is-not", "promo_mode", "true")))
        assertFalse(passes(rule("greater-than", "promo_mode", "1")))
    }

    @Test
    fun `booleans compare as text`() {
        with(mapOf("promo_mode" to true))
        assertTrue(passes(rule("is", "promo_mode", "true")))
        assertTrue(passes(rule("not-empty", "promo_mode")))
    }
}
