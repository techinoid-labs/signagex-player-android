package com.signagex.ai.data.pop

import org.junit.Assert.assertEquals
import org.junit.Test

class PopDeliveryPolicyTest {
    private val ids = listOf("a", "b", "c")

    @Test
    fun backoffDoublesFrom30SecondsUpTo15Minutes() {
        assertEquals(0L, PopDeliveryPolicy.backoffMs(0))
        assertEquals(30_000L, PopDeliveryPolicy.backoffMs(1))
        assertEquals(60_000L, PopDeliveryPolicy.backoffMs(2))
        assertEquals(120_000L, PopDeliveryPolicy.backoffMs(3))
        assertEquals(480_000L, PopDeliveryPolicy.backoffMs(5))
        assertEquals(900_000L, PopDeliveryPolicy.backoffMs(6))
        assertEquals(900_000L, PopDeliveryPolicy.backoffMs(100))
    }

    @Test
    fun created201RemovesEverything() {
        assertEquals(
            PopRestOutcome.Processed(ids.toSet(), emptySet()),
            PopDeliveryPolicy.classify(201, """{"success":true}""", ids),
        )
    }

    @Test
    fun created201KeepsOnlyEntriesWithTemporaryErrors() {
        val body = """{"success":true,"results":[
            {"recorded":1},
            {"error":"Content not found for id x"},
            {"error":"write conflict"}]}"""
        assertEquals(
            PopRestOutcome.Processed(setOf("a", "b"), setOf("c")),
            PopDeliveryPolicy.classify(201, body, ids),
        )
    }

    @Test
    fun badRequestWithoutResultsIsDropped() {
        assertEquals(
            PopRestOutcome.Drop,
            PopDeliveryPolicy.classify(400, """{"message":["property x should not exist"]}""", ids),
        )
        assertEquals(PopRestOutcome.Drop, PopDeliveryPolicy.classify(400, null, ids))
    }

    @Test
    fun badRequestWithResultsIsHandledPerEntry() {
        val body = """{"success":false,"results":[
            {"error":"content_id is required"},{"error":"Content not found for id y"},{"error":"timeout"}]}"""
        assertEquals(
            PopRestOutcome.Processed(setOf("a", "b"), setOf("c")),
            PopDeliveryPolicy.classify(400, body, ids),
        )
    }

    @Test
    fun unauthorizedAndServerErrorsKeepTheEntries() {
        assertEquals(PopRestOutcome.Unauthorized, PopDeliveryPolicy.classify(401, """{"code":"bad_signature"}""", ids))
        assertEquals(PopRestOutcome.Retry, PopDeliveryPolicy.classify(500, null, ids))
        assertEquals(PopRestOutcome.Retry, PopDeliveryPolicy.classify(503, "<html>", ids))
        assertEquals(PopRestOutcome.Retry, PopDeliveryPolicy.classify(429, null, ids))
        assertEquals(PopRestOutcome.Retry, PopDeliveryPolicy.classify(null, null, ids))
    }
}
