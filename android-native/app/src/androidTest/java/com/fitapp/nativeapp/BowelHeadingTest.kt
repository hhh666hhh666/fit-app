package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BowelHeadingTest {
    @get:Rule val ui = createComposeRule()

    private fun render(width: Dp, scale: Float, counts: List<Int>) {
        val stats = json("bristol" to counts, "color" to counts)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width).verticalScroll(rememberScrollState()).padding(horizontal = PageGutter)) {
                        Glass(Modifier.testTag("stats")) { BowelStats(stats) }
                    }
                }
            }
        }
        val card = ui.onNodeWithTag("stats").getUnclippedBoundsInRoot()
        fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().let { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(action?.invoke(layouts) == true)
            val layout = layouts.single()
            assertFalse(text, layout.hasVisualOverflow)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            node.getUnclippedBoundsInRoot().also {
                assertTrue(text, it.left >= card.left + CardInset - 0.5.dp && it.right <= card.right - CardInset + 0.5.dp)
            }
        }
        fun checkHeading(title: String, note: String) {
            ui.onNodeWithText(note).performScrollTo()
            val heading = bounds(title)
            val hint = bounds(note)
            val wrapped = heading.bottom <= hint.top
            assertTrue(title, heading.right <= hint.left || wrapped)
            if (scale > 1f) assertTrue(title, wrapped)
        }
        checkHeading("大便形态", "（布里斯托分型，3–4 型最理想）")
        checkHeading("小便颜色", "（浅黄到黄最常见；持续偏深多喝水）")
    }

    @Test fun regularHeadingsKeepBothEmptyHints() {
        render(390.dp, 1f, List(7) { 0 })
        ui.onNodeWithText("还没填过形态").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("还没填过颜色").performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowLargeFontWrapsNotesAndKeepsBothDistributions() {
        render(320.dp, 1.5f, (1..7).toList())
        for (count in 1..7) ui.onAllNodesWithText("$count").assertCountEquals(2)
        ui.onNodeWithText("7  水样").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("7  红／粉").performScrollTo().assertIsDisplayed()
    }
}
