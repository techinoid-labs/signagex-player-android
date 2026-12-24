package com.signagex.ai.data.kiosk

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule content and ad proof of play both use: anything shown while a kiosk covered the
 * screen, even for part of its run, was not seen and is not reported. Each test uses its own
 * time range, because the coverage record is shared by the whole app.
 */
class KioskCoverageTest {

    @After
    fun closeKiosk() {
        KioskCoverage.set(false, 9_000_000_000_000L)
    }

    @Test
    fun onlyPlaysThatOverlapAKioskAreCovered() {
        val base = 1_000_000_000_000L
        KioskCoverage.set(true, base + 100_000)
        KioskCoverage.set(false, base + 200_000)

        assertFalse("ended before the kiosk opened", KioskCoverage.coveredDuring(base + 50_000, base + 90_000))
        assertTrue("the kiosk opened during it", KioskCoverage.coveredDuring(base + 90_000, base + 110_000))
        assertTrue("shown while the kiosk was open", KioskCoverage.coveredDuring(base + 150_000, base + 160_000))
        assertTrue("started under the kiosk", KioskCoverage.coveredDuring(base + 190_000, base + 230_000))
        assertFalse("started after the kiosk closed", KioskCoverage.coveredDuring(base + 200_000, base + 250_000))
    }

    @Test
    fun aKioskStillOpenCoversEverythingFromWhenItOpened() {
        val base = 2_000_000_000_000L
        KioskCoverage.set(true, base + 100_000)

        assertTrue(KioskCoverage.covering)
        assertTrue(KioskCoverage.coveredDuring(base + 500_000, base + 600_000))
        assertFalse(KioskCoverage.coveredDuring(base + 10_000, base + 90_000))
    }
}
