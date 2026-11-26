package com.signagex.ai.data.webapp

import com.signagex.ai.data.webapp.WebStallPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as the Linux player's test/web_stall_policy_test.dart. */
class WebStallPolicyTest {

    private val start = 1_795_000_000_000L
    private fun at(seconds: Int) = start + seconds * 1000L

    @Test
    fun `a page whose frames keep counting is never touched, even if it looks still`() {
        val policy = WebStallPolicy()
        for (i in 0 until 200) {
            assertEquals(Action.NONE, policy.sample(now = at(i * 10), frames = "${i * 60}"))
        }
    }

    @Test
    fun `a hidden page may stop drawing`() {
        val policy = WebStallPolicy()
        for (i in 0 until 20) {
            assertEquals(Action.NONE, policy.sample(now = at(i * 10), frames = "5", visible = false))
        }
    }

    @Test
    fun `frames that stop counting get a reload after the deadline, then a restart`() {
        val policy = WebStallPolicy()
        assertEquals(Action.NONE, policy.sample(now = at(0), frames = "100"))
        assertEquals(Action.NONE, policy.sample(now = at(30), frames = "100"))
        assertEquals(Action.RELOAD, policy.sample(now = at(45), frames = "100"))
        assertTrue(policy.recovering)
        assertEquals(Action.NONE, policy.sample(now = at(60), frames = "100"))
        assertEquals(Action.RESTART_PLAYER, policy.sample(now = at(90), frames = "100"))
    }

    @Test
    fun `a page that stops answering counts as frozen`() {
        val policy = WebStallPolicy()
        assertEquals(Action.NONE, policy.sample(now = at(0), frames = "1"))
        assertEquals(Action.NONE, policy.sample(now = at(20), frames = null))
        assertEquals(Action.RELOAD, policy.sample(now = at(45), frames = null))
    }

    @Test
    fun `a reload that works clears recovery, and a much later freeze reloads again`() {
        val policy = WebStallPolicy()
        policy.sample(now = at(0), frames = "1")
        assertEquals(Action.RELOAD, policy.sample(now = at(45), frames = "1"))
        assertEquals(Action.NONE, policy.sample(now = at(55), frames = "2"))
        assertFalse(policy.recovering)
        policy.sample(now = at(1200), frames = "9")
        assertEquals(Action.RELOAD, policy.sample(now = at(1245), frames = "9"))
    }

    @Test
    fun `a restart that did not help leads to one reboot, then only reloads`() {
        val policy = WebStallPolicy()
        val restarted = at(-300)
        policy.sample(now = at(0), frames = "1")
        assertEquals(Action.RELOAD, policy.sample(now = at(45), frames = "1", lastRestart = restarted))
        assertEquals(Action.REBOOT, policy.sample(now = at(90), frames = "1", lastRestart = restarted))

        val again = WebStallPolicy()
        val rebooted = at(-600)
        again.sample(now = at(0), frames = "1")
        assertEquals(Action.RELOAD, again.sample(now = at(45), frames = "1", lastRestart = restarted, lastReboot = rebooted))
        assertEquals(Action.RELOAD, again.sample(now = at(90), frames = "1", lastRestart = restarted, lastReboot = rebooted))
    }

    @Test
    fun `a new page gets a fresh deadline`() {
        val policy = WebStallPolicy()
        policy.sample(now = at(0), frames = "1")
        policy.reset(at(40))
        assertEquals(Action.NONE, policy.sample(now = at(50), frames = "1"))
        assertEquals(Action.NONE, policy.sample(now = at(80), frames = "1"))
        assertEquals(Action.RELOAD, policy.sample(now = at(95), frames = "1"))
    }
}
