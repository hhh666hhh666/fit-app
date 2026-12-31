package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlanTargetSummaryTest {
    @get:Rule val ui = createComposeRule()

    private val row = Move(1, "哑铃单臂划船", "back", circuit = 1,
        sets = listOf("12", "10", "8").map { Lift("20", it) })

    private fun render(move: Move, width: Int, scale: Float) {
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)) {
                FitTheme {
                    Box(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter + CardInset)) {
                        PlanMoveSummary(0, move, live = false) {}
                    }
                }
            }
        }
    }

    private fun layout(node: SemanticsNodeInteraction, expected: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().also {
            // 语义段落可能比实际文字节点宽。逐行核实节点边界、可见末字符和内容。
            node.assertTextFits(it.layoutInput.text.text, it)
            assertEquals(expected, it.layoutInput.text.text.unformatted().removePrefix("目标 "))
        }
    }

    @Test fun standardWidthKeepsSingleArmRowAndItsWeightInline() {
        render(row, 392, 1f)
        val name = ui.onNodeWithText(row.name, useUnmergedTree = true)
        val badge = ui.onNodeWithText("循环A", useUnmergedTree = true)
        val target = ui.onNodeWithText("kg", substring = true, useUnmergedTree = true)
        assertEquals(1, layout(name, row.name).lineCount)
        val text = layout(target, row.targets().removePrefix("目标 "))
        assertEquals(1, text.lineCount)
        assertEquals("3 组 · 12/10/8 次 · 20 kg", text.layoutInput.text.text.unformatted())
        assertTrue(name.getUnclippedBoundsInRoot().right <= badge.getUnclippedBoundsInRoot().left)
        assertTrue(badge.getUnclippedBoundsInRoot().right <= target.getUnclippedBoundsInRoot().left)
    }

    @Test fun longTargetsUseTheNextLineBeforeCompressingTheName() = checkLongTargets(392, 1f)

    @Test fun narrowAndEnlargedTargetsKeepTheLastWeightAndUnitTogether() = checkLongTargets(300, 1.5f)

    private fun checkLongTargets(width: Int, scale: Float) {
        val move = row.copy(sets = List(20) { Lift((30 + it).toString() + ".25", (20 + it).toString()) })
        render(move, width, scale)
        val name = ui.onNodeWithText(row.name, useUnmergedTree = true)
        val muscle = ui.onNodeWithText("背", useUnmergedTree = true)
        val target = ui.onNodeWithText("kg", substring = true, useUnmergedTree = true)
        val text = layout(target, move.targets().removePrefix("目标 "))
        val raw = text.layoutInput.text.text
        assertEquals(1, layout(name, row.name).lineCount)
        assertTrue(target.getUnclippedBoundsInRoot().top >= muscle.getUnclippedBoundsInRoot().bottom)
        assertTrue(text.lineCount > 1)
        assertEquals(move.targets().removePrefix("目标 "), raw.unformatted().removePrefix("目标 "))
        for ((number, unit) in listOf("20" to "组", "39" to "次", "49.25" to "kg")) {
            val position = raw.indexOf(unit)
            val value = raw.lastIndexOf(number, startIndex = position)
            assertTrue(value >= 0)
            assertEquals(text.getLineForOffset(value), text.getLineForOffset(position + unit.lastIndex))
        }
    }

    private fun String.unformatted() = replace('\u00a0', ' ').replace("\u200b", "")
}
