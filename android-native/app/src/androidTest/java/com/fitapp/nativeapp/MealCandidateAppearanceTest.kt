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
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MealCandidateAppearanceTest {
    @get:Rule val ui = createComposeRule()

    private fun DpRect.centerY() = (top.value + bottom.value) / 2f
    private fun mark(name: String) =
        ui.onNodeWithTag(name, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test fun centeredSearchIconAndDistinctCountingHint() {
        var counting by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                var query by remember { mutableStateOf("") }
                MealSearch(query, counting) { query = it }
            }
        }
        fun checkHint(label: String) {
            val hint = ui.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals(hint.centerY(), mark("meal-search-icon").centerY(), .5f)
        }
        checkHint("搜索食物库")
        ui.runOnIdle { counting = true }
        checkHint("搜索食物")
        ui.onNode(hasSetTextAction()).performTextInput("豆乳")
        ui.onNodeWithContentDescription("清空").performClick()
        checkHint("搜索食物")
    }

    @Test fun dotsAlignToNutrientsAndPlusKeepsIndependentHitArea() {
        val food = json("name" to "西兰花", "cookState" to "cooked", "unit" to "g",
            "kcal" to 60, "carb" to 7, "protein" to 4, "fat" to 2)
        var added = 0
        var opened = 0
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = 390 }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                FitTheme {
                    Column(Modifier.width(324.dp)) {
                        FoodLibraryRow(app, food, "", onAdd = { added++ }) { opened++ }
                    }
                }
            }
        }
        for ((key, text) in listOf("carb" to "碳水", "protein" to "蛋白", "fat" to "脂肪")) {
            val label = ui.onNodeWithText(text, substring = true, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertEquals(label.centerY(), mark("nutrient-dot-$key").centerY(), .5f)
        }
        val add = ui.onNodeWithContentDescription("记一份西兰花")
        val hit = add.getUnclippedBoundsInRoot()
        val plus = mark("meal-add-mark")
        assertEquals(40f, hit.width.value, .5f)
        assertEquals(13.5f, plus.width.value, .5f)
        assertEquals(3f, plus.centerY() - hit.centerY(), .6f)
        ui.onNodeWithText("熟重", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("自定义", useUnmergedTree = true).assertIsDisplayed()
        add.performClick()
        ui.runOnIdle { assertEquals(1, added); assertEquals(0, opened) }
        ui.onNodeWithText("西兰花").performClick()
        ui.runOnIdle { assertEquals(1, added); assertEquals(1, opened) }
    }
}
