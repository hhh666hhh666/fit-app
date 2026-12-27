package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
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

    private fun render(width: Dp, scale: Float, counts: List<Int>, colors: List<Int> = counts) {
        fun summary(total: Int) = json("count" to total, "perDay" to total,
            "hours" to List(24) { if (it == 8) total else 0 })
        val stats = json("bristol" to counts, "color" to colors,
            "stool" to summary(counts.sum()), "urine" to summary(colors.sum()),
            "days" to listOf(json("stool" to counts.sum(), "urine" to colors.sum())),
            "from" to "2026-12-01", "to" to "2026-12-01")
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    // 对照真机列宽的测试必须使用原宽度，320dp 大字另验真实换行。
                    val frame = if (width == 393.dp) Modifier.requiredWidth(width) else Modifier.width(width)
                    Column(frame.verticalScroll(rememberScrollState()).padding(horizontal = PageGutter)) {
                        Glass(Modifier.testTag("stats")) { BowelStats(stats) }
                    }
                }
            }
        }
        val card = ui.onNodeWithTag("stats").getUnclippedBoundsInRoot()
        fun bounds(text: String) = visibleText(text).also {
            assertTrue(text, it.left >= card.left + CardInset - 0.5.dp && it.right <= card.right - CardInset + 0.5.dp)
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

    private fun visibleText(text: String) = ui.onNodeWithText(text).assertIsDisplayed().let { node ->
        val layouts = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(action?.invoke(layouts) == true)
        node.assertTextFits(text, layouts.single())
        node.getUnclippedBoundsInRoot()
    }

    private fun checkSummary(width: Dp, scale: Float, expected: String) {
        val info = json("count" to 4, "perDay" to .5, "avgIntervalHours" to 23.9)
        val stats = json("stool" to info, "urine" to info)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.requiredWidth(width).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter)) {
                        Glass { BowelStats(stats) }
                    }
                }
            }
        }
        val nodes = ui.onAllNodesWithText(expected)
        nodes.assertCountEquals(2)
        for (i in 0..1) {
            val node = nodes[i].assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(action?.invoke(layouts) == true)
            val layout = layouts.single()
            node.assertTextFits(expected, layout)
            assertEquals(expected.lines().size, layout.lineCount)
        }
        val left = nodes[0].getUnclippedBoundsInRoot()
        val right = nodes[1].getUnclippedBoundsInRoot()
        assertTrue(left.right <= right.left)
        assertEquals(left.top.value, right.top.value, .5f)
    }

    @Test fun phoneSummaryKeepsBothHourlyIntervalsOnOneLine() {
        checkSummary(393.dp, 1f, "平均每天 0.5 · 间隔 23.9 小时")
    }

    @Test fun narrowLargeFontBreaksOnlyBetweenCompleteSummaryPhrases() {
        checkSummary(320.dp, 1.5f, "平均每天 0.5\n间隔 23.9 小时")
    }

    @Test fun urineBarsUseTheTranslucentLunchColorAndStoolBarsStayOpaque() {
        val stats = json("days" to listOf(json("stool" to 1, "urine" to 1)))
        ui.setContent {
            FitTheme {
                Column(Modifier.background(Color.White).verticalScroll(rememberScrollState())) { BowelStats(stats) }
            }
        }
        val pixels = ui.onNodeWithContentDescription("大便1次 小便1次").performScrollTo().captureToImage().toPixelMap()
        fun checkAt(y: Int, expected: Color) {
            val color = pixels[pixels.width / 2, y]
            assertEquals(expected.red, color.red, 2f / 255f)
            assertEquals(expected.green, color.green, 2f / 255f)
            assertEquals(expected.blue, color.blue, 2f / 255f)
        }
        checkAt(pixels.height / 4, MealInks[1].copy(alpha = .6f).compositeOver(Color.White))
        checkAt(pixels.height * 3 / 4, MealInks[0])
    }

    @Test fun regularHeadingsKeepBothEmptyHints() {
        render(390.dp, 1f, List(7) { 0 })
        ui.onNodeWithText("还没填过形态").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("还没填过颜色").performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowLargeFontWrapsNotesAndKeepsBothDistributions() {
        render(320.dp, 1.5f, (1..7).toList())
        for (count in 1..7) ui.onAllNodesWithText("$count").assertCountEquals(2)
        ui.onNodeWithText("7 型").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("水样").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("红／粉").performScrollTo().assertIsDisplayed()
        val card = ui.onNodeWithTag("stats").getUnclippedBoundsInRoot()
        for ((key, name) in listOf("bristol" to "有裂纹的香肠状", "color" to "无色透明")) {
            val index = if (key == "bristol") 2 else 0
            ui.onNodeWithText(name).performScrollTo()
            val label = visibleText(name)
            val bar = ui.onNodeWithTag("$key-track-$index").getUnclippedBoundsInRoot()
            val count = ui.onAllNodesWithText("${index + 1}")[if (key == "bristol") 0 else 1].getUnclippedBoundsInRoot()
            assertTrue(label.right <= count.left && maxOf(label.bottom, count.bottom) <= bar.top)
            assertEquals((card.left + CardInset).value, bar.left.value, .5f)
            assertEquals((card.right - CardInset).value, bar.right.value, .5f)
        }
    }

    @Test fun regularDistributionsAlignColumnsAndScaleEachGroupIndependently() {
        val shapes = listOf(2, 0, 4, 8, 9, 12, 24)
        val colors = listOf(3, 6, 7, 10, 11, 13, 15)
        render(393.dp, 1f, shapes, colors)
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        fun track(key: String, index: Int) = ui.onNodeWithTag("$key-track-$index").getUnclippedBoundsInRoot()
        val right = ui.onNodeWithTag("stats").getUnclippedBoundsInRoot().right - CardInset
        val card = ui.onNodeWithTag("stats").getUnclippedBoundsInRoot()
        assertEquals(393f, (card.right - card.left + PageGutter * 2).value, 1f)
        val first = track("bristol", 0)
        ui.onNodeWithContentDescription("大便${shapes.sum()}次 小便${colors.sum()}次").assertExists()
        assertEquals(bounds("大便").top.value, bounds("小便").top.value, .5f)
        val day = bounds("每天几次").top
        val hour = bounds("一天里的钟点").top
        assertEquals((hour - day).value, (bounds("大便形态").top - hour).value, 1f)
        assertEquals(bounds("一颗颗的硬球").left.value, bounds("无色透明").left.value, .5f)
        assertTrue(bounds("1 型").right <= bounds("一颗颗的硬球").left)
        ui.onNodeWithText("7  红／粉").assertDoesNotExist()
        for ((key, counts) in listOf("bristol" to shapes, "color" to colors)) {
            counts.forEachIndexed { i, count ->
                val bar = track(key, i)
                val number = bounds(count.toString())
                assertEquals(first.left.value, bar.left.value, .5f)
                assertEquals(first.right.value, bar.right.value, .5f)
                assertEquals(right.value, number.right.value, .5f)
                assertTrue(bar.right <= number.left && bar.top >= number.top && bar.bottom <= number.bottom)
                if (i > 0) assertEquals(28f, (bar.top - track(key, i - 1).top).value, .5f)
                val fill = ui.onNodeWithTag("$key-fill-$i")
                if (count == 0) fill.assertDoesNotExist()
                else {
                    val painted = fill.getUnclippedBoundsInRoot()
                    assertEquals(bar.left.value, painted.left.value, .5f)
                    assertEquals((bar.right - bar.left).value * count / counts.max(), (painted.right - painted.left).value, .5f)
                }
            }
        }
    }
}
