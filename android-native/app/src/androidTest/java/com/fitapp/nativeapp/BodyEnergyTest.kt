package com.fitapp.nativeapp

import androidx.compose.runtime.CompositionLocalProvider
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

class BodyEnergyTest {
    @get:Rule val ui = createComposeRule()

    private fun show(energy: Obj, scale: Float, dismiss: () -> Unit) {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    BodyEnergySheet(energy, dismiss)
                }
            }
        }
    }

    private fun textBounds(text: String) = ui.onNodeWithText(text, useUnmergedTree = true).run {
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        assertTextFits(text, layouts.single())
        getUnclippedBoundsInRoot()
    }

    @Test fun fiveAlignedRowsUseReportedValuesAndFirstRowRevealsTheCalculation() {
        var closed = 0
        show(json("complete" to true, "weightKg" to 70.1, "weightAt" to "2026-01-02T19:03:00",
            "heightCm" to 178, "age" to 29, "sex" to "male", "bmr" to 1674, "activityLevel" to "light",
            "activityFactor" to 1.35, "baseKcal" to 2260, "trainingKcal" to 310, "totalKcal" to 2570),
            scale = 1f) { closed++ }

        ui.onNodeWithText("今日消耗怎么算的").assertIsDisplayed()
        val rows = listOf(
            "基础代谢" to "1674 大卡",
            "× 生活活动系数" to "1.35（经常走动）",
            "= 基础消耗" to "2260 大卡",
            "+ 今日训练消耗" to "310 大卡",
            "= 今日总消耗" to "2570 大卡"
        ).map { (key, value) ->
            val label = textBounds(key)
            val number = textBounds(value)
            assertTrue(key, label.right < number.left && number.top < label.bottom && label.top < number.bottom)
            number
        }
        rows.zipWithNext().forEach { (above, below) ->
            assertTrue(above.bottom < below.top)
            assertEquals(above.right.value, below.right.value, .5f)
        }
        val note = textBounds("按 Mifflin-St Jeor：体重 70.1 kg · 身高 178 cm · 年龄 29 · 男")
        assertTrue(rows[0].bottom < note.top && note.bottom < rows[1].top)
        ui.onNodeWithText("所以训练消耗是单独加上去的，不会重复计算。", substring = true).assertExists()
        ui.onNodeWithText("体重取身体档案里最新一条（1月2日），换体重后数字会跟着变。").assertExists()

        val formula = "10 × 70.1 kg + 6.25 × 178 cm − 5 × 29 岁 + 5 ≈ 1674 大卡"
        ui.onNodeWithText(formula).assertDoesNotExist()
        val first = ui.onNodeWithText("基础代谢").assertHasClickAction()
        first.performClick()
        ui.onNodeWithText(formula).assertIsDisplayed()
        ui.onNodeWithText("基础代谢 1674 × 活动系数 1.35 = 2260 大卡").assertExists()
        ui.onNodeWithText("2260 + 310 = 2570 大卡").assertExists()
        ui.onNodeWithText("分步四舍五入", substring = true).assertExists()
        first.performClick()
        ui.onNodeWithText(formula).assertDoesNotExist()
        ui.onNodeWithText("知道了").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun largeTextKeepsStepsAndZeroTrainingReachableWithoutInventingAWeightDate() {
        var closed = 0
        show(json("complete" to true, "weightKg" to 60, "heightCm" to 168, "sex" to "female", "age" to 30,
            "bmr" to 1339, "activityLevel" to "active", "activityFactor" to "1.50", "baseKcal" to 2009,
            "trainingKcal" to 0, "totalKcal" to 2009), scale = 1.8f) { closed++ }

        val note = "按 Mifflin-St Jeor：体重 60 kg · 身高 168 cm · 年龄 30 · 女"
        textBounds(note)
        ui.onNodeWithText(note).performClick()
        val formula = "10 × 60 kg + 6.25 × 168 cm − 5 × 30 岁 − 161 ≈ 1339 大卡"
        ui.onNodeWithText(formula).performScrollTo().assertIsDisplayed()
        textBounds(formula)
        textBounds("1.5（体力工作）")
        ui.onNodeWithText("0 大卡").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("体重取身体档案里最新一条，换体重后数字会跟着变。").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("知道了").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithContentDescription("关闭").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }
}
