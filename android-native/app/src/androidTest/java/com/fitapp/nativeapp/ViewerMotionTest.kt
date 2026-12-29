package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ViewerMotionTest {
    @get:Rule val ui = createComposeRule()
    private val bounds = IntSize(400, 400)
    private val image = Size(200f, 200f)
    private val tap = Offset(300f, 100f)

    private fun sample(block: (ViewerMotion) -> Unit) {
        lateinit var scope: CoroutineScope
        ui.setContent { scope = rememberCoroutineScope() }
        ui.mainClock.autoAdvance = false
        try {
            block(ViewerMotion(scope))
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun dragTracksImmediatelyAndCatchingTheReturnCancelsTheOldSpring() = sample { motion ->
        ui.runOnUiThread {
            motion.follow(Offset(-70f, 25f))
            assertEquals(Offset(-70f, 25f), motion.drag)
            motion.release(Offset(3000f, -8000f), enabled = true)
        }
        ui.mainClock.advanceTimeBy(96)
        val caught = ui.runOnUiThread {
            val at = motion.drag
            assertTrue(at.x > -70f && at.x < 0f && at.y > 0f && at.y < 25f)
            motion.grab()
            motion.follow(Offset(14f, -12f))
            assertEquals(at + Offset(14f, -12f), motion.drag)
            motion.drag
        }
        ui.mainClock.advanceTimeBy(600)
        ui.runOnUiThread {
            assertEquals(caught, motion.drag)
            motion.release(Offset.Zero, enabled = true)
        }
        ui.mainClock.advanceTimeBy(800)
        ui.runOnUiThread { assertEquals(Offset.Zero, motion.drag) }
    }

    @Test fun zoomAroundTheFingerCanReverseAndReducedMotionHasNoTrailingFrame() = sample { motion ->
        ui.runOnUiThread { motion.toggleZoom(bounds, image, 0f, tap, enabled = true) }
        ui.mainClock.advanceTimeBy(80)
        ui.runOnUiThread {
            val scale = motion.scale
            val pan = motion.pan
            assertTrue(scale > 1f && scale < 2.5f)
            assertEquals(100f * (1f - scale), pan.x, .01f)
            assertEquals(100f * (scale - 1f), pan.y, .01f)
            motion.grab()
            motion.toggleZoom(bounds, image, 0f, tap, enabled = true)
            assertEquals(scale, motion.scale, 0f)
            assertEquals(pan, motion.pan)
        }
        ui.mainClock.advanceTimeBy(64)
        ui.runOnUiThread {
            motion.finishImmediately()
            assertEquals(1f, motion.scale, 0f)
            assertEquals(Offset.Zero, motion.pan)
            motion.follow(Offset(32f, 18f))
            motion.release(Offset(450f, 0f), enabled = false)
            assertEquals(Offset.Zero, motion.drag)
            motion.toggleZoom(bounds, image, 0f, tap, enabled = false)
            assertEquals(2.5f, motion.scale, 0f)
            assertEquals(Offset(-150f, 150f), motion.pan)
        }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnUiThread { assertEquals(Offset(-150f, 150f), motion.pan) }
    }

    @Test fun resumingPlaybackRestoresTimelineClearanceBeforeTheFirstFrame() {
        var playing by mutableStateOf(true)
        ui.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides true) {
                Box(Modifier.size(240.dp, 260.dp).testTag("host")) {
                    AlbumViewport(playing, controls = {
                        Box(Modifier.size(44.dp).testTag("toolbar"))
                    }) {}
                }
            }
        }
        fun gap() = (ui.onNodeWithTag("host").getUnclippedBoundsInRoot().bottom -
            ui.onNodeWithTag("toolbar").getUnclippedBoundsInRoot().bottom).value
        assertEquals(108f, gap(), 1f)
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread { playing = false }
            ui.mainClock.advanceTimeBy(64)
            val transition = gap()
            assertTrue("return position $transition", transition > 12f && transition < 108f)
            ui.runOnUiThread { playing = true }
            ui.mainClock.advanceTimeByFrame()
            assertEquals(108f, gap(), 1f)
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }
}
