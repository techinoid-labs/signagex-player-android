package com.signagex.ai.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The backend adds stop reasons without a coordinated player release, so the only property
 * that really has to hold is that [StopReason.from] always returns something renderable. These
 * cover the five values it ships with plus every way an unexpected one can arrive.
 */
class StopReasonTest {

    @Test
    fun `maps every documented wire value`() {
        assertEquals(StopReason.LICENCE_REMOVED, StopReason.from("licence_removed"))
        assertEquals(StopReason.ORG_EXPIRED, StopReason.from("org_expired"))
        assertEquals(StopReason.DEMO_EXPIRED, StopReason.from("demo_expired"))
        assertEquals(StopReason.ORG_INACTIVE, StopReason.from("org_inactive"))
        assertEquals(StopReason.ORG_SUSPENDED, StopReason.from("org_suspended"))
    }

    @Test
    fun `an absent or blank reason is a generic stop, not a crash`() {
        assertEquals(StopReason.UNKNOWN, StopReason.from(null))
        assertEquals(StopReason.UNKNOWN, StopReason.from(""))
        assertEquals(StopReason.UNKNOWN, StopReason.from("   "))
    }

    @Test
    fun `a reason added after this build falls back to the generic stop`() {
        assertEquals(StopReason.UNKNOWN, StopReason.from("some_future_reason"))
        assertEquals(StopReason.UNKNOWN, StopReason.from("UNKNOWN"))
    }

    @Test
    fun `casing and surrounding whitespace do not change the outcome`() {
        assertEquals(StopReason.LICENCE_REMOVED, StopReason.from("LICENCE_REMOVED"))
        assertEquals(StopReason.ORG_EXPIRED, StopReason.from("  Org_Expired  "))
    }

    @Test
    fun `demo_expired and org_inactive stay distinct`() {
        // An ended trial suspends the account, so these are the same state server-side. They
        // are reported separately because the message differs in a way that matters at the
        // screen: a trial can be fixed by the account owner, a suspension needs support.
        assertNotEquals(StopReason.from("demo_expired"), StopReason.from("org_inactive"))
        assertNotEquals(
            StopReason.from("demo_expired").messageRes,
            StopReason.from("org_inactive").messageRes,
        )
    }

    @Test
    fun `every reason has its own title and message`() {
        val titles = StopReason.entries.map { it.titleRes }
        val messages = StopReason.entries.map { it.messageRes }
        assertEquals(titles.size, titles.toSet().size)
        assertEquals(messages.size, messages.toSet().size)
    }
}
