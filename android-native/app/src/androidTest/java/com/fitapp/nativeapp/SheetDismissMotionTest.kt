package com.fitapp.nativeapp

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SheetDismissMotionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun planPickerHandleSlidesPastTheNavigationBar() {
        checkDismiss(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)) { close ->
            Sheet("选择训练计划", close, compactClose = true) {
                Spacer(Modifier.height(260.dp))
            }
        }
    }

    @Test fun mealChoiceSlidesPastTheNavigationBarWithoutChoosingAMeal() {
        checkDismiss(hasText("晚餐（现在）")) { close ->
            MealChoiceSheet("dinner", close) { fail("下滑不应选择餐次") }
        }
    }

    private fun checkDismiss(leading: SemanticsMatcher, panel: @Composable (() -> Unit) -> Unit) {
        var visible by mutableStateOf(true)
        var closes = 0
        ui.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
        ui.setContent {
            FitTheme {
                Box(Modifier.fillMaxSize().testTag("screen")) {
                    if (visible) panel { closes++; visible = false }
                }
            }
        }
        val bottom = ui.onNodeWithTag("screen").fetchSemanticsNode().size.height.toFloat()
        val first = ui.onNode(leading).assertIsDisplayed()
        val start = first.fetchSemanticsNode().positionInRoot.y
        val tolerance = with(ui.density) { 2.dp.toPx() }
        ui.mainClock.autoAdvance = false
        try {
            first.performTouchInput { swipe(center, center + Offset(0f, 110.dp.toPx()), 320) }
            // 需要未裁切的坐标。即使遮罩已经淡出，底栏区域仍可能露出手柄或第一行。
            val positions = mutableListOf<Float>()
            for (frame in 1..40) {
                ui.mainClock.advanceTimeByFrame()
                val node = ui.onAllNodes(leading).fetchSemanticsNodes().singleOrNull() ?: break
                positions.add(node.positionInRoot.y)
            }
            assertTrue("松手后没有继续下滑 $positions",
                positions.distinct().size >= 3 && positions.first() > start)
            assertTrue("收起时发生回跳 $positions", positions.zipWithNext().all { (a, b) -> a <= b + 1f })
            assertTrue("未滑出窗口底边 $bottom，轨迹 $positions", positions.last() >= bottom - tolerance)
            first.assertDoesNotExist()
            ui.runOnIdle { assertEquals(1, closes) }
        } finally { ui.mainClock.autoAdvance = true }
    }
}
