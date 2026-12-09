package com.signagex.ai.data.state

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C11: the position goes out as player_state only when it changes and only while connected. */
class PositionReportTest {

    private fun state(lat: Any?, lng: Any?) = JSONObject().put("action", "player_state")
        .put("latitude", lat ?: JSONObject.NULL).put("longitude", lng ?: JSONObject.NULL)

    @Test
    fun `reads usable coordinates only`() {
        assertEquals(31.5 to 74.3, PositionReport.position(state(31.5, 74.3)))
        assertNull(PositionReport.position(state(null, null)))
        assertNull(PositionReport.position(state(0.0, 0.0)))
        assertNull(PositionReport.position(state(91.0, 10.0)))
    }

    @Test
    fun `reported when it changes while connected`() {
        val here = 31.5 to 74.3
        assertTrue(PositionReport.shouldReport(connected = true, current = here, lastReported = null))
        assertFalse("unchanged", PositionReport.shouldReport(true, here, here))
        assertTrue("moved", PositionReport.shouldReport(true, 31.6 to 74.3, here))
        assertFalse("offline: kept for when connected", PositionReport.shouldReport(false, here, null))
        assertFalse("nothing to report", PositionReport.shouldReport(true, null, here))
    }
}
