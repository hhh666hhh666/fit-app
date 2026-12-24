package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TrendDragTest {
    @get:Rule
    val rule = createComposeRule()

    private val canvasMatcher: SemanticsMatcher =
        hasAnyAncestor(hasTestTag("trend_host")) and
            SemanticsMatcher("Trend chart canvas") { node ->
                node.children.isEmpty() &&
                    SemanticsProperties.Text !in node.config &&
                    SemanticsProperties.TestTag !in node.config &&
                    node.size.width > 0 &&
                    node.size.height > 0
            }

    @Composable
    private fun TrendHost(
        values: List<Float>,
        labels: List<String>,
        tooltip: (Int) -> String
    ) {
        MaterialTheme {
            Box(
                Modifier
                    .size(320.dp, 200.dp)
                    .background(Color.White)
                    .testTag("trend_host")
            ) {
                Trend(
                    values = values,
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Red,
                    labels = labels,
                    unit = "斤",
                    tooltip = tooltip
                )
            }
        }
    }

    private fun isIndicatorPixel(active: Color, idle: Color): Boolean {
        val redDominance = (active.red - active.green > 0.2f) && (active.red - active.blue > 0.2f)
        val changed = abs(active.red - idle.red) + abs(active.green - idle.green) + abs(active.blue - idle.blue) > 0.15f
        return redDominance && changed
    }

    private fun indicatorCount(active: PixelMap, idle: PixelMap, x: Int): Int {
        var count = 0
        for (y in 0 until active.height) {
            if (isIndicatorPixel(active[x, y], idle[x, y])) count++
        }
        return count
    }

    private fun assertIndicatorNear(active: PixelMap, idle: PixelMap, expectedX: Float): Int {
        val peak = (0 until active.width).maxByOrNull { indicatorCount(active, idle, it) } ?: 0
        val peakCount = indicatorCount(active, idle, peak)
        val tolerancePx = maxOf(4, (active.width * 0.015f).roundToInt())
        assertTrue("Expected vertical indicator line (count=$peakCount, height=${active.height})", peakCount >= active.height / 2)
        assertTrue("Expected indicator near $expectedX, got $peak (tol=$tolerancePx)", abs(peak - expectedX) <= tolerancePx)
        return peak
    }

    private fun countChangedPixels(a: PixelMap, b: PixelMap): Int {
        var changed = 0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                val pa = a[x, y]
                val pb = b[x, y]
                if (abs(pa.red - pb.red) + abs(pa.green - pb.green) + abs(pa.blue - pb.blue) > 0.06f) {
                    changed++
                }
            }
        }
        return changed
    }

    @Test
    fun tooltipDragTracksContinuousLineAcrossSameBucketBoundaryAndRelease() {
        val tips = listOf("12/1 · 140.0", "12/2 · 138.0")
        var tooltipCalls = 0
        rule.setContent {
            TrendHost(
                values = listOf(140f, 138f),
                labels = listOf("2026-12-01", "2026-12-02"),
                tooltip = { i ->
                    tooltipCalls++
                    tips[i]
                }
            )
        }

        val canvas = rule.onNode(canvasMatcher, useUnmergedTree = true)
        val idle = canvas.captureToImage().toPixelMap()
        val maxX = (idle.width - 1).toFloat()

        canvas.performTouchInput { down(Offset(width * 0.10f, centerY)) }
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[0]))
        val img1 = canvas.captureToImage().toPixelMap()
        val x1 = assertIndicatorNear(img1, idle, maxX * 0.10f)
        val callsAfterDown = tooltipCalls

        // Same bucket (0): line moves continuously, readout and tooltip calls stay unchanged.
        canvas.performTouchInput { moveTo(Offset(width * 0.38f, centerY)) }
        val img2 = canvas.captureToImage().toPixelMap()
        val x2 = assertIndicatorNear(img2, idle, maxX * 0.38f)
        assertTrue("Indicator should move right within same bucket", x2 > x1)
        assertTrue("Old indicator position should be cleared", indicatorCount(img2, idle, x1) < img2.height / 4)
        assertEquals("Same-bucket drag must not recompute tooltip text", callsAfterDown, tooltipCalls)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[0]))

        // Just before midpoint boundary (0.50).
        canvas.performTouchInput { moveTo(Offset(width * 0.48f, centerY)) }
        val imgBeforeBoundary = canvas.captureToImage().toPixelMap()
        val xBefore = assertIndicatorNear(imgBeforeBoundary, idle, maxX * 0.48f)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[0]))

        // Just past midpoint boundary (0.50): readout switches to nearest point 1.
        canvas.performTouchInput { moveTo(Offset(width * 0.52f, centerY)) }
        val imgAfterBoundary = canvas.captureToImage().toPixelMap()
        val xAfter = assertIndicatorNear(imgAfterBoundary, idle, maxX * 0.52f)
        assertTrue("Indicator should advance across boundary", xAfter > xBefore)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[1]))

        // Out-of-bounds clamping on right and left edges.
        canvas.performTouchInput { moveTo(Offset(width + 40f, centerY)) }
        val imgRight = canvas.captureToImage().toPixelMap()
        assertIndicatorNear(imgRight, idle, maxX)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[1]))

        canvas.performTouchInput { moveTo(Offset(-40f, centerY)) }
        val imgLeft = canvas.captureToImage().toPixelMap()
        assertIndicatorNear(imgLeft, idle, 0f)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[0]))

        // Release restores hidden state.
        canvas.performTouchInput { up() }
        canvas.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        val released = canvas.captureToImage().toPixelMap()
        assertEquals("Indicator, dot, and tooltip should hide on release", 0, countChangedPixels(released, idle))
    }

    @Test
    fun tooltipDragHandlesMissingSampleWithinBucketWithoutFakePoint() {
        val tips = listOf("12/1 · 140.0", "12/2 · —", "12/3 · 138.0")
        rule.setContent {
            TrendHost(
                values = listOf(140f, Float.NaN, 138f),
                labels = listOf("2026-12-01", "2026-12-02", "2026-12-03"),
                tooltip = { i -> tips[i] }
            )
        }

        val canvas = rule.onNode(canvasMatcher, useUnmergedTree = true)
        val idle = canvas.captureToImage().toPixelMap()
        val maxX = (idle.width - 1).toFloat()

        canvas.performTouchInput { down(Offset(width * 0.35f, centerY)) }
        val img1 = canvas.captureToImage().toPixelMap()
        val x1 = assertIndicatorNear(img1, idle, maxX * 0.35f)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[1]))

        canvas.performTouchInput { moveTo(Offset(width * 0.65f, centerY)) }
        val img2 = canvas.captureToImage().toPixelMap()
        val x2 = assertIndicatorNear(img2, idle, maxX * 0.65f)
        assertTrue("Indicator should move within missing-value bucket", x2 > x1)
        assertTrue("Old indicator position should be cleared", indicatorCount(img2, idle, x1) < img2.height / 4)
        canvas.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tips[1]))

        canvas.performTouchInput { up() }
        canvas.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        val released = canvas.captureToImage().toPixelMap()
        assertEquals(0, countChangedPixels(released, idle))
    }
}
