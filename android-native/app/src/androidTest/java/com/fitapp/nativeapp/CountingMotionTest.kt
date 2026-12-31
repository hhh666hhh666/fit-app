package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CountingMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun carryAndImmediateUndoExposeOnlyTheCurrentNumberAndBeads() {
        var count by mutableIntStateOf(9)
        ui.setContent {
            FitTheme {
                Column(Modifier.width(230.dp)) {
                    CountRoll(count, 28, Ink, pop = true)
                    Box(Modifier.testTag("beads").background(Surface)) {
                        CountBeads(count, Sun, Wash)
                    }
                }
            }
        }
        fun checkBeads(tens: Int, ones: Int) {
            val row = ui.onNodeWithTag("beads").assertIsDisplayed()
            val pixels = row.captureToImage().toPixelMap()
            val scale = pixels.width / 230f
            fun filled(x: Float, y: Float): Boolean {
                val c = pixels[(x * scale).toInt(), (y * scale).toInt()]
                return c.red - c.blue > .35f
            }
            if (tens == 1) assertTrue(filled(6f, 7f))
            repeat(10) { i ->
                assertEquals("ones position $i", i < ones, filled(tens * 33f + 6.5f + i * 19f, 13f))
            }
        }
        fun rapidChange(vararg values: Int) {
            ui.mainClock.autoAdvance = false
            try {
                for (n in values) {
                    ui.runOnUiThread { count = n }
                    ui.mainClock.advanceTimeBy(64)
                    ui.onNodeWithText(n.toString()).assertIsDisplayed()
                }
            } finally {
                ui.mainClock.autoAdvance = true
            }
            ui.waitForIdle()
        }

        ui.onNodeWithText("9").assertIsDisplayed()
        checkBeads(0, 9)
        rapidChange(10, 9)
        checkBeads(0, 9)
        rapidChange(10, 11)
        checkBeads(1, 1)
        rapidChange(10)
        checkBeads(1, 0)
        rapidChange(9, 0)
        checkBeads(0, 0)
    }

    @Test fun longCountersKeepTheExactValueAndBoundTheNumberOfBadges() {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(210.dp)) {
                        CountRoll(123456, 22, Ink)
                        Box(Modifier.testTag("beads")) { CountBeads(123456, Sun, Wash) }
                    }
                }
            }
        }
        ui.onNodeWithText("123456").assertIsDisplayed()
        val height = ui.onNodeWithTag("beads").assertIsDisplayed().getUnclippedBoundsInRoot().height
        // Two 26 dp rows and a 7 dp gap are individually rounded to device pixels.
        assertTrue(height in 58.dp..89.dp)
    }
}
