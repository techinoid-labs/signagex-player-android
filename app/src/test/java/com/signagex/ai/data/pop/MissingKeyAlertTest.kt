package com.signagex.ai.data.pop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingKeyAlertTest {
    private val hour = 60 * 60_000L

    @Test
    fun `warns on first detection, then once a day while the key stays missing`() {
        val alert = MissingKeyAlert()
        assertTrue(alert.shouldWarn(0))
        assertFalse(alert.shouldWarn(hour))
        assertFalse(alert.shouldWarn(23 * hour))
        assertTrue(alert.shouldWarn(24 * hour))
        assertFalse(alert.shouldWarn(25 * hour))
    }

    @Test
    fun `announces recovery only after a warning`() {
        val alert = MissingKeyAlert()
        assertFalse("a normal first key is not a recovery", alert.onKeyObtained())
        alert.shouldWarn(0)
        assertTrue(alert.onKeyObtained())
        assertFalse(alert.onKeyObtained())
    }

    @Test
    fun `a new loss after recovery warns straight away`() {
        val alert = MissingKeyAlert()
        alert.shouldWarn(0)
        alert.onKeyObtained()
        assertTrue(alert.shouldWarn(hour))
    }

    @Test
    fun `a clock set backwards does not silence the warning`() {
        val alert = MissingKeyAlert()
        alert.shouldWarn(10 * hour)
        assertTrue(alert.shouldWarn(2 * hour))
    }

    @Test
    fun `a warning remembered across an app restart keeps the daily limit and the recovery line`() {
        val restarted = MissingKeyAlert(initialLastWarnedAtMs = 0)
        assertFalse(restarted.shouldWarn(2 * hour))
        assertTrue(restarted.onKeyObtained())
    }
}
