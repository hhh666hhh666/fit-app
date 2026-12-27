package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
}
