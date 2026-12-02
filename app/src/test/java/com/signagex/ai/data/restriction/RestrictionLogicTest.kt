package com.signagex.ai.data.restriction

import com.signagex.ai.domain.model.campaign.Restriction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P27: campaign and item rules honour logic_operator OR (AND binds tighter) and NOT. */
class RestrictionLogicTest {

    private fun tag(value: String, logic: String? = null, operator: String = "is") =
        Restriction(type = "player_tag", operator = operator, values = listOf(value), logic_operator = logic)

    private val engine = RestrictionEngine().apply {
        mergePlayerIdentity(tags = listOf("lobby"), name = "Screen 1", os = "android")
    }

    private fun plays(vararg rules: Restriction) = engine.isMediaScheduled(false, rules.toList())

    @Test
    fun `groups split at OR and keep AND runs together`() {
        val a = tag("a"); val b = tag("b"); val c = tag("c", logic = "OR"); val d = tag("d", logic = "AND")
        assertEquals(listOf(listOf(a, b), listOf(c, d)), RestrictionLogic.groups(listOf(a, b, c, d)))
        // The first rule's own operator is ignored: nothing precedes it.
        val first = tag("a", logic = "OR")
        assertEquals(listOf(listOf(first, b)), RestrictionLogic.groups(listOf(first, b)))
        assertTrue(RestrictionLogic.groups(emptyList()).isEmpty())
    }

    @Test
    fun `AND still needs every rule`() {
        assertTrue(plays(tag("lobby"), tag("lobby", logic = "AND")))
        assertFalse(plays(tag("lobby"), tag("kitchen")))
    }

    @Test
    fun `OR plays when either side passes`() {
        assertTrue(plays(tag("kitchen"), tag("lobby", logic = "OR")))
        assertTrue(plays(tag("lobby"), tag("kitchen", logic = "or")))
        assertFalse(plays(tag("kitchen"), tag("garage", logic = "OR")))
    }

    @Test
    fun `AND binds tighter than OR`() {
        // (kitchen AND lobby) OR lobby -> second group passes
        assertTrue(plays(tag("kitchen"), tag("lobby"), tag("lobby", logic = "OR")))
        // lobby OR (kitchen AND lobby) -> first group passes
        assertTrue(plays(tag("lobby"), tag("kitchen", logic = "OR"), tag("lobby")))
        // (lobby AND kitchen) OR (garage AND lobby) -> neither
        assertFalse(plays(tag("lobby"), tag("kitchen"), tag("garage", logic = "OR"), tag("lobby")))
    }

    @Test
    fun `NOT negates its rule and joins with AND`() {
        assertFalse(plays(tag("lobby", logic = "NOT")))
        assertTrue(plays(tag("kitchen", logic = "NOT")))
        assertFalse(plays(tag("lobby"), tag("lobby", logic = "NOT")))
        // A NOT rule inside the OR's group.
        assertTrue(plays(tag("garage"), tag("lobby", logic = "OR"), tag("kitchen", logic = "NOT")))
    }

    @Test
    fun `campaign schedules use the same logic`() {
        val schedule = com.signagex.ai.domain.model.campaign.CampaignSchedule(
            always_play = false,
            period = null,
            restrictions = listOf(tag("kitchen"), tag("lobby", logic = "OR")),
        )
        assertTrue(engine.isCampaignScheduled(schedule, null))
    }
}
