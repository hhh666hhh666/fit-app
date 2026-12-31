package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MealSummaryTest {
    @get:Rule val ui = createComposeRule()
    private val save = "把这一餐存为组合"
    private val drink = json("id" to 12L, "foodId" to 7L, "foodName" to "豆乳", "grams" to 250,
        "portionGrams" to 250, "portionUnit" to "瓶", "time" to "10:30",
        "kcal" to 105, "carb" to 6.3, "protein" to 8.7, "fat" to 5)
    private val temporary = json("id" to 15L, "foodName" to "点心", "grams" to 50,
        "kcal" to 90, "carb" to 12, "protein" to 3, "fat" to 4)
    private val edited = mutableListOf<Long>()
    private var saves = 0
    private var selected by mutableStateOf<Set<Long>?>(null)

    @Composable
    private fun Summary(rows: List<Obj>, main: Boolean = true, enabled: Boolean = true) {
        val app = (LocalContext.current.applicationContext as FitApplication).app
        FitTheme {
            Column {
                MealSummary(app, rows, mapOf(7L to "ml"), main, enabled,
                    { edited.add(it) }, { saves++ }, selected, { selected = it })
            }
        }
    }

    @Test fun emptyOrUnlinkedMealsHaveNoComboAction() {
        var rows by mutableStateOf(emptyList<Obj>())
        ui.setContent { Summary(rows) }
        ui.onNodeWithText("还没有记录").assertIsDisplayed()
        ui.onNodeWithText("合计 0 大卡").assertIsDisplayed()
        ui.onNodeWithText(save).assertDoesNotExist()
        ui.runOnIdle { rows = listOf(temporary) }
        ui.onNodeWithText("还没有记录").assertDoesNotExist()
        ui.onNodeWithText("合计 90 大卡").assertIsDisplayed()
        ui.onNodeWithText("份量 50（单位未记录）", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText(save).assertDoesNotExist()
    }

    @Test fun recordedValuesAlignWithTheRowAndComboButtonSitsOutsideTheCard() {
        var enabled by mutableStateOf(true)
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = 390 }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                Column(Modifier.width(324.dp)) { Summary(listOf(drink), enabled = enabled) }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text, useUnmergedTree = true)
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.onNodeWithText("已记 1 项").assertDoesNotExist()
        val name = bounds("豆乳")
        val calories = bounds("105 大卡")
        val portion = bounds("1瓶 · 250ml")
        assertTrue(name.bottom <= portion.top && calories.left > portion.right)
        assertEquals(bounds("合计 105 大卡").right.value, calories.right.value, 1f)
        for ((key, text) in listOf("carb" to "碳水 6.3g", "protein" to "蛋白 8.7g", "fat" to "脂肪 5g")) {
            val value = bounds(text)
            val dot = ui.onNodeWithTag("nutrient-dot-$key", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(value.top >= portion.bottom && dot.right <= value.left)
        }
        val card = ui.onNodeWithTag("meal-summary").getUnclippedBoundsInRoot()
        val action = ui.onNodeWithText(save).assertHasClickAction()
        val button = action.getUnclippedBoundsInRoot()
        assertTrue(button.top > card.bottom && button.width < card.width)
        assertEquals((card.left + card.right).value, (button.left + button.right).value, 2f)
        ui.onNodeWithTag("meal-entry-12").performClick()
        action.performClick()
        ui.runOnIdle { assertEquals(listOf(12L), edited); assertEquals(1, saves); enabled = false }
        ui.onNodeWithText(save).assertDoesNotExist()
    }

    @Test fun snackLongPressAndTapsOnlyChangeSelection() {
        ui.setContent { Summary(listOf(drink, temporary), main = false) }
        ui.onNodeWithText("合计 195 大卡").assertIsDisplayed()
        ui.onNodeWithText("10:30", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val first = ui.onNodeWithTag("meal-entry-12")
        val second = ui.onNodeWithTag("meal-entry-15")
        first.performTouchInput { longClick() }
        first.assertIsSelected()
        ui.onNodeWithText(save).assertDoesNotExist()
        second.assertIsNotSelected().performClick().assertIsSelected()
        ui.runOnIdle { assertEquals(setOf(12L, 15L), selected) }
        first.performClick().assertIsNotSelected()
        ui.runOnIdle { assertEquals(setOf(15L), selected) }
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText(save).assertHasClickAction()
        ui.runOnIdle { assertNull(selected); assertTrue(edited.isEmpty()); assertEquals(0, saves) }
    }
}
