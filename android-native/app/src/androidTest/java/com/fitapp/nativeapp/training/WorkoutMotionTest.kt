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

internal fun captureWorkoutSample(name: String) {
    val runner = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
    val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
    if (args.getString("snapshots") != "true") return
    val id = args.getString("sampleRun")?.takeIf { it.matches(Regex("T[0-9]+[a-z]?")) } ?: return
    // 仅导出样本时等模拟器合成完窗口。受控的 Compose 时钟保持在指定动画帧。
    Thread.sleep(800)
    val image = runner.uiAutomation.takeScreenshot()
    try {
        java.io.File(runner.targetContext.cacheDir, "sample-$id-$name.png").outputStream().use {
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { image.recycle() }
}

class WorkoutMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun stairCheckMovesTheHighlightAndDoesNotAdvanceTwice() {
        val move = Move(null, "爬楼", "cardio", metric = "floors", sets = List(4) { Lift(floors = "10") })
        verifyCheckTravel(move, "stairs")
    }

    @Test fun strengthCheckTravelsBetweenInputsAndSettlesOnLastSet() {
        val move = Move(null, "杠铃卧推", "chest", sets = listOf(Lift("32.5", "10"), Lift("30", "8")))
        verifyCheckTravel(move, "strength")
    }

    private fun verifyCheckTravel(move: Move, sample: String) {
        var work by mutableStateOf(Workout(move.name, 1000L, listOf(move.asSessionMove())))
        var now = 5000L
        val feedback = SetFeedback { now }
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides true) {
                    val receipt = feedback.visible()
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                        SessionMoveCard(app, work.block, work.next()?.second ?: -1, emptySet(),
                            receipt?.row, editable = true, saved = true, onChange = { work = work.replace(it) },
                            onComplete = { i ->
                                val saved = feedback.acknowledgement(0, i, false) {}
                                if (saved != null) {
                                    work = work.complete(i, now)
                                    saved()
                                }
                            }, onUndo = {}, coolingDown = feedback.coolingDown())
                    }
                }
            }
        }
        fun input(value: String) = ui.onNode(hasSetTextAction() and hasText(value))
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        fun checkInputs(index: Int, button: SemanticsNodeInteraction) {
            val check = button.getUnclippedBoundsInRoot()
            val lift = move.sets[index]
            if (move.stairs) {
                val floor = input(lift.floors)
                val unit = ui.onNodeWithText("层", useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(floor.right - floor.left <= 90.dp && floor.right < unit.left && unit.right < check.left)
            } else {
                val weight = input(lift.weight)
                val reps = input(lift.reps)
                // 常规屏并排，窄屏大字上下排列，均须给勾选按钮留出空间。
                assertTrue(weight.right < reps.left || weight.bottom < reps.top)
                assertTrue(maxOf(weight.right, reps.right) < check.left)
            }
        }
        val first = ui.onNodeWithContentDescription("完成第 1 组").assertIsEnabled()
        checkInputs(0, first)
        if (move.stairs) ui.onNodeWithText("4 组 × 10 层", substring = true).assertExists()
        val start = first.getUnclippedBoundsInRoot().top
        ui.waitForIdle()
        captureWorkoutSample(sample)
        ui.mainClock.autoAdvance = false
        try {
            first.performClick()
            ui.mainClock.advanceTimeBy(80)
            ui.waitForIdle()
            val next = ui.onNodeWithContentDescription("完成第 2 组").assertIsNotEnabled()
            val early = next.getUnclippedBoundsInRoot().top
            captureWorkoutSample("$sample-in")
            ui.mainClock.advanceTimeBy(80)
            ui.waitForIdle()
            val later = next.getUnclippedBoundsInRoot().top
            ui.mainClock.advanceTimeBy(160)
            ui.waitForIdle()
            val settled = next.getUnclippedBoundsInRoot().top
            assertTrue("勾选按钮应连续下移，实测 $start、$early、$later、$settled",
                start < early && early < later && later < settled)
            ui.onNodeWithContentDescription("已完成").assertExists()
            checkInputs(1, next)
            captureWorkoutSample("$sample-done")
            next.performTouchInput { click() }
            ui.runOnIdle { assertEquals(1, work.doneCount); now += 500 }
            ui.mainClock.advanceTimeBy(500)
            next.assertIsEnabled()
            if (move.sets.size == 2) {
                ui.runOnIdle { now += 4500 }
                next.performClick()
                ui.mainClock.advanceTimeBy(144)
                ui.waitForIdle()
                captureWorkoutSample("last-in")
                ui.mainClock.advanceTimeBy(192)
                ui.waitForIdle()
                ui.onAllNodesWithContentDescription("已完成", useUnmergedTree = true).assertCountEquals(2)
                ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                next.assertDoesNotExist()
                ui.runOnIdle {
                    assertTrue(work.allSetsDone)
                    assertEquals(565.0, work.volume, 0.0)
                }
                captureWorkoutSample("last-done")
            }
        } finally {
            now += 500
            ui.mainClock.autoAdvance = true
        }
    }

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
