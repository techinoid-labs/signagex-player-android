package com.signagex.ai.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScreenHandoverTest {

    /** A manual clock: tasks run when [advance] passes their time. */
    private class FakeScheduler : ScreenHandover.Scheduler {
        private class Task(val at: Long, val run: () -> Unit) { var cancelled = false }
        private val tasks = mutableListOf<Task>()
        var now = 0L
            private set

        override fun schedule(delayMs: Long, task: () -> Unit): ScreenHandover.Cancellable {
            val t = Task(now + delayMs, task)
            tasks += t
            return ScreenHandover.Cancellable { t.cancelled = true }
        }

        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                now = next.at
                next.run()
            }
            now = until
        }

        val live: Int get() = tasks.count { !it.cancelled }
    }

    private lateinit var clock: FakeScheduler
    private lateinit var handover: ScreenHandover
    private val releases = mutableListOf<Pair<Long, ScreenHandover.Reason>>()

    @Before
    fun setUp() {
        clock = FakeScheduler()
        handover = ScreenHandover(clock)
        handover.onRelease = { releases += clock.now to it }
    }

    @Test
    fun `nothing waits - the picture goes after the settle time`() {
        handover.hold()
        assertTrue(handover.holding)
        clock.advance(499)
        assertTrue(handover.holding)
        clock.advance(1)
        assertFalse(handover.holding)
        assertEquals(listOf(500L to ScreenHandover.Reason.READY), releases)
    }

    @Test
    fun `a web page keeps the picture until it has painted`() {
        handover.hold()
        clock.advance(100)
        val page = handover.waitFor()
        clock.advance(1_500) // past the settle time, page still loading
        assertTrue(handover.holding)
        handover.done(page)
        assertFalse(handover.holding)
        assertEquals(listOf(1_600L to ScreenHandover.Reason.READY), releases)
    }

    @Test
    fun `a page that paints before the settle time waits for it`() {
        handover.hold()
        val page = handover.waitFor()
        clock.advance(200)
        handover.done(page)
        assertTrue(handover.holding) // another zone may still start its page
        clock.advance(300)
        assertFalse(handover.holding)
        assertEquals(ScreenHandover.Reason.READY, releases.single().second)
    }

    @Test
    fun `every page started during the hold is waited for`() {
        handover.hold()
        val a = handover.waitFor()
        val b = handover.waitFor()
        clock.advance(600)
        handover.done(a)
        assertTrue(handover.holding)
        assertEquals(1, handover.pendingCount)
        handover.done(b)
        assertFalse(handover.holding)
    }

    @Test
    fun `never holds longer than six seconds`() {
        handover.hold()
        handover.waitFor() // a page that never finishes
        clock.advance(5_999)
        assertTrue(handover.holding)
        clock.advance(1)
        assertFalse(handover.holding)
        assertEquals(listOf(6_000L to ScreenHandover.Reason.TIMEOUT), releases)
        assertEquals(0, clock.live) // no timer left behind
    }

    @Test
    fun `a second publish during the hold keeps the first deadline`() {
        handover.hold()
        val old = handover.waitFor()
        clock.advance(4_000)
        handover.hold() // the next publish replaced the half-loaded layout
        val page = handover.waitFor()
        handover.done(old) // the replaced layout's page going away does not count
        assertEquals(1, handover.pendingCount)
        clock.advance(1_999)
        assertTrue(handover.holding)
        clock.advance(1)
        assertFalse(handover.holding)
        assertEquals(ScreenHandover.Reason.TIMEOUT, releases.single().second)
        handover.done(page) // late: ignored
        assertEquals(1, releases.size)
    }

    @Test
    fun `release lets the picture go at once and only once`() {
        handover.hold()
        val page = handover.waitFor()
        handover.release()
        handover.release()
        handover.done(page)
        clock.advance(10_000)
        assertEquals(listOf(0L to ScreenHandover.Reason.RELEASED), releases)
        assertEquals(0, clock.live)
    }

    @Test
    fun `content started while nothing is held reports nothing`() {
        assertNull(handover.waitFor())
        handover.done(null)
        handover.release()
        assertTrue(releases.isEmpty())
    }

    @Test
    fun `a page from an earlier hold cannot end a new one`() {
        handover.hold()
        val stale = handover.waitFor()
        handover.release()
        handover.hold()
        val fresh = handover.waitFor()
        clock.advance(600)
        handover.done(stale)
        assertTrue(handover.holding)
        handover.done(fresh)
        assertFalse(handover.holding)
    }
}
