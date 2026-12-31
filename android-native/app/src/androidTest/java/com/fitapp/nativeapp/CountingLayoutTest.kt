package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Pure synthetic Compose component tests for eat-count UI. No network, storage, or device actions. */
class CountingLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun mealChoiceSheetShowsCurrentMealFirstAndCancels() {
        var picked = ""
        var dismissed = 0
        ui.setContent {
            FitTheme {
                MealChoiceSheet(activeMeal = "dinner", dismiss = { dismissed++ }) { picked = it }
            }
        }
        ui.onNodeWithText("加餐").assertIsDisplayed()
        val dinnerTop = ui.onNodeWithText("晚餐（现在）").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val breakfastTop = ui.onNodeWithText("早餐").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertTrue(dinnerTop < breakfastTop)
        ui.onNodeWithText("午餐").performClick()
        assertEquals("lunch", picked)
        ui.onNodeWithText("取消").assertIsDisplayed().performClick()
        assertEquals(1, dismissed)
    }

    @Test fun emptyCardTriggersAddFlow() {
        var adds = 0
        ui.setContent {
            FitTheme {
                Column(Modifier.width(340.dp)) {
                    CountEmptyCard { adds++ }
                }
            }
        }
        ui.onNodeWithText("选第一种要数的食物").assertIsDisplayed().performClick()
        ui.onNodeWithText("之后吃一个，点一下").assertIsDisplayed()
        assertEquals(1, adds)
    }

    @Test fun cardSeparatesPieceEditIncrementAndCardKcal() {
        var item by mutableStateOf(
            CountFood(json("name" to "合成饺子", "kcal" to 200, "protein" to 10, "carb" to 20, "fat" to 8),
                count = 0, unit = "个", piece = null)
        )
        var pieceEdits = 0
        var longClicks = 0
        ui.setContent {
            FitTheme {
                Column(Modifier.width(360.dp)) {
                    CountCard(
                        item = item,
                        hueIndex = 0,
                        onIncrement = { delta -> item = item.copy(count = (item.count + delta).coerceAtLeast(0)); item.count },
                        onEditPiece = { pieceEdits++ },
                        onLongClick = { longClicks++ }
                    )
                    CountFooter(listOf(item).filter { it.count > 0 }) {}
                }
            }
        }
        ui.onNodeWithText("吃完了").assertIsNotEnabled()
        ui.onNodeWithText("一个多少 g？").assertIsDisplayed().performClick()
        assertEquals(1, pieceEdits)
        ui.onNodeWithContentDescription("合成饺子减一").assertIsNotEnabled()
        ui.onNodeWithText("吃一个，点一下").assertIsDisplayed()
        ui.onNodeWithContentDescription("合成饺子加一").performClick()
        ui.onNodeWithText("1个").assertIsDisplayed()
        ui.onNodeWithText("还没填重量").assertIsDisplayed()
        ui.onNodeWithText("仅合计已核对重量的食物").assertIsDisplayed()
        ui.onNodeWithText("吃完了").assertIsEnabled()
        ui.runOnIdle { item = item.copy(piece = 20.0) }
        ui.onNodeWithText("一个 20g").assertIsDisplayed()
        ui.onNodeWithText("共 20g").assertIsDisplayed()
        // Footer keeps the single "40 大卡" node; card kcal splits number and unit to avoid ambiguity.
        ui.onNodeWithText("40 大卡").assertIsDisplayed()
        ui.onNodeWithText("40").assertIsDisplayed()
        ui.onNodeWithText("大卡").assertIsDisplayed()
        ui.onNodeWithContentDescription("合成饺子减一").assertIsEnabled().performClick()
        ui.onNodeWithText("0个").assertIsDisplayed()
        assertEquals(0, longClicks)
    }

    @Test fun cardAddRowAndFooterStayUsableOnNarrowLargeFont() {
        var count by mutableIntStateOf(123)
        var adds = 0
        var undos = 0
        var finished = 0
        ui.setContent {
            val base = LocalDensity.current
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(base.density, 1.5f)) {
                    val food = CountFood(
                        json("name" to "合成零食", "kcal" to 100, "protein" to 4, "carb" to 12, "fat" to 3),
                        count = count, unit = "独立包装", piece = 10.0
                    )
                    Column(Modifier.width(290.dp)) {
                        CountCard(
                            item = food,
                            hueIndex = 1,
                            onIncrement = { delta -> count += delta; count },
                            onEditPiece = {},
                            onLongClick = {}
                        )
                        CountAddRow(undoLabel = "撤销", onAdd = { adds++ }, onUndo = { undos++ })
                        CountFooter(listOf(food)) { finished++ }
                    }
                }
            }
        }
        ui.onNodeWithText("123独立包装").assertIsDisplayed()
        ui.onNodeWithContentDescription("合成零食加一").assertIsDisplayed().performClick()
        ui.onNodeWithText("124独立包装").assertIsDisplayed()
        ui.onNodeWithText("再数一种").assertIsDisplayed().performClick()
        ui.onNodeWithText("撤销").assertIsDisplayed().performClick()
        ui.onNodeWithText("吃完了").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, adds)
        assertEquals(1, undos)
        assertEquals(1, finished)
    }

    @Test fun footerPlacesFinishBesideTotalsAtRegularWidth() {
        val food = CountFood(
            json("name" to "合成食物", "kcal" to 100, "protein" to 5, "carb" to 10, "fat" to 2),
            count = 1, unit = "个", piece = 80.0
        )
        ui.setContent {
            FitTheme {
                Box(Modifier.width(390.dp)) {
                    CountFooter(listOf(food)) {}
                }
            }
        }
        val total = ui.onNodeWithText("80 大卡").assertIsDisplayed().getUnclippedBoundsInRoot()
        val finish = ui.onNodeWithText("吃完了").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(finish.left >= total.right)
    }
}
