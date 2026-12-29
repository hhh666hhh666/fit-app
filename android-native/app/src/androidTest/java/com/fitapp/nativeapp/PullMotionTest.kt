package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PullMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun shortPullReturnsContinuouslyAndAnotherGestureCanCatchIt() {
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        ui.setContent { scope = rememberCoroutineScope() }
        val motion = PullMotion(scope, 100f)
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread {
                assertEquals(0f, motion.drag(-30f), 0f)
                motion.drag(80f)
                assertEquals(.8f, motion.progress, .001f)
                assertEquals(-20f, motion.drag(-20f), 0f)
                motion.release(0f, { fail("未到阈值就刷新") }, { false })
                assertEquals(.6f, motion.progress, .001f)
            }
            ui.mainClock.advanceTimeBy(80)
            ui.runOnUiThread {
                val before = motion.progress
                assertTrue(before > 0f && before < .6f)
                motion.drag(10f)
                assertEquals(before + .1f, motion.progress, .001f)
                motion.release(0f, { fail("重复触发") }, { false })
            }
            ui.mainClock.advanceTimeBy(320)
            ui.runOnUiThread { assertEquals(0f, motion.progress, 0f) }
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun longPullDoesNotReflowContentOrReissueWhileWaiting() {
        var pending by mutableStateOf(false)
        var count = 0
        ui.setContent {
            FitTheme {
                PullRefreshBox(pending, onRefresh = { count++; pending = true }) {
                    Column(Modifier.fillMaxSize().testTag("list").verticalScroll(rememberScrollState())) {
                        Label("第一行")
                        Spacer(Modifier.height(1400.dp))
                    }
                }
            }
        }
        val list = ui.onNodeWithTag("list")
        val first = ui.onNodeWithText("第一行")
        val top = first.getUnclippedBoundsInRoot()
        list.performTouchInput { swipeDown() }
        ui.onNodeWithContentDescription("正在刷新").assertIsDisplayed()
        assertEquals(top, first.getUnclippedBoundsInRoot())
        list.performTouchInput { swipeDown() }
        ui.runOnIdle {
            assertEquals(1, count)
            pending = false
        }
        ui.mainClock.advanceTimeBy(700)
        ui.onNodeWithContentDescription("正在刷新").assertDoesNotExist()
        ui.onNodeWithContentDescription("下拉刷新").assertDoesNotExist()
        assertEquals(top, first.getUnclippedBoundsInRoot())
    }
}
