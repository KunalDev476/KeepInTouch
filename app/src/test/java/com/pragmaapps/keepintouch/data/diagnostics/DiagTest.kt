package com.pragmaapps.keepintouch.data.diagnostics

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared by tests that need to see what was recorded. */
class RecordingSink : DiagSink {
    data class Entry(val stage: DiagStage, val event: DiagEvent, val correlationId: String, val details: String)
    val entries = mutableListOf<Entry>()
    override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) {
        entries += Entry(stage, event, correlationId, details)
    }
    fun events() = entries.map { it.event }
}

class DiagTest {
    @After fun reset() { Diag.sink = object : DiagSink { override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) = Unit } }

    @Test
    fun `strings are replaced so names numbers and text cannot get through`() {
        val sink = RecordingSink().also { Diag.sink = it }
        Diag.log(DiagStage.TEST, DiagEvent.TEST_EVENT, "c1", "name" to "Alice", "number" to "+15551234567", "n" to 3, "ok" to true, "kind" to DiagStage.TRACKER)
        val details = sink.entries.single().details
        assertEquals("name=?,number=?,n=3,ok=true,kind=tracker", details)
        assertFalse("Alice" in details)
        assertFalse("555" in details)
    }

    @Test
    fun `a failing sink never throws into the caller`() {
        Diag.sink = object : DiagSink { override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) = throw IllegalStateException("boom") }
        Diag.log(DiagStage.TEST, DiagEvent.TEST_EVENT) // must not throw
    }

    @Test
    fun `correlation ids are random 8 hex characters`() {
        val ids = (1..50).map { Diag.newId() }
        assertTrue(ids.all { it.length == 8 && it.all { c -> c in "0123456789abcdef" } })
        assertTrue(ids.toSet().size > 45)
    }
}

class FailureRateLimiterTest {
    @Test
    fun `first is allowed repeats are held and counted then it surfaces again`() {
        var now = 0L
        val limiter = FailureRateLimiter(1000, { now })
        assertEquals(FailureRateLimiter.Decision(true, 0), limiter.check("a"))
        assertEquals(FailureRateLimiter.Decision(false, 1), limiter.check("a"))
        assertEquals(FailureRateLimiter.Decision(false, 2), limiter.check("a"))
        now = 1000
        assertEquals("a recurring failure must surface again and carry the held-back count", FailureRateLimiter.Decision(true, 2), limiter.check("a"))
        assertEquals(FailureRateLimiter.Decision(false, 1), limiter.check("a"))
    }

    @Test
    fun `keys are independent`() {
        val limiter = FailureRateLimiter(1000, { 0L })
        assertTrue(limiter.check("a").allowed)
        assertTrue(limiter.check("b").allowed)
        assertFalse(limiter.check("a").allowed)
    }
}
