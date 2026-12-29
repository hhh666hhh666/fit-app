package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkoutMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun doubleTapDoesNotCompleteTheNextCircuitMoveWithAnimationsOff() {
        ui.mainClock.autoAdvance = false
        var now = 1_000L
        val feedback = SetFeedback { now }
        var acknowledgements = 0
        val exercises = listOf("卧推", "划船").map {
            Move(null, it, "chest", circuit = 1, sets = listOf(Lift("20", "5")))
        }
        var work by mutableStateOf(Workout("循环", 0L, exercises))
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            CompositionLocalProvider(LocalMotionEnabled provides false) {
                val receipt = feedback.visible()
                val index = receipt?.move ?: work.current
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    key(index) {
                        SessionMoveCard(app, work.blocks[index], work.next()?.second ?: -1, emptySet(),
                            receipt?.row, editable = true, saved = true, onChange = {},
                            onComplete = { n ->
                                val saved = feedback.acknowledgement(index, n, false) { acknowledgements++ }
                                if (saved != null) {
                                    work = work.complete(n, now)
                                    saved()
                                }
                            }, onUndo = {}, coolingDown = feedback.coolingDown())
                    }
                }
            }
        }
        val button = ui.onNodeWithContentDescription("完成第 1 组")
        ui.mainClock.advanceTimeBy(32)
        button.performClick()
        ui.mainClock.advanceTimeBy(48)
        ui.onNodeWithText("划船").assertExists()
        button.assertIsNotEnabled().performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, work.doneCount)
            assertEquals(1, acknowledgements)
            assertEquals(1 to 0, work.next())
            now += 450L
        }
        ui.mainClock.advanceTimeBy(480)
        button.assertIsEnabled().performClick()
        now += 450L
        ui.mainClock.autoAdvance = true
        ui.runOnIdle {
            assertTrue(work.allSetsDone)
            assertEquals(2, acknowledgements)
        }
    }

    @Test fun recordFeedbackFiresOnlyOnCommitAndCanBeInterruptedWithoutLosingProtection() {
        var now = 0L
        var signals = 0
        val feedback = SetFeedback { now }
        var motion by mutableStateOf(true)
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides motion) {
                val receipt = feedback.visible()
                Label(if (receipt?.record == true) "纪录回执" else "下一动作")
            }
        }
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread {
                val committed = requireNotNull(feedback.acknowledgement(1, 0, true) { signals++ })
                assertEquals(0, signals)
                now += 250L
                committed()
                committed()
            }
            ui.mainClock.advanceTimeBy(48L)
            ui.onNodeWithText("纪录回执").assertExists()
            ui.runOnUiThread { motion = false }
            ui.mainClock.advanceTimeBy(48L)
            ui.onNodeWithText("下一动作").assertExists()
            ui.runOnUiThread { motion = true }
            ui.mainClock.advanceTimeBy(48L)
            ui.onNodeWithText("纪录回执").assertDoesNotExist()
            ui.runOnUiThread {
                now += 899L
                assertNull(feedback.acknowledgement(2, 0, false) { signals++ })
                now++
                assertNotNull(feedback.acknowledgement(2, 0, false) { signals++ })
                assertEquals(1, signals)
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun switchingVisibleChipsPreservesTheStripAndOnlyRevealsClippedEdges() {
        lateinit var chips: LazyListState
        var index by mutableIntStateOf(0)
        var motion by mutableStateOf(true)
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides motion) {
                chips = rememberLazyListState()
                FollowSessionMove(chips, index)
                LazyRow(Modifier.width(232.dp), state = chips) {
                    items(8) { Spacer(Modifier.size(92.dp, 48.dp)) }
                }
            }
        }
        ui.runOnIdle { index = 1 }
        ui.runOnIdle {
            assertEquals(0, chips.firstVisibleItemIndex)
            assertEquals(0, chips.firstVisibleItemScrollOffset)
            index = 2
        }
        fun assertVisible() {
            val view = chips.layoutInfo
            val item = view.visibleItemsInfo.single { it.index == index }
            assertTrue(item.offset >= view.viewportStartOffset)
            assertTrue(item.offset + item.size <= view.viewportEndOffset + 1)
        }
        ui.runOnIdle {
            assertVisible()
            assertEquals(0, chips.firstVisibleItemIndex)
            motion = false
            index = 7
        }
        ui.runOnIdle { assertVisible() }
    }
}
