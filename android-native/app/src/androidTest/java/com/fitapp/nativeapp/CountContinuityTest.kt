package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CountContinuityTest {
    @get:Rule val ui = createComposeRule()

    @Test fun singleStepsCrossZeroInOneSlotAndReverseFromTheVisiblePhase() {
        for (n in -10..20) {
            assertEquals(n + 1f, countWheelTarget(n.toFloat(), (n + 1).mod(10)), 0f)
            assertEquals(n - 1f, countWheelTarget(n.toFloat(), (n - 1).mod(10)), 0f)
        }
        assertEquals(9f, countWheelTarget(9.6f, 9), 0f)
        assertEquals(11f, countWheelTarget(9.6f, 1), 0f)
        assertEquals(0f, countWheelTarget(-.6f, 0), 0f)
    }

    @Test fun repeatedTapsAcrossOneHundredPreserveTheButtonAndEveryAcceptedStep() {
        var count by mutableIntStateOf(99)
        val food = json("name" to "合成饺子", "kcal" to 200)
        val steps = mutableListOf<Int>()
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(Modifier.width(360.dp)) {
                        CountCard(
                            CountFood(food, count = count, unit = "个", piece = 1.0), 0,
                            onIncrement = { delta -> steps.add(delta); count += delta; count },
                            onEditPiece = { error("unexpected edit") },
                            onLongClick = { error("unexpected long press") }
                        )
                    }
                }
            }
        }
        val plus = ui.onNodeWithContentDescription("合成饺子加一")
        val minus = ui.onNodeWithContentDescription("合成饺子减一")
        val position = plus.getUnclippedBoundsInRoot()
        val taps = listOf(1, 1, -1, -1, 1, 1, 1, 1, 1, 1, -1)
        var expected = 99
        ui.mainClock.autoAdvance = false
        try {
            for (delta in taps) {
                (if (delta > 0) plus else minus).performSemanticsAction(SemanticsActions.OnClick)
                ui.mainClock.advanceTimeBy(48)
                expected += delta
                ui.onNodeWithText("${expected}个").assertIsDisplayed()
                assertEquals(position, plus.getUnclippedBoundsInRoot())
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        ui.runOnIdle { assertEquals(taps, steps) }
        ui.onNodeWithText("${expected}个").assertIsDisplayed()
    }

    @Test fun disablingMotionDuringACarrySettlesTheBeadsAndDoesNotReplayOnEnable() {
        var count by mutableIntStateOf(9)
        var motion by mutableStateOf(true)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides motion) {
                    Column(Modifier.width(230.dp)) {
                        CountRoll(count, 28, Ink, pop = true)
                        Box(Modifier.testTag("marks").background(Surface)) { CountBeads(count, Sun, Wash) }
                    }
                }
            }
        }
        fun assertEleven() {
            ui.onNodeWithText("11").assertIsDisplayed()
            val pixels = ui.onNodeWithTag("marks").captureToImage().toPixelMap()
            fun filled(x: Float): Boolean {
                val color = pixels[(x * pixels.width / 230f).toInt(), pixels.height / 2]
                return color.red - color.blue > .35f
            }
            assertTrue("ten badge", filled(3f))
            assertTrue("first bead", filled(39.5f))
            assertTrue("second bead", !filled(58.5f))
        }
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread { count = 10 }
            ui.mainClock.advanceTimeBy(64)
            ui.runOnUiThread { count = 11 }
            ui.mainClock.advanceTimeBy(48)
            for (enabled in listOf(false, true)) {
                ui.runOnUiThread { motion = enabled }
                ui.mainClock.advanceTimeBy(48)
                assertEleven()
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        assertEleven()
    }
}
