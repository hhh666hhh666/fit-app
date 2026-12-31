package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BodyTrendTest {
    @get:Rule val ui = createComposeRule()

    @Test fun phoneUsesWholeCardForMonthAndHint() = checkCard(393, 1f)
    @Test fun largeTextKeepsTheDatesApartAndTheHintComplete() = checkCard(320, 1.6f)

    private fun checkCard(width: Int, scale: Float) {
        val overview = json("weightSeries" to listOf(
            json("date" to "2026-11-25", "weight" to 72.1),
            json("date" to "2026-12-15", "weight" to 69.9),
            json("date" to "2026-12-25", "weight" to 70.1)
        ))
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter)) {
                        BodyCards(overview, jin = true) {}
                    }
                }
            }
        }
        ui.onNodeWithText("144.2 → 140.2 斤").performScrollTo().assertIsDisplayed()
        val axes = listOf("145", "142", "139").map { ui.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(axes[0].bottom < axes[1].top && axes[1].bottom < axes[2].top)
        val dates = if (scale == 1f) listOf("11.25", "12.5", "12.15", "12.25") else listOf("11.25", "12.25")
        val ticks = dates.map { ui.onNodeWithText(it).getUnclippedBoundsInRoot() }
        ticks.zipWithNext().forEach { (a, b) ->
            assertTrue(a.right < b.left)
            assertEquals(a.top.value, b.top.value, 1f)
        }
        val hint = "同一天记多次取最小值 · 单指按住看数值 · 双指捏合缩放"
        val node = ui.onNodeWithText(hint).performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        node.assertTextFits(hint, layouts.single())
        if (scale == 1f) assertEquals(1, layouts.single().lineCount)
    }
}
