package com.signagex.ai.playlist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CampaignCyclerTest {
    @Test
    fun `missing saved playlist is not consumed or parsed as JSON`() {
        val cycler = CampaignCycler()
        for (input in listOf("", " ", "\n\t")) {
            assertFalse(cycler.parse(input))
            assertTrue(cycler.getCampaignList().isEmpty())
        }
    }
}
