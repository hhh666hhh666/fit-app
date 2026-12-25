package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FoodEditorVisibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun energyFieldStaysAboveSaveBar() = checkEnergyField(390, 1f)
    @Test fun narrowLargeFontKeepsEnergyFieldVisible() = checkEnergyField(320, 1.5f)

    private fun checkEnergyField(width: Int, fontScale: Float) {
        var viewportHeight by mutableStateOf(250.dp)
        var kcal by mutableStateOf("")
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                FitTheme {
                    Column(Modifier.width(width.dp)) {
                        Column(Modifier.fillMaxWidth().height(viewportHeight).testTag("form")
                            .verticalScroll(rememberScrollState()).padding(horizontal = PageGutter)) {
                            Spacer(Modifier.height(96.dp))
                            Glass {
                                Label("每 100ml 营养", bold = true)
                                Line {
                                    Label("热量（大卡）", Modifier.weight(1f), size = 14)
                                    FoodEditorField(kcal, { kcal = it }, "—",
                                        Modifier.width(108.dp).testTag("energy"), numeric = true)
                                }
                                if (kcal.isNotBlank()) Label("每份换算", size = 12)
                            }
                            Spacer(Modifier.height(300.dp))
                        }
                        Box(Modifier.fillMaxWidth().testTag("saveBar").padding(14.dp)) {
                            Action("保存", Modifier.fillMaxWidth()) {}
                        }
                    }
                }
            }
        }

        val field = compose.onNodeWithTag("energy")
        val viewport = compose.onNodeWithTag("form")
        val footer = compose.onNodeWithTag("saveBar")
        field.assertIsNotFocused().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        val initial = field.getUnclippedBoundsInRoot()
        val top = viewport.getUnclippedBoundsInRoot().top
        assertTrue("测试应测量完整输入框", initial.bottom - initial.top >= 45.dp)
        // 模拟键盘使视口缩至输入框下缘以内，此时光标仍可见。
        compose.runOnIdle { viewportHeight = initial.bottom - top - 8.dp }
        field.performTextInput("3")
        val first = field.getUnclippedBoundsInRoot()
        val visible = viewport.getUnclippedBoundsInRoot()
        assertTrue("输入框应完整露出", first.top >= visible.top - 1.dp && first.bottom <= visible.bottom + 1.dp)
        assertTrue("不应把热量行滚到页首", first.bottom >= visible.bottom - 24.dp)
        assertTrue("固定保存栏不能覆盖输入框", first.bottom <= footer.getUnclippedBoundsInRoot().top + 1.dp)
        field.performTextInput("21")
        field.assertIsFocused().assertTextContains("321")
        assertEquals("继续输入时已可见的控件应保持位置", first.top.value, field.getUnclippedBoundsInRoot().top.value, 1f)
        compose.onNodeWithText("保存").assertIsDisplayed()
    }
}
