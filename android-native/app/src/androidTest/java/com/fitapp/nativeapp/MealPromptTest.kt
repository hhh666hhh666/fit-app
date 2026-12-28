package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.compose.ui.unit.height
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MealPromptTest {
    @get:Rule val ui = createComposeRule()

    @Test fun promptHistoryAndActionsAtStandardSize() = checkPrompt(1f)
    @Test fun promptHistoryAndActionsAtLargeFont() = checkPrompt(1.5f)

    @Test fun pendingRecognitionStillAllowsCancelWithoutPickingAgain() {
        var cancelled = false
        ui.setContent {
            FitTheme {
                Column {
                    MealPrompt("", {}, emptyList(), enabled = true, ready = false,
                        cancel = { cancelled = true }, recognize = { fail("排队中不应重复识别") }, notify = {})
                }
            }
        }
        ui.onNodeWithText("拍照识别").assertIsNotEnabled()
        ui.onNodeWithText("取消").assertIsEnabled().performClick()
        ui.runOnIdle { assertTrue(cancelled) }
    }

    private fun checkPrompt(scale: Float) {
        var hint by mutableStateOf("")
        var cancelled = false
        var recognized = false
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                FitTheme {
                    Column(Modifier.width(288.dp).testTag("mealPrompt")
                        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MealPrompt(hint, { hint = it }, listOf("橄榄油"), true, true,
                            { cancelled = true }, { recognized = true }, {})
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val container = ui.onNodeWithTag("mealPrompt").getUnclippedBoundsInRoot()
        assertTrue(field.getUnclippedBoundsInRoot().width >= container.width - 30.dp)
        ui.onNodeWithText("可估算饭菜或读取营养表。照片将上传识别，结果需自行核对。").assertExists()
        ui.onNodeWithText("如：这是半份；用的橄榄油；米饭只吃了一半").assertExists()
        field.performTextInput("半份\n米饭")
        ui.onNodeWithText("给 AI 一点提示（选填）").assertExists()
        ui.onNodeWithText("橄榄油").performScrollTo().performClick()
        field.assertTextContains("半份\n米饭\n橄榄油")
        val cancel = ui.onNodeWithText("取消")
        val submit = ui.onNodeWithText("拍照识别")
        val left = cancel.getUnclippedBoundsInRoot()
        val right = submit.getUnclippedBoundsInRoot()
        assertEquals(left.width.value, right.width.value, 1f)
        assertEquals(left.height.value, right.height.value, 1f)
        assertTrue(left.right <= right.left)
        cancel.performScrollTo().performClick()
        ui.runOnIdle { assertTrue(cancelled); assertFalse(recognized) }
    }
}
