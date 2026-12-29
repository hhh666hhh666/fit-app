package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CountingFooterTest {
    @get:Rule val ui = createComposeRule()

    private val milk = CountFood(
        json("name" to "原味豆乳", "unit" to "ml", "kcal" to 42, "protein" to 3.5, "carb" to 2.5, "fat" to 2),
        count = 1, unit = "瓶", piece = 250.0
    )

    @Test fun totalsRoundAfterSummingAndRollBackToDisabledZero() {
        var items by mutableStateOf(listOf(milk))
        var finished = 0
        ui.setContent {
            FitTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
                    Box(Modifier.width(360.dp)) { CountFooter(items) { finished++ } }
                }
            }
        }
        ui.onNodeWithText("105 大卡").assertIsDisplayed()
        ui.onNodeWithText("蛋白 8.8g · 碳水 6.3g · 脂肪 5g").assertIsDisplayed()
        ui.runOnIdle { items = listOf(milk.copy(count = 11)) }
        val total = ui.onNodeWithText("1155 大卡").assertIsDisplayed().getUnclippedBoundsInRoot()
        val macros = ui.onNodeWithText("蛋白 96g · 碳水 69g · 脂肪 55g").assertIsDisplayed().getUnclippedBoundsInRoot()
        val button = ui.onNodeWithText("吃完了").assertIsDisplayed().assertIsEnabled()
        val bounds = button.getUnclippedBoundsInRoot()
        assertTrue(total.bottom <= macros.top)
        assertTrue(macros.right < bounds.left && total.right < bounds.left)
        assertTrue(bounds.width >= 95.5.dp && bounds.height >= 49.5.dp)
        button.performClick()
        assertEquals(1, finished)
        ui.runOnIdle { items = emptyList() }
        ui.onNodeWithText("0 大卡").assertIsDisplayed()
        ui.onNodeWithText("蛋白 0g · 碳水 0g · 脂肪 0g").assertIsDisplayed()
        button.assertIsNotEnabled()
    }

    @Test fun partialWeightKeepsItsWarningAboveFinishAtLargeScale() {
        val missing = CountFood(json("name" to "未称重食物"), count = 2, unit = "个", piece = null)
        var clicked = 0
        ui.setContent {
            FitTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                    Box(Modifier.width(290.dp)) { CountFooter(listOf(milk, missing)) { clicked++ } }
                }
            }
        }
        ui.onNodeWithText("待补重量").assertIsDisplayed()
        val message = ui.onNodeWithText("仍有 1 项未填重量 · 已称部分约 105 大卡")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val finish = ui.onNodeWithText("吃完了").assertIsDisplayed().assertIsEnabled()
        assertTrue(message.bottom < finish.getUnclippedBoundsInRoot().top)
        ui.onNodeWithText("105 大卡").assertDoesNotExist()
        finish.performClick()
        assertEquals(1, clicked)
    }
}
