package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LastSessionFadeTest {
    @get:Rule val ui = createComposeRule()

    @Test fun overviewFadesOnlyTheMovementContent() = checkFade(350, 1f)
    @Test fun narrowOverviewStillFadesBothColumnsAtLargeType() = checkFade(280, 1.35f)

    private fun checkFade(width: Int, scale: Float) {
        val last = json("id" to 4, "title" to "训练", "createdAt" to "2026-01-02T11:00:00", "calories" to 120)
        val detail = json("blocks" to listOf("卧推", "划船", "推举", "硬拉").mapIndexed { index, name ->
            json("name" to name, "metric" to "weight",
                "sets" to listOf(json("weight" to 15 + index * 5, "reps" to 5)))
        })
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState())) {
                        LastSession(last, detail, 0, true, false, 12.dp)
                    }
                }
            }
        }

        val card = ui.onNodeWithContentDescription("展开")
        val origin = card.fetchSemanticsNode().boundsInRoot.topLeft
        fun SemanticsNodeInteraction.area() = assertIsDisplayed().fetchSemanticsNode().boundsInRoot.translate(-origin)
        fun label(text: String) = ui.onNodeWithText(text, useUnmergedTree = true).area()
        val first = label("卧推")
        val name = label("划船")
        val value = label("20 kg × 5")
        val arrow = ui.onNodeWithContentDescription("展开", useUnmergedTree = true).area()
        val footer = label(sessionFooter(last))
        val folded = card.captureToImage().toPixelMap()
        val dp = ui.density.density
        assertEquals(folded.width / 2f, arrow.center.x, dp)
        assertTrue(arrow.center.y in name.top..name.bottom && arrow.bottom <= footer.top)
        fun hasInk(box: Rect) = (box.top.roundToInt() until box.bottom.roundToInt()).any { y ->
            (box.left.roundToInt() until box.right.roundToInt()).any { x -> folded[x, y].red < .65f }
        }
        assertTrue("折叠箭头和消耗行应保持可见", hasInk(arrow) && hasInk(footer))
        card.performClick()
        val open = ui.onNodeWithContentDescription("收起").captureToImage().toPixelMap()
        assertEquals(name, label("划船"))
        assertEquals(value, label("20 kg × 5"))

        // 在同一张卡、同一坐标对照玻璃底，避开箭头、分隔线和字形。
        val blank = ((name.right + arrow.left) / 2).roundToInt()
        for (y in arrow.center.y.roundToInt() until arrow.bottom.roundToInt()) {
            val a = folded[blank, y]
            val b = open[blank, y]
            assertTrue("渐隐不应给玻璃底着色，y=$y",
                maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) < .015f)
        }

        // 由相邻两行中心距估算行底。只统计展开时清晰的笔画，用同位置对比度估算遮罩保留的比例。
        val bottom = name.center.y + (name.center.y - first.center.y) / 2
        fun retained(box: Rect, band: IntRange): Float {
            var ink = 0f
            var visible = 0f
            var expected = 0f
            for (y in band) {
                val alpha = ((bottom - y) / (36 * dp)).coerceIn(0f, 1f)
                for (x in box.left.roundToInt() until box.right.roundToInt()) {
                    val contrast = open[blank, y].red - open[x, y].red
                    if (contrast < .3f) continue
                    ink += contrast
                    visible += folded[blank, y].red - folded[x, y].red
                    expected += contrast * alpha
                }
            }
            assertTrue("展开后应有清晰笔画", ink > 0f)
            assertEquals("最后一行应在约 36 dp 内淡出", expected / ink, visible / ink, .14f)
            return visible / ink
        }
        for (box in listOf(name, value)) {
            val middle = box.center.y.roundToInt()
            val top = retained(box, box.top.roundToInt() until middle)
            val lower = retained(box, middle until box.bottom.roundToInt())
            assertTrue("笔画应向下渐隐，上半部 $top，下半部 $lower", top > lower + .08f)
        }
    }
}
