package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FoodEditorControlsTest {
    @get:Rule val ui = createComposeRule()

    @Test fun regularGroupsKeepSelectionsAndEnergyPrecision() = checkControls(390, 1f)
    @Test fun narrowLargeTypeKeepsUnitsBesideAmount() = checkControls(320, 1.5f)

    private fun checkControls(width: Int, scale: Float) {
        var basis by mutableIntStateOf(1)
        var cooked by mutableIntStateOf(0)
        var kcal by mutableStateOf("42.125")
        var kj by mutableStateOf(false)
        var kjText by mutableStateOf("")
        val writes = mutableListOf<String>()
        var covers = 0
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)
            ) {
                FitTheme {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState()).padding(horizontal = PageGutter)) {
                        Glass {
                            FoodEditorOptions("数值基准", listOf("每 100g", "每 100ml"), basis) { basis = it }
                            FoodEditorOptions("生熟", listOf("未标", "生重", "熟重"), cooked) { cooked = it }
                        }
                        EmptyFoodCover { covers++ }
                        Glass {
                            FoodEnergyRow(kcal, kj, kjText, "待核对", editKcal = {
                                writes.add(it)
                                kcal = it
                            }) { next, text ->
                                kj = next
                                kjText = text
                            }
                        }
                    }
                }
            }
        }

        fun checkTrack(vararg labels: String) {
            val boxes = labels.map { ui.onNodeWithText(it).getUnclippedBoundsInRoot() }
            boxes.zipWithNext().forEach { (left, right) ->
                assertEquals(left.top.value, right.top.value, 1f)
                assertEquals(left.right.value, right.left.value, 1f)
            }
        }
        checkTrack("每 100g", "每 100ml")
        checkTrack("未标", "生重", "熟重")
        ui.onNodeWithText("每 100ml").assertIsSelected()
        ui.onNodeWithText("每 100g").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("熟重").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("未标").assertIsNotSelected()
        ui.onNodeWithText("每 100g").assertIsSelected()
        ui.onNodeWithText("选封面").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(1, covers) }

        val field = ui.onNode(hasSetTextAction())
        fun unit(name: String) = ui.onNodeWithContentDescription("切换热量单位，当前为$name")
        fun switch(from: String, to: String) {
            unit(from).performScrollTo().performClick()
            ui.onNodeWithText(to).performClick()
            unit(to).assertExists()
        }
        ui.onNodeWithText("待核对").assertExists()
        val number = field.performScrollTo().getUnclippedBoundsInRoot()
        val selector = unit("大卡").getUnclippedBoundsInRoot()
        assertTrue(number.right <= selector.left && number.bottom > selector.top && number.top < selector.bottom)
        switch("大卡", "千焦")
        field.assertTextContains("176.25")
        switch("千焦", "大卡")
        field.assertTextContains("42.125")
        ui.runOnIdle { assertTrue(writes.isEmpty()) }

        switch("大卡", "千焦")
        field.performScrollTo().performTextReplacement("418.40")
        field.assertTextContains("418.40")
        switch("千焦", "大卡")
        field.assertTextContains("100")
        ui.runOnIdle { assertEquals(listOf("100"), writes) }
    }
}
