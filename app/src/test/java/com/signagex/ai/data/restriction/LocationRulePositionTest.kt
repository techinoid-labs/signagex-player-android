package com.signagex.ai.data.restriction

import com.signagex.ai.domain.ManualLocation
import com.signagex.ai.domain.model.campaign.Restriction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** S01: a place picked in Player Configuration → Location overrides the device's own for location rules. */
class LocationRulePositionTest {

    private val device = 10.0 to 20.0

    @After
    fun tearDown() {
        RestrictionEngine.locationSource = null
    }

    @Test
    fun `picked coordinates win over the device fix`() {
        assertEquals(51.5 to -0.12, LocationRulePosition.coordinates(ManualLocation("Lobby", 51.5, -0.12)) { device })
    }

    @Test
    fun `nothing picked uses the device`() {
        assertEquals(device, LocationRulePosition.coordinates(null) { device })
        assertEquals(device, LocationRulePosition.coordinates(ManualLocation(name = "Lobby")) { device })
    }

    @Test
    fun `unusable picked coordinates are ignored`() {
        assertNull(LocationRulePosition.manualCoordinates(ManualLocation(latitude = 0.0, longitude = 0.0)))
        assertNull(LocationRulePosition.manualCoordinates(ManualLocation(latitude = 95.0, longitude = 1.0)))
        assertNull(LocationRulePosition.manualCoordinates(ManualLocation(latitude = Double.NaN, longitude = 1.0)))
        assertNull(LocationRulePosition.manualCoordinates(ManualLocation(latitude = 5.0)))
    }

    @Test
    fun `picked name wins over the CMS location name`() {
        assertEquals("Lobby", LocationRulePosition.name(ManualLocation(name = " Lobby "), "HQ"))
        assertEquals("HQ", LocationRulePosition.name(ManualLocation(name = " "), "HQ"))
        assertEquals("HQ", LocationRulePosition.name(null, "HQ"))
    }

    @Test
    fun `a location rule follows the picked place`() {
        val picked = ManualLocation("Lobby", 51.5072, -0.1276)
        // The device is far away; the rule must read the picked place.
        RestrictionEngine.locationSource = { LocationRulePosition.coordinates(picked) { 40.0 to -74.0 } }
        val rule = Restriction(type = "location", operator = "is-inside", values = listOf("51.5072", "-0.1276", "1000"))
        assertTrue(RestrictionEngine().evaluateRestriction(rule, null))
        RestrictionEngine.locationSource = { LocationRulePosition.coordinates(null) { 40.0 to -74.0 } }
        assertFalse(RestrictionEngine().evaluateRestriction(rule, null))
    }
}
