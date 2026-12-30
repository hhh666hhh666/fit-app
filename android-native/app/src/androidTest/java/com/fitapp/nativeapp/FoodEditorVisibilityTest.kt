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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FoodEditorVisibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun energyFieldStaysAboveSaveBar() = checkEnergyField(390, 1f)
    @Test fun narrowLargeFontKeepsEnergyFieldVisible() = checkEnergyField(320, 1.5f)

    @Test fun customUnitFitsBelowFiveColumnGrid() = checkServingChoices(393, 1f, 5)
    @Test fun customUnitFitsWithNarrowLargeType() = checkServingChoices(320, 1.5f, 4)

    private fun checkServingChoices(width: Int, fontScale: Float, columns: Int) {
        var value by mutableStateOf("瓶")
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                FitTheme {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState()).padding(horizontal = PageGutter)) {
                        Glass { ServingChoices(value) { value = it } }
                    }
                }
            }
        }
        fun unit(label: String) = compose.onNodeWithText(label)
        val first = unit(foodUnits.first()).getUnclippedBoundsInRoot()
        val last = unit(foodUnits[columns - 1]).getUnclippedBoundsInRoot()
        assertEquals(first.top, last.top)
        assertTrue(last.bottom < unit(foodUnits[columns]).getUnclippedBoundsInRoot().top)
        val custom = unit("自定义")
        fun checkLabel() {
            custom.performScrollTo().assertIsDisplayed()
            val pill = custom.getUnclippedBoundsInRoot()
            assertTrue(pill.left == first.left && pill.right <= last.right)
            val text = compose.onNodeWithText("自定义", useUnmergedTree = true)
            val lines = mutableListOf<TextLayoutResult>()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
            val layout = lines.single()
            assertEquals(1, layout.lineCount)
            assertEquals("自定义".length, layout.getLineEnd(0, visibleEnd = true))
            assertFalse(layout.isLineEllipsized(0))
            assertTrue(layout.getLineRight(0) <= text.fetchSemanticsNode().boundsInRoot.width + 1f)
        }
        checkLabel()
        custom.performClick().assertIsSelected()
        checkLabel()
        compose.onNode(hasSetTextAction()).assertExists()
        unit("瓶").performScrollTo().performClick().assertIsSelected()
        custom.assertIsNotSelected()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    private fun checkEnergyField(width: Int, fontScale: Float) {
        var viewportHeight by mutableStateOf(250.dp)
        var kcal by mutableStateOf("")
        var kj by mutableStateOf(false)
        var kjText by mutableStateOf<String?>(null)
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
                                Label("主要营养（每 100ml，必填）", bold = true)
                                FoodRule()
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    FoodEnergyRow(kcal, kj, kjText, "", editKcal = { kcal = it }) { next, text ->
                                        kj = next
                                        kjText = text
                                    }
                                    val hint = nutrientHintLine("kcal", kcal, 250.0, "瓶", kj)
                                    if (hint.isNotBlank()) Label(hint, size = 12)
                                }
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
        val frame = compose.onNodeWithTag("food_energy_frame")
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
        val unit = compose.onNodeWithContentDescription("切换热量单位，当前为大卡")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("热量输入框和单位应在同一行且不重叠",
            last.right <= unit.left && last.top < unit.bottom && last.bottom > unit.top)
        assertTrue("热量单位必须完整可见", unit.right <= visible.right + 1.dp &&
            unit.top >= visible.top - 1.dp && unit.bottom <= visible.bottom + 1.dp)
        compose.onNodeWithText("保存").assertIsDisplayed()
    }
}
