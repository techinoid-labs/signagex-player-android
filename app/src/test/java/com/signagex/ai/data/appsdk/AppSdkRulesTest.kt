package com.signagex.ai.data.appsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSdkRulesTest {

    @Test
    fun `attribute keys follow the documented pattern`() {
        assertTrue(AppSdkRules.isValidAttributeKey("stop_id"))
        assertTrue(AppSdkRules.isValidAttributeKey("a"))
        assertTrue(AppSdkRules.isValidAttributeKey("a" + "b".repeat(63)))
        assertFalse(AppSdkRules.isValidAttributeKey("a" + "b".repeat(64)))
        assertFalse(AppSdkRules.isValidAttributeKey("Stop_id"))
        assertFalse(AppSdkRules.isValidAttributeKey("1stop"))
        assertFalse(AppSdkRules.isValidAttributeKey("_stop"))
        assertFalse(AppSdkRules.isValidAttributeKey("stop-id"))
        assertFalse(AppSdkRules.isValidAttributeKey(""))
    }

    @Test
    fun `scalar attribute values are kept, numbers widened`() {
        assertEquals("4521", AppSdkRules.normalizeAttributeValue("4521"))
        assertEquals(true, AppSdkRules.normalizeAttributeValue(true))
        assertEquals(21L, AppSdkRules.normalizeAttributeValue(21))
        assertEquals(21.5, AppSdkRules.normalizeAttributeValue(21.5))
    }

    @Test
    fun `out of range attribute values are dropped`() {
        assertNull(AppSdkRules.normalizeAttributeValue("x".repeat(501)))
        assertNull(AppSdkRules.normalizeAttributeValue(Double.NaN))
        assertNull(AppSdkRules.normalizeAttributeValue(Double.POSITIVE_INFINITY))
        assertNull(AppSdkRules.normalizeAttributeValue(null))
        assertNull(AppSdkRules.normalizeAttributeValue(mapOf("a" to 1)))
    }

    @Test
    fun `arrays must be all strings or all numbers`() {
        assertEquals(listOf("a", "b"), AppSdkRules.normalizeAttributeValue(listOf("a", "b")))
        assertEquals(listOf(1L, 2.5), AppSdkRules.normalizeAttributeValue(listOf(1, 2.5)))
        assertEquals(emptyList<Any>(), AppSdkRules.normalizeAttributeValue(emptyList<Any>()))
        assertNull(AppSdkRules.normalizeAttributeValue(listOf("a", 1)))
        assertNull(AppSdkRules.normalizeAttributeValue(listOf(true)))
        assertNull(AppSdkRules.normalizeAttributeValue(listOf("x".repeat(501))))
    }

    @Test
    fun `event fields follow the app_event contract`() {
        assertTrue(AppSdkRules.isValidEventLevel("error"))
        assertFalse(AppSdkRules.isValidEventLevel("ERROR"))
        assertTrue(AppSdkRules.isValidEventCode("connection-status"))
        assertTrue(AppSdkRules.isValidEventCode("_x"))
        assertFalse(AppSdkRules.isValidEventCode("-x"))
        assertFalse(AppSdkRules.isValidEventCode(""))
        assertFalse(AppSdkRules.isValidEventCode("a".repeat(129)))
        assertTrue(AppSdkRules.isValidEventMessage("m".repeat(1024)))
        assertFalse(AppSdkRules.isValidEventMessage("m".repeat(1025)))
        assertTrue(AppSdkRules.isValidEventExtra(null))
        assertFalse(AppSdkRules.isValidEventExtra("x".repeat(16 * 1024 + 1)))
        // Counted in characters like the SDK: 16384 multi-byte characters still pass.
        assertTrue(AppSdkRules.isValidEventExtra("é".repeat(16 * 1024)))
    }

    @Test
    fun `limiter allows the limit per window and recovers after it`() {
        var now = 0L
        val limiter = SlidingWindowLimiter(limit = 3, windowMs = 1_000, clock = { now })
        repeat(3) { assertTrue(limiter.tryAcquire()) }
        assertFalse(limiter.tryAcquire())
        now = 999
        assertFalse(limiter.tryAcquire())
        now = 1_000
        assertTrue(limiter.tryAcquire())
    }
}
