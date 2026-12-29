package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PullContinuityTest {
    @get:Rule val ui = createComposeRule()

    private fun withClock(check: (CoroutineScope) -> Unit) {
        lateinit var scope: CoroutineScope
        ui.setContent { scope = rememberCoroutineScope() }
        ui.mainClock.autoAdvance = false
        try { check(scope) } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun releaseKeepsVelocityAndAFlungShortPullCannotArmItself() = withClock { scope ->
        val motions = listOf(-8000f, 0f, 8000f).map { velocity ->
            PullMotion(scope, 100f).also { motion ->
                ui.runOnUiThread {
                    motion.drag(60f)
                    val used = motion.release(velocity, { fail("短拉不能刷新") }, { false })
                    assertEquals(velocity.coerceAtLeast(0f), used, 0f)
                }
            }
        }
        ui.mainClock.advanceTimeBy(64)
        ui.runOnUiThread {
            val (up, still, down) = motions.map { it.progress }
            assertTrue("up=$up still=$still down=$down", up > 0f && up < still && still < down && down < 1f)
        }
        ui.mainClock.advanceTimeBy(320)
        ui.runOnUiThread { motions.forEach { assertEquals(0f, it.progress, 0f) } }
    }

    @Test fun retreatDisarmsAndOnlyOneTickIsSentPerGesture() = withClock { scope ->
        var ticks = 0
        var requests = 0
        val motion = PullMotion(scope, 100f) { ticks++ }
        ui.runOnUiThread {
            motion.drag(100f)
            motion.drag(-12f)
            motion.drag(20f)
            motion.drag(-30f)
            assertEquals(1, ticks)
            motion.release(0f, { requests++ }, { false })
            assertEquals(0, requests)
        }
        ui.mainClock.advanceTimeBy(64)
        ui.runOnUiThread {
            motion.drag(110f)
            assertEquals(2, ticks)
            motion.release(500f, { requests++ }, { false })
            assertTrue(motion.holding)
            assertTrue(motion.spinning)
            assertEquals(0f, motion.drag(110f), 0f)
            motion.release(0f, { requests++ }, { false })
            assertEquals(1, requests)
        }
        ui.mainClock.advanceTimeBy(700)
        ui.runOnUiThread {
            assertFalse(motion.holding)
            assertFalse(motion.spinning)
            assertEquals(0f, motion.progress, 0f)
            assertEquals(1, requests)
        }
    }

    @Test fun interruptedDragAndAnAlreadyBusyRequestCannotTriggerRefresh() = withClock { scope ->
        var waiting by mutableStateOf(true)
        val motion = PullMotion(scope, 100f)
        ui.runOnUiThread {
            motion.drag(105f)
            motion.cancelDrag()
            motion.release(0f, { fail("已取消") }, { false })
        }
        ui.mainClock.advanceTimeBy(64)
        ui.runOnUiThread {
            motion.drag(150f)
            motion.release(0f, { fail("加载中不能再次刷新") }, { waiting })
        }
        ui.mainClock.advanceTimeBy(460)
        ui.runOnUiThread {
            assertTrue(motion.holding)
            assertEquals(1f, motion.progress, 0f)
            waiting = false
        }
        ui.mainClock.advanceTimeBy(64)
        ui.runOnUiThread {
            assertFalse(motion.holding)
            val caught = motion.progress
            assertTrue(caught > 0f && caught < 1f)
            motion.drag(25f)
            assertFalse(motion.spinning)
            assertTrue(motion.progress > caught)
        }
        ui.mainClock.advanceTimeBy(350)
        ui.runOnUiThread {
            assertTrue(motion.progress > .25f)
            motion.cancelDrag()
        }
    }

    @Test fun disabledMotionStillAcknowledgesRequestAndWaitsForItsResult() = withClock { scope ->
        val motion = PullMotion(scope, 100f, animated = { false })
        var pending by mutableStateOf(false)
        ui.runOnUiThread {
            motion.drag(200f)
            motion.release(0f, { pending = true }, { pending })
        }
        ui.mainClock.advanceTimeBy(32)
        ui.runOnUiThread {
            assertTrue(pending)
            assertEquals(1f, motion.progress, 0f)
        }
        ui.mainClock.advanceTimeBy(320)
        ui.runOnUiThread {
            assertTrue(motion.holding)
            pending = false
        }
        ui.mainClock.advanceTimeBy(32)
        ui.runOnUiThread { assertEquals(0f, motion.progress, 0f) }
    }
}
