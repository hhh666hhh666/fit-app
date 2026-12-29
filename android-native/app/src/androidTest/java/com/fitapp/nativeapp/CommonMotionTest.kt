package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CommonMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun photoSourceCloseIsDeliveredOnceWithOrWithoutMotion() {
        var shown by mutableStateOf(true)
        var enabled by mutableStateOf(true)
        var closes = 0
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides enabled) {
                if (shown) PhotoSourceSheet({ closes++; shown = false }, { fail("camera") }, { fail("album") })
            }
        }
        val close = ui.onNodeWithContentDescription("关闭")
        close.assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        try {
            close.performClick()
            ui.mainClock.advanceTimeBy(48)
            close.performClick()
            ui.mainClock.advanceTimeBy(900)
            ui.runOnIdle { assertEquals(1, closes) }
            // The new dialog gets its own Android window. Let it attach and lay out
            // before freezing the Compose clock for the immediate-close assertion.
            ui.mainClock.autoAdvance = true
            ui.runOnIdle { enabled = false; shown = true }
            close.assertIsDisplayed()
            ui.mainClock.autoAdvance = false
            close.performClick()
            ui.runOnIdle { assertEquals(2, closes) }
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun segmentTrackFollowsUnequalCellsAndCanTurnAround() {
        var selected by mutableIntStateOf(0)
        var enabled by mutableStateOf(true)
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides enabled) {
                Box(Modifier.background(Surface).testTag("track")) {
                    MovingSelection(selected, 2) { anchor ->
                        Box(anchor(0).size(54.dp, 36.dp))
                        Box(anchor(1).size(108.dp, 36.dp))
                    }
                }
            }
        }
        fun bounds(): IntRange {
            val map = ui.onNodeWithTag("track").captureToImage().toPixelMap()
            val pixels = (0 until map.width).filter { map[it, map.height / 2].red < .99f }
            return pixels.first()..pixels.last()
        }
        val start = bounds()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { selected = 1 }
            ui.mainClock.advanceTimeBy(96)
            val partial = bounds()
            assertTrue(partial.first > start.first && partial.first < start.last)
            assertTrue(partial.last > start.last)
            ui.runOnIdle { selected = 0 }
            ui.mainClock.advanceTimeBy(320)
            assertEquals(start, bounds())
            ui.runOnIdle { enabled = false; selected = 1 }
            ui.mainClock.advanceTimeByFrame()
            val final = bounds()
            assertTrue(final.first >= start.last && final.last > partial.last)
            ui.mainClock.advanceTimeBy(250)
            assertEquals(final, bounds())
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun fillStartsAtActualValueThenTracksTheLatestTargetWithoutReplaying() {
        var target by mutableFloatStateOf(.48f)
        var motion by mutableStateOf(true)
        lateinit var value: State<Float>
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides motion) { value = rememberFillFraction(target) }
        }
        ui.runOnIdle { assertEquals(.48f, value.value, .001f) }
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { target = .92f }
            ui.mainClock.advanceTimeBy(96)
            ui.runOnIdle { assertTrue(value.value > .48f && value.value < .92f); target = .14f }
            ui.mainClock.advanceTimeBy(260)
            ui.runOnIdle { assertEquals(.14f, value.value, .001f); motion = false; target = 2f }
            ui.mainClock.advanceTimeByFrame()
            ui.runOnIdle { assertEquals(1f, value.value, .001f); motion = true }
            ui.mainClock.advanceTimeByFrame()
            ui.runOnIdle { assertEquals(1f, value.value, .001f) }
        } finally { ui.mainClock.autoAdvance = true }
    }
}
