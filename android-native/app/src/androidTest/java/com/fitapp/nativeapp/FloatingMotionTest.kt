package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FloatingMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun scrollAccumulatesSlowMovementButIgnoresSmallDirectionChanges() {
        val action = FloatingActionScroll(16)
        for (offset in listOf(0, 1, 3, 7, 13, 15)) assertTrue(action.at(offset))
        for (offset in listOf(16, 25, 40, 36, 38, 25)) assertFalse(action.at(offset))
        for (offset in listOf(24, 30, 12, 27)) assertTrue(action.at(offset))
        assertFalse(action.at(28))
        assertTrue(action.at(0))
        assertFalse(action.at(230))
        assertTrue(action.at(214))
    }

    @Test fun reversingFoldKeepsTheAnchorNameAndClickTarget() {
        var open by mutableStateOf(true)
        var motion by mutableStateOf(true)
        var hits = 0
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides motion) {
                    Box(Modifier.fillMaxSize().padding(18.dp)) {
                        FitFloatingAction("写一篇", Icons.Outlined.Edit, { hits++ },
                            Modifier.align(Alignment.BottomEnd), expanded = open)
                    }
                }
            }
        }
        val button = ui.onNode(hasClickAction())
        val full = button.getUnclippedBoundsInRoot()
        fun width(): Float {
            val bounds = button.getUnclippedBoundsInRoot()
            assertEquals(full.right, bounds.right)
            assertEquals(full.bottom, bounds.bottom)
            return bounds.width.value
        }
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread { open = false }
            ui.mainClock.advanceTimeBy(64)
            val folding = width()
            assertTrue(folding > 52 && folding < full.width.value)
            button.assertContentDescriptionEquals("写一篇").performClick()
            ui.runOnUiThread { open = true }
            ui.mainClock.advanceTimeByFrame()
            val turning = width()
            assertTrue(turning > 52 && turning < full.width.value)
            ui.mainClock.advanceTimeBy(80)
            assertTrue(width() > turning)
            ui.runOnUiThread {
                motion = false
                open = false
            }
            ui.mainClock.advanceTimeByFrame()
            button.assertWidthIsEqualTo(52.dp).assertHeightIsEqualTo(52.dp)
                .assertContentDescriptionEquals("写一篇")
            ui.runOnUiThread { open = true }
            ui.mainClock.advanceTimeByFrame()
            assertEquals(full.width.value, width(), .01f)
            ui.onNodeWithText("写一篇").assertIsDisplayed()
            ui.runOnIdle { assertEquals(1, hits) }
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun switchThumbAndTrackReverseTogetherAndSnapWhenMotionIsDisabled() {
        var checked by mutableStateOf(false)
        var motion by mutableStateOf(true)
        val changes = mutableListOf<Boolean>()
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides motion) {
                    Box(Modifier.background(Surface)) {
                        OriginalUploadSwitch(checked) { checked = it; changes += it }
                    }
                }
            }
        }
        val row = ui.onNode(isToggleable())
        fun sample(): Pair<Float, Float> {
            val image = row.captureToImage().toPixelMap()
            val scale = ui.density.density
            val center = image.height / 2
            val knob = (image.width - (42 * scale).toInt() until image.width - (2 * scale).toInt())
                .filter { image[it, center].red > .95f }
            assertTrue(knob.isNotEmpty())
            val x = (knob.first() + knob.last() + 1) / 2f
            val track = image[image.width - (22 * scale).toInt(), center - (11.5f * scale).toInt()]
            return (x - image.width) / scale to track.red
        }
        val off = sample()
        ui.mainClock.autoAdvance = false
        try {
            row.performClick()
            ui.mainClock.advanceTimeBy(80)
            val starting = sample()
            row.assertIsOn().performClick()
            ui.mainClock.advanceTimeBy(96)
            val returning = sample()
            row.assertIsOff()
            assertTrue(returning.first > off.first && returning.first < starting.first)
            assertTrue(returning.second < off.second && returning.second > starting.second)
            ui.runOnUiThread { motion = false }
            row.performClick()
            ui.mainClock.advanceTimeByFrame()
            val on = sample()
            assertEquals(18f, on.first - off.first, 1f)
            assertTrue(on.second < starting.second)
            ui.runOnIdle { assertEquals(listOf(true, false, true), changes) }
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }
}
