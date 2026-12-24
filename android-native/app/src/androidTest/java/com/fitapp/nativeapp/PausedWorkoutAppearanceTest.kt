package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpRect
import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PausedWorkoutAppearanceTest {
    @get:Rule val compose = createComposeRule()

    private data class Snapshot(
        val card: PixelMap,
        val complete: PixelMap,
        val pr: PixelMap,
        val weight: PixelMap,
        val title: PixelMap,
        val bounds: List<DpRect>
    )

    private fun renderMoveCard(initialEditable: Boolean, initialPaused: Boolean): Pair<() -> Unit, (Boolean, Boolean) -> Unit> {
        val move = Move(null, "卧推", "chest", sets = listOf(Lift("20", "5"), Lift("20", "5", done = true)))
        var editable by mutableStateOf(initialEditable)
        var paused by mutableStateOf(initialPaused)
        compose.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(PageGutter)) {
                    Box(Modifier.semantics { contentDescription = "测试组卡" }) {
                        SessionMoveCard(
                            app, move, active = 0, records = setOf(1), flash = null,
                            editable = editable, saved = true,
                            onChange = {}, onComplete = {}, onUndo = {}, editPlan = {},
                            paused = paused
                        )
                    }
                }
            }
        }
        return ({ compose.waitForIdle() }) to { nextEditable, nextPaused ->
            compose.runOnIdle {
                editable = nextEditable
                paused = nextPaused
            }
            compose.waitForIdle()
        }
    }

    private fun capture(node: SemanticsNodeInteraction): PixelMap =
        node.performScrollTo().captureToImage().toPixelMap()

    private fun snapshot(): Snapshot {
        val titleNode = compose.onNodeWithText("卧推")
        val completeNode = compose.onNodeWithContentDescription("完成第 1 组")
        val weightNode = compose.onNodeWithText("20")
        val repsNode = compose.onNodeWithText("5")
        val addNode = compose.onNodeWithText("加一组")
        val editNode = compose.onNodeWithText("编辑本次计划")
        val cardNode = compose.onNodeWithContentDescription("测试组卡")
        val prNode = compose.onNodeWithText("PR")
        val nodes = listOf(titleNode, completeNode, weightNode, repsNode, addNode, editNode)
        val card = capture(cardNode)
        val bounds = nodes.map { it.getUnclippedBoundsInRoot() }
        return Snapshot(
            card = card,
            complete = capture(completeNode),
            pr = capture(prNode),
            weight = capture(weightNode),
            title = capture(titleNode),
            bounds = bounds
        )
    }

    @Test fun pausedAppearanceDimsCardAndMarkersThenRestoresWithoutShiftingLayout() {
        val (settle, update) = renderMoveCard(initialEditable = true, initialPaused = false)
        settle()
        val active = snapshot()

        update(false, true)
        val paused = snapshot()
        assertEquals(active.bounds, paused.bounds)

        val activeCompleteSat = topSaturation(active.complete)
        val pausedCompleteSat = topSaturation(paused.complete)
        assertTrue("complete button should desaturate: $activeCompleteSat -> $pausedCompleteSat",
            pausedCompleteSat < activeCompleteSat * 0.55f)
        assertTrue("complete button color should shift visibly",
            meanChannelDelta(active.complete, paused.complete) > 0.08f)

        val activePrSat = topSaturation(active.pr)
        val pausedPrSat = topSaturation(paused.pr)
        assertTrue("PR marker should desaturate: $activePrSat -> $pausedPrSat",
            pausedPrSat < activePrSat * 0.6f)

        val activeBorderSat = borderSaturation(active.weight)
        val pausedBorderSat = borderSaturation(paused.weight)
        if (activeBorderSat > 0.25f) {
            assertTrue("weight border should desaturate: $activeBorderSat -> $pausedBorderSat",
                pausedBorderSat < activeBorderSat * 0.6f)
        }

        assertTrue("card pixels should change noticeably when paused",
            meanChannelDelta(active.card, paused.card) > 0.008f)
        assertTrue("paused title should stay legible",
            titleContrast(paused.title) >= 4.0f)

        update(true, false)
        val resumed = snapshot()
        assertEquals(active.bounds, resumed.bounds)
        assertTrue("card should restore cleanly",
            meanChannelDelta(active.card, resumed.card) < 0.015f)
        assertTrue("complete button should restore cleanly",
            meanChannelDelta(active.complete, resumed.complete) < 0.015f)
        assertTrue("complete saturation should restore cleanly",
            abs(topSaturation(resumed.complete) - activeCompleteSat) < 0.03f)
        assertTrue("PR saturation should restore cleanly",
            abs(topSaturation(resumed.pr) - activePrSat) < 0.04f)
        if (activeBorderSat > 0.25f) {
            assertTrue("weight border saturation should restore cleanly",
                abs(borderSaturation(resumed.weight) - activeBorderSat) < 0.04f)
        }
    }

    @Test fun briefBusyStateDoesNotDimCardOrMarkers() {
        val (settle, update) = renderMoveCard(initialEditable = true, initialPaused = false)
        settle()
        val active = snapshot()

        update(false, false)
        val busy = snapshot()
        assertEquals(active.bounds, busy.bounds)
        assertTrue("card must not dim during brief busy state",
            meanChannelDelta(active.card, busy.card) < 0.01f)
        assertTrue("complete button must not dim during brief busy state",
            meanChannelDelta(active.complete, busy.complete) < 0.01f)
        assertTrue("complete saturation must stay steady during brief busy state",
            abs(topSaturation(busy.complete) - topSaturation(active.complete)) < 0.02f)
        assertTrue("PR saturation must stay steady during brief busy state",
            abs(topSaturation(busy.pr) - topSaturation(active.pr)) < 0.02f)
        assertTrue("weight border saturation must stay steady during brief busy state",
            abs(borderSaturation(busy.weight) - borderSaturation(active.weight)) < 0.02f)
    }

    private fun saturation(c: Color): Float {
        val hi = maxOf(c.red, c.green, c.blue)
        val lo = minOf(c.red, c.green, c.blue)
        return if (hi <= 0f) 0f else (hi - lo) / hi
    }

    private fun topSaturation(map: PixelMap, fraction: Float = 0.1f): Float {
        val values = ArrayList<Float>(map.width * map.height)
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                values.add(saturation(map[x, y]))
            }
        }
        values.sortDescending()
        val count = maxOf(1, (values.size * fraction).toInt())
        return values.take(count).average().toFloat()
    }

    private fun borderSaturation(map: PixelMap): Float {
        val xStart = map.width / 3
        val xEnd = maxOf(xStart + 1, (map.width * 2) / 3)
        val strip = maxOf(2, map.height / 10)
        var best = 0f
        for (x in xStart until xEnd) {
            for (y in 0 until minOf(strip, map.height)) {
                best = maxOf(best, saturation(map[x, y]))
            }
            for (y in maxOf(0, map.height - strip) until map.height) {
                best = maxOf(best, saturation(map[x, y]))
            }
        }
        return best
    }

    private fun meanChannelDelta(a: PixelMap, b: PixelMap): Float {
        require(a.width == b.width && a.height == b.height) {
            "Image size mismatch: ${a.width}x${a.height} vs ${b.width}x${b.height}"
        }
        var sum = 0.0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                val p = a[x, y]
                val q = b[x, y]
                sum += abs(p.red - q.red) + abs(p.green - q.green) + abs(p.blue - q.blue)
            }
        }
        return (sum / (a.width * a.height * 3.0)).toFloat()
    }

    private fun luminance(c: Color): Float {
        fun linear(v: Float) = if (v <= 0.03928f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
        return 0.2126f * linear(c.red) + 0.7152f * linear(c.green) + 0.0722f * linear(c.blue)
    }

    private fun titleContrast(map: PixelMap): Float {
        var minL = 1f
        var maxL = 0f
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                val lum = luminance(map[x, y])
                if (lum < minL) minL = lum
                if (lum > maxL) maxL = lum
            }
        }
        return (maxL + 0.05f) / (minL + 0.05f)
    }
}
