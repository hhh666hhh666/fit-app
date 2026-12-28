package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ComboUnitDisplayTest {
    @get:Rule val ui = createComposeRule()

    @Test fun resolvedUnitsAndUnknownTemporaryAmountAreNotConfusedWithGrams() {
        val drink = json("foodId" to 7, "foodName" to "豆乳", "unit" to "ml", "grams" to 250)
        val rice = json("foodId" to 9, "foodName" to "米饭", "unit" to "g", "grams" to 150)
        val combo = json("items" to listOf(drink, rice))
        var snapshot by mutableStateOf(json("kcal" to 42))
        var saved: Pair<Double, Boolean>? = null
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ComboContents(combo)
                    FoodAmount(250.0, snapshot, "保存修改") { amount, portion -> saved = amount to portion }
                }
            }
        }
        ui.onNodeWithText("250ml").assertExists()
        ui.onNodeWithText("150g").assertExists()
        ui.onNodeWithText("250g", substring = true).assertDoesNotExist()
        ui.onNodeWithText("单位未记录", substring = true).assertExists()
        ui.onNodeWithText("保存修改").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(250.0 to false, saved)
            snapshot = json("kcal" to 42, "unit" to "ml")
        }
        ui.onNodeWithText("单位未记录", substring = true).assertDoesNotExist()
        ui.onNodeWithText("共 250ml  ·  105 大卡").assertExists()
    }

    @Test fun groupedSummariesRetainWarningsAndActionsTargetOnlyTheExpandedCombo() {
        val milk = json("foodId" to 7, "foodName" to "豆乳", "unit" to "ml", "grams" to 250)
        val rice = json("foodId" to 9, "foodName" to "米饭", "unit" to "g", "grams" to 150)
        val breakfast = json("id" to 1, "name" to "早餐", "totalKcal" to 205, "items" to listOf(milk, rice))
        val snack = json("id" to 2, "name" to "加餐", "totalKcal" to 75, "items" to listOf(json("foodName" to "旧食物")))
        var expanded by mutableStateOf<Long?>(null)
        var edited: Long? = null
        var deleting: Long? = null
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ComboListCard(
                        listOf(breakfast, snack), expanded, onExpand = { expanded = it },
                        onEdit = { edited = it.getLong("id") }, onDelete = { deleting = it.getLong("id") }
                    )
                }
            }
        }
        ui.onNodeWithText("早餐").assertTextContains("2 样 · 205 大卡").performClick()
        ui.onNodeWithText("250ml").assertExists()
        ui.onNodeWithText("编辑").performScrollTo().performClick()
        ui.onNodeWithText("加餐").assertTextContains("含 1 项已删").performScrollTo().performClick()
        ui.onNodeWithText("250ml").assertDoesNotExist()
        ui.onNodeWithText("来源已删除").assertExists()
        ui.onNodeWithText("删除").performScrollTo().performClick()
        ui.onNodeWithText("加餐").performScrollTo().performClick()
        ui.onNodeWithText("删除").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1L, edited)
            assertEquals(2L, deleting)
        }
    }

    @Test fun editorRechecksLateUnitWithoutDroppingUserInput() {
        val row = json("foodId" to 7L, "foodName" to "豆乳", "unit" to "ml", "grams" to 250)
        val draft = json("name" to "测试餐", "items" to listOf(row))
        val units = mutableStateMapOf<Long, String>()
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme { ComboEditor(app, draft, units) {} }
        }
        val save = ui.onNodeWithText("保存组合")
        ui.onNode(hasSetTextAction() and hasText("250")).performTextReplacement("175.5")
        save.assertIsEnabled()
        ui.runOnIdle { units[7L] = "g" }
        ui.onNodeWithText("单位冲突").assertExists()
        save.assertIsNotEnabled()
        ui.runOnIdle { units[7L] = "ml" }
        ui.onNodeWithText("单位冲突").assertDoesNotExist()
        ui.onNode(hasSetTextAction() and hasText("175.5")).assertExists()
        save.assertIsEnabled()
    }
}
