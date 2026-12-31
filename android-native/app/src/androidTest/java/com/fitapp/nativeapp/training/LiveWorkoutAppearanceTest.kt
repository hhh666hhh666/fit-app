package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveWorkoutAppearanceTest {
    @get:Rule val ui = createComposeRule()

    private val move = Move(null, "杠铃卧推", "chest", sets = listOf(Lift("32.5", "12"), Lift("32.5", "10"))).asSessionMove()

    private fun layout(text: String): TextLayoutResult {
        val node = ui.onNodeWithText(text, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().also { node.assertTextFits(text, it) }
    }

    @Test fun activeAndUpcomingValuesKeepSeparateEmphasis() = verifyRows(392, 1f)

    @Test fun enlargedRowsKeepTheGoalAndBothInputsReadable() = verifyRows(320, 1.5f)

    private fun verifyRows(width: Int, scale: Float) {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)) {
                FitTheme {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState()).padding(PageGutter)) {
                        SessionMoveCard(app, move, 0, emptySet(), null, true, true, {}, {}, {})
                    }
                }
            }
        }
        assertEquals(FontWeight.ExtraBold, layout(move.name).layoutInput.style.fontWeight)
        val summary = layout("上次  —    ${move.goal}").layoutInput.text
        val goal = summary.spanStyles.single { it.end == summary.length }
        assertEquals("2 组 · 12/10 次 · 32.5 kg", summary.text.substring(goal.start))
        assertEquals(Ink, goal.item.color)
        assertEquals(FontWeight.Bold, goal.item.fontWeight)
        val pending = layout("32.5 kg × 10").layoutInput.style
        assertEquals(17.sp, pending.fontSize)
        assertEquals(Muted, pending.color)
        assertEquals(FontWeight.Bold, pending.fontWeight)
        for (value in listOf("32.5", "12")) {
            val results = mutableListOf<TextLayoutResult>()
            val input = ui.onNode(hasSetTextAction() and hasText(value))
            input.assertIsEnabled().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val result = results.single()
            assertEquals(FontWeight.ExtraBold, result.layoutInput.style.fontWeight)
            assertTrue(result.getLineRight(0) <= input.fetchSemanticsNode().size.width)
        }
        if (width == 392) {
            assertEquals(Muted, layout("×").layoutInput.style.color)
            val kg = ui.onNodeWithText("kg", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val times = ui.onNodeWithText("×", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(times.left - kg.right >= 6.dp)
        }
    }

    @Test fun hourRolloverAt360DpKeepsTheCalorieFieldAndBothLabelsIntact() {
        var seconds by mutableIntStateOf(3599)
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = 360 }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                FitTheme {
                    Box(Modifier.requiredWidth(360.dp).padding(horizontal = PageGutter).testTag("计时与消耗")) {
                        SessionHeader("12345", true, 1f, compactForm(), {}) {
                            SessionClockBar(false, workoutClock(seconds), true) {}
                        }
                    }
                }
            }
        }
        fun verify(stacked: Boolean) {
            val row = ui.onNodeWithTag("计时与消耗").getUnclippedBoundsInRoot()
            val timer = ui.onNodeWithContentDescription("暂停计时").getUnclippedBoundsInRoot()
            val label = ui.onNodeWithText("消耗").getUnclippedBoundsInRoot()
            val input = ui.onNode(hasText("12345") and hasSetTextAction()).getUnclippedBoundsInRoot()
            val unit = ui.onNodeWithText("大卡").getUnclippedBoundsInRoot()
            assertEquals(1, layout("消耗").lineCount)
            assertEquals(1, layout("大卡").lineCount)
            assertTrue(label.right <= input.left && input.right <= unit.left)
            assertTrue(input.right - input.left >= 60.dp)
            assertTrue(unit.right <= row.right && timer.right <= row.right)
            assertTrue(label.left >= timer.right || label.top >= timer.bottom)
            if (stacked) assertTrue(input.top > timer.bottom)
        }
        assertEquals(1, layout("59:59").lineCount)
        verify(stacked = false)
        ui.runOnIdle { seconds = 3600 }
        assertEquals(1, layout("1:00:00").lineCount)
        verify(stacked = true)
    }

    @Test fun timerKeepsOneAccessibleControlAcrossPauseAndResume() {
        var paused by mutableStateOf(false)
        ui.setContent {
            FitTheme { SessionClockBar(paused, "01:09", true) { paused = !paused } }
        }
        val timer = ui.onNodeWithContentDescription("暂停计时")
        val bounds = timer.assertHasClickAction().getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        timer.performClick()
        ui.onNodeWithText("已暂停").assertIsDisplayed()
        ui.onNodeWithText("继续").assertDoesNotExist()
        val resume = ui.onNodeWithContentDescription("继续计时")
        assertEquals(bounds, resume.assertHasClickAction().getUnclippedBoundsInRoot())
        resume.performClick()
        ui.onNodeWithText("训练中").assertIsDisplayed()
        timer.assertIsEnabled()
    }

    @Test fun selectedChipHasFourOrangeEdgesAndAWarmLowerShadow() {
        ui.setContent {
            FitTheme {
                Box(Modifier.testTag("选中卡外框").background(Surface).padding(12.dp)) {
                    SessionMoveChip(move, active = true, compact = false, enabled = true) {}
                }
            }
        }
        val chip = ui.onNodeWithText(move.name).assertIsSelected().assertHasClickAction()
        val image = chip.captureToImage().toPixelMap()
        val right = image.width - 1
        val bottom = image.height - 1
        fun orange(x: Int, y: Int) = image[x, y].run { red - blue > .35f }
        for (i in 1..3) {
            val x = right * i / 4
            val y = bottom * i / 4
            assertTrue("上边", (0..2).any { orange(x, it) })
            assertTrue("下边", (0..2).any { orange(x, bottom - it) })
            assertTrue("左边", (0..2).any { orange(it, y) })
            assertTrue("右边", (0..2).any { orange(right - it, y) })
        }
        val surround = ui.onNodeWithTag("选中卡外框").captureToImage().toPixelMap()
        val inset = (surround.height - image.height) / 2
        val shadow = surround[surround.width / 2, surround.height - inset * 3 / 4]
        assertTrue("白卡下方应有暖色投影", shadow.red - shadow.blue > .025f)
    }
}
