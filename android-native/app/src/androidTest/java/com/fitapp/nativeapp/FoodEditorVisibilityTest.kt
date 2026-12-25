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
                                    // 编辑语义节点位于内边距之内。用无额外尺寸的父布局测量整个输入框。
                                    Box(Modifier.testTag("energyFrame")) {
                                        FoodEditorField(kcal, { kcal = it }, "—",
                                            Modifier.width(108.dp), numeric = true)
                                    }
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

        val field = compose.onNode(hasSetTextAction())
        val frame = compose.onNodeWithTag("energyFrame")
        val viewport = compose.onNodeWithTag("form")
        val footer = compose.onNodeWithTag("saveBar")
        field.assertIsNotFocused().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        val initial = frame.getUnclippedBoundsInRoot()
        val top = viewport.getUnclippedBoundsInRoot().top
        assertTrue("测试应测量完整输入框，实际 $initial", initial.bottom - initial.top >= 45.dp)
        // 模拟键盘使视口缩至输入框下缘以内，此时光标仍可见。
        compose.runOnIdle { viewportHeight = initial.bottom - top - 8.dp }
        field.performTextInput("3")
        val first = frame.getUnclippedBoundsInRoot()
        val visible = viewport.getUnclippedBoundsInRoot()
        assertTrue("输入框 $first 应完整露出在视口 $visible 内",
            first.top >= visible.top - 1.dp && first.bottom <= visible.bottom + 1.dp)
        assertTrue("不应把热量行滚到页首", first.bottom >= visible.bottom - 24.dp)
        assertTrue("固定保存栏不能覆盖输入框", first.bottom <= footer.getUnclippedBoundsInRoot().top + 1.dp)
        field.performTextInput("21")
        field.assertIsFocused().assertTextContains("321")
        val last = frame.getUnclippedBoundsInRoot()
        assertEquals("继续输入时已可见的控件应保持位置", first.top.value, last.top.value, 1f)
        assertTrue("连续输入后输入框 $last 应完整露出在视口 $visible 内",
            last.top >= visible.top - 1.dp && last.bottom <= visible.bottom + 1.dp)
        compose.onNodeWithText("保存").assertIsDisplayed()
    }
}
