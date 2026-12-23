package com.fitapp.nativeapp

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabScrollTest {
    @get:Rule val ui = createComposeRule()

    @Test fun scrollToMovesPageActionAboveNavigation() {
        val scroll = ScrollState(0)
        var clicked = false
        ui.setContent {
            Box(Modifier.size(220.dp, 308.dp).testTag("frame")) {
                Column(Modifier.size(220.dp, 200.dp).tabScroll(scroll)) {
                    Spacer(Modifier.height(980.dp))
                    Chip("加载更多") { clicked = true }
                    Spacer(Modifier.height(36.dp))
                }
                Box(Modifier.fillMaxWidth().height(108.dp).align(androidx.compose.ui.Alignment.BottomCenter)
                    .background(Color.White).clickable { })
            }
        }
        val frame = ui.onNodeWithTag("frame").getUnclippedBoundsInRoot()
        val more = ui.onNodeWithText("加载更多").performScrollTo()
        val button = more.getUnclippedBoundsInRoot()
        assertTrue("button=$button viewport=$frame", button.bottom <= frame.bottom - 107.dp)
        more.assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertTrue(clicked) }
    }

    @Test fun paintsPastViewportWithoutMovingLastAction() {
        val scroll = ScrollState(0)
        var clicks = 0
        lateinit var scope: CoroutineScope
        ui.setContent {
            scope = rememberCoroutineScope()
            Box(Modifier.size(200.dp, 228.dp).background(Color.White).testTag("frame")) {
                Column(Modifier.size(200.dp, 120.dp).tabScroll(scroll)) {
                    Spacer(Modifier.height(120.dp))
                    Box(Modifier.fillMaxWidth().height(72.dp).background(Color.Red))
                    Box(Modifier.fillMaxWidth().height(48.dp).background(Color.Blue)
                        .clickable { clicks++ }.testTag("last"))
                }
            }
        }
        val frame = ui.onNodeWithTag("frame")
        val pixels = frame.captureToImage().toPixelMap()
        assertEquals(Color.Red, pixels[pixels.width / 2, pixels.height * 145 / 228])
        assertEquals(Color.White, pixels[pixels.width / 2, pixels.height * 210 / 228])
        val end = pixels.height * 120 / 228
        ui.runOnIdle {
            assertTrue(kotlin.math.abs(scroll.maxValue - end) <= 2)
            scope.launch { scroll.scrollTo(scroll.maxValue) }
        }
        ui.waitUntil { scroll.value == scroll.maxValue }
        val last = ui.onNodeWithTag("last")
        val top = frame.getUnclippedBoundsInRoot().top
        assertTrue(kotlin.math.abs((last.getUnclippedBoundsInRoot().bottom - top).value - 120f) < 1f)
        last.performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, clicks) }
    }
}
