package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CardPressTest {
    @get:Rule val ui = createComposeRule()

    @Test fun cardShrinksWithoutDimmingAndAcceptsAnEdgePressDuringRelease() {
        var taps = 0
        val card = showCard { taps++ }
        val full = face()
        val before = card.captureToImage().toPixelMap()
        val x = before.width / 2
        val y = before.height / 2
        ui.mainClock.autoAdvance = false
        try {
            card.hold {
                assertEquals(full, card.fetchSemanticsNode().boundsInRoot)
                val scaled = face()
                assertEquals(full.width * .98f, scaled.width, .5f)
                assertEquals(full.height * .98f, scaled.height, .5f)
                val held = card.captureToImage().toPixelMap()
                assertEquals(before[x, y], held[x, y])
                assertNotEquals(before[0, y], held[0, y])
                assertNotEquals(before[x, 0], held[x, 0])
            }
            ui.mainClock.advanceTimeBy(64)
            val returning = face().width / full.width
            assertTrue("回弹中比例为 $returning", returning > .98f && returning < 1f)
            card.hold(atEdge = true) {
                assertEquals(full.width * .98f, face().width, .5f)
            }
            ui.mainClock.advanceTimeBy(208)
            assertEquals(full, face())
            assertEquals(before[0, y], card.captureToImage().toPixelMap()[0, y])
            ui.runOnIdle { assertEquals(2, taps) }
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun reducedMotionKeepsTheFullCardAndOnlyFadesWhileHeld() {
        var taps = 0
        val card = showCard(motion = false) { taps++ }
        val full = face()
        val before = card.captureToImage().toPixelMap()
        val x = before.width / 2
        val y = before.height / 2
        card.hold {
            val held = card.captureToImage().toPixelMap()
            assertEquals(full, face())
            assertTrue(held[x, y].red > before[x, y].red)
            assertEquals(held[x, y], held[0, y])
        }
        assertEquals(before[x, y], card.captureToImage().toPixelMap()[x, y])
        ui.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun leavingCombinedCardCancelsAndLongPressNeverAlsoOpens() {
        val events = mutableListOf<String>()
        val card = showCard(onLongClick = { events += "选择" }) { events += "打开" }
        val full = face()
        card.performTouchInput { down(center) }
        try {
            ui.mainClock.advanceTimeBy(128)
            assertEquals(full.width * .98f, face().width, .5f)
        } finally {
            card.performTouchInput {
                moveTo(Offset(centerX, height + 24.dp.toPx()))
                up()
            }
        }
        ui.mainClock.advanceTimeBy(208)
        assertEquals(full, face())
        ui.runOnIdle { assertTrue(events.isEmpty()) }
        card.performTouchInput { longClick() }
        ui.runOnIdle { assertEquals(listOf("选择"), events) }
        card.performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("选择", "打开"), events) }
    }

    @Test fun disabledCombinedCardIgnoresBothGesturesAndDoesNotShrink() {
        var calls = 0
        val card = showCard(enabled = false, onLongClick = { calls++ }) { calls++ }
        val full = face()
        card.assertIsNotEnabled().hold { assertEquals(full, face()) }
        card.performTouchInput { longClick() }
        ui.runOnIdle { assertEquals(0, calls) }
    }

    private fun showCard(
        motion: Boolean = true, enabled: Boolean = true,
        onLongClick: (() -> Unit)? = null, onClick: () -> Unit
    ): SemanticsNodeInteraction {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides motion) {
                    val action = if (onLongClick == null) {
                        Modifier.fitClick(PressStyle.Card, enabled = enabled, onClick = onClick)
                    } else Modifier.fitCombinedClick(press = PressStyle.Card, enabled = enabled,
                        onLongClick = onLongClick, onClick = onClick)
                    Box(Modifier.padding(24.dp).background(Surface)) {
                        Box(Modifier.size(224.dp, 144.dp).testTag("card").then(action).background(Ink)) {
                            Box(Modifier.matchParentSize().testTag("face"))
                        }
                    }
                }
            }
        }
        return ui.onNodeWithTag("card")
    }

    // 单独量绘制层内的子节点，外层点击区域应始终保持原尺寸。
    private fun face() = ui.onNodeWithTag("face", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun SemanticsNodeInteraction.hold(atEdge: Boolean = false, check: () -> Unit) {
        performTouchInput { down(if (atEdge) Offset(.5f, centerY) else center) }
        try {
            ui.mainClock.advanceTimeBy(128)
            check()
        } finally { performTouchInput { up() } }
    }
}
