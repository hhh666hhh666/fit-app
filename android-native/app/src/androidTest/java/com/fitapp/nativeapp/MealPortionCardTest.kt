package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MealPortionCardTest {
    @get:Rule val ui = createComposeRule()

    @Test fun regularKeepsAmountAndAddSideBySide() = checkCard(390, 1f, stacked = false)
    @Test fun narrowLargeTextKeepsInputOnItsOwnLine() = checkCard(320, 1.5f, stacked = true)

    @Test fun cancelPortionReturnsToSearchWithoutAdding() {
        val food = json("id" to 7L, "name" to "米饭", "unit" to "g", "kcal" to 110)
        var cancelled = false
        ui.setContent {
            FitTheme {
                FoodAmount(100.0, food, "添加", returnToSearch = { cancelled = true }) { _, _ ->
                    fail("取消不应提交份量")
                }
            }
        }
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertTrue(cancelled) }
    }

    @Test fun switchingUnitsDoesNotRoundTripThroughTheDisplayedFraction() {
        val drink = json("unit" to "ml", "portionGrams" to 300, "portionUnit" to "瓶", "kcal" to 45,
            "byPortion" to false)
        val saved = mutableListOf<Pair<Double, Boolean>>()
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FoodAmount(100.0, drink, "保存修改") { grams, portion -> saved.add(grams to portion) }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val save = ui.onNodeWithText("保存修改")
        field.assertTextContains("100")
        ui.onNodeWithText("瓶").performClick()
        field.assertTextContains("0.3333")
        save.performScrollTo().performClick()
        ui.onNodeWithText("ml").performScrollTo().performClick()
        field.assertTextContains("100")
        save.performScrollTo().performClick()
        ui.onNodeWithText("瓶").performScrollTo().performClick()
        field.performTextReplacement("0.5")
        save.performScrollTo().performClick()
        ui.runOnIdle { assertEquals(listOf(100.0 to true, 100.0 to false, 150.0 to true), saved) }
    }

    private fun checkCard(width: Int, scale: Float, stacked: Boolean) {
        val drink = json("id" to 6L, "name" to "豆乳", "unit" to "ml", "portionLabel" to "瓶",
            "portionGrams" to 250, "kcal" to 42, "protein" to 3.5, "carb" to 4, "fat" to 1.3)
        val saved = mutableListOf<Pair<Double, Boolean>>()
        var working by mutableStateOf(false)
        var cancelled = false
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)
            ) {
                FitTheme {
                    Column(Modifier.width((width - 40).dp).verticalScroll(rememberScrollState())) {
                        FoodAmount(250.0, drink, "添加", returnToSearch = { cancelled = true },
                            saving = working) { amount, portions ->
                            saved.add(amount to portions)
                            working = true
                        }
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val back = ui.onNodeWithText("取消")
        val add = ui.onNodeWithText("添加")
        val input = field.getUnclippedBoundsInRoot()
        val button = add.getUnclippedBoundsInRoot()
        assertTrue(ui.onNodeWithText("豆乳").getUnclippedBoundsInRoot().right <= back.getUnclippedBoundsInRoot().left)
        if (stacked) assertTrue(input.bottom <= button.top)
        else {
            assertTrue(input.right <= button.left)
            assertTrue(input.bottom > button.top && input.top < button.bottom)
        }
        ui.onNodeWithText("每100ml · 42 大卡 · 蛋白 3.5g").assertExists()
        ui.onNodeWithText("一瓶 250ml", substring = true).assertExists()
        // 份量行只展示换算。读屏仍能核对实际热量和营养，不影响已有记录的编辑。
        fun checkSummary(total: String, calories: String) {
            ui.onNodeWithText(total).assert(SemanticsMatcher("读屏保留热量和三项营养") {
                val detail = it.config[SemanticsProperties.StateDescription]
                detail.startsWith("$calories 大卡") && listOf("蛋白", "碳水", "脂肪").all { key -> key in detail }
            })
            ui.onNodeWithText("$calories 大卡", substring = true).assertDoesNotExist()
            ui.onNodeWithText("碳水", substring = true).assertDoesNotExist()
        }
        checkSummary("共 250ml", "105")
        ui.onNodeWithText("瓶").assertIsSelected()
        field.performScrollTo().performClick().performTextReplacement("0.5")
        checkSummary("共 125ml", "52.5")
        ui.onNodeWithText("ml").performScrollTo().performClick().assertIsSelected()
        field.assertTextContains("125")
        checkSummary("约 0.5 瓶", "52.5")
        ui.onNodeWithText("瓶").performScrollTo().performClick().assertIsSelected()
        field.assertTextContains("0.5")
        field.performTextReplacement("0")
        add.assertIsNotEnabled()
        field.performTextReplacement("0.5")
        add.performScrollTo().performClick()
        add.assertIsNotEnabled()
        back.assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(listOf(125.0 to true), saved)
            assertFalse(cancelled)
        }
    }
}
