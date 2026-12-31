package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 仅使用隔离账号。止于照片来源弹层，草稿用合成响应校验，不选图、不调用识别服务。 */
class FoodRecognitionSheetTest : LocalAccountFixture() {
    // The library action has the same label as the submit button. The sheet body
    // is a vertical scroll container in its own window, not a platform AlertDialog.
    private val inSheet = hasAnyAncestor(hasScrollAction() and
        hasAnyDescendant(hasText("给 AI 一点提示（选填）")))
    private val placeholder = "如：表是按每份印的，一份 30g；这是无糖版"

    private fun openPrompt() {
        ui.onNodeWithText("拍照识别").assertIsDisplayed().performClick()
        waitForLabel("拍营养成分表")
        ui.onNodeWithText(placeholder).assertExists()
        ui.onNodeWithText("食物名称").assertDoesNotExist()
    }

    private fun backAtList() {
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("拍营养成分表") or hasText("添加照片")).fetchSemanticsNodes().isEmpty() &&
                ui.activity.hasWindowFocus()
        }
        ui.onNode(hasSetTextAction()).assertTextContains("豆乳")
        main { check(stack.last().route == "foods" && uploads.isEmpty()) }
    }

    @Test fun hintSheetAndPhotoSourceCancelKeepLibraryAndQuery() = fixture {
        main {
            check(Arr(pref("recognitionHints", "[]")).length() == 0)
            go("foods")
        }
        waitForLabel("拍照识别")
        ui.onNode(hasSetTextAction()).performTextReplacement("豆乳")
        openPrompt()
        val title = ui.onNodeWithText("拍营养成分表").assertIsDisplayed().getUnclippedBoundsInRoot()
        val sub = ui.onNodeWithText("拍包装上的营养成分表，识别后在确认页核对")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val close = ui.onNode(hasContentDescription("关闭") and hasClickAction())
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val heading = ui.onNodeWithText("给 AI 一点提示（选填）").assertIsDisplayed().getUnclippedBoundsInRoot()
        // 说明短时关闭按钮撑高标题行，说明换行时以文字底部为准。
        val headerBottom = maxOf(sub.bottom, close.bottom)
        with(ui.density) {
            assertEquals("标题与说明间距", 3.dp.roundToPx(), (sub.top - title.bottom).roundToPx())
            assertEquals("关闭按钮触控区高度", 48.dp.roundToPx(), close.height.roundToPx())
            assertEquals("提示区上内边距", 12.dp.roundToPx(), (heading.top - headerBottom).roundToPx())
        }
        ui.onNodeWithText("照片将发送给识别服务，结果需自行核对。").assertDoesNotExist()
        // 在输入和滚动前按外框测量，避免把文字的内边距算进控件间距。
        val field = ui.onNode(hasSetTextAction() and inSheet).assertIsDisplayed().assertIsEnabled().assertIsNotFocused()
        val cancel = ui.onNode(hasText("取消") and inSheet).assertIsDisplayed().assertIsEnabled()
        val submit = ui.onNode(hasText("拍照识别") and inSheet).assertIsDisplayed().assertIsEnabled()
        val box = field.getUnclippedBoundsInRoot()
        val left = cancel.getUnclippedBoundsInRoot()
        val right = submit.getUnclippedBoundsInRoot()
        assertEquals(left.width.value, right.width.value, 1f)
        assertTrue(left.right <= right.left)
        assertTrue(field.getUnclippedBoundsInRoot().width >= left.width + right.width - 30.dp)
        with(ui.density) {
            assertTrue(left.height.roundToPx() >= 48.dp.roundToPx() && right.height.roundToPx() >= 48.dp.roundToPx())
        }
        assertEquals(left.top.value, right.top.value, 1f)
        assertEquals(left.height.value, right.height.value, 1f)
        assertEquals(12f, (right.left - left.right).value, 1f)
        assertEquals(box.left.value, left.left.value, 1f)
        assertEquals(box.right.value, right.right.value, 1f)
        assertEquals(20f, (left.top - box.bottom).value, 2f)
        field.performTouchInput { click(centerLeft + androidx.compose.ui.geometry.Offset(5.dp.toPx(), 0f)) }
        field.assertIsFocused()
        field.performTextReplacement("每份 30g\n无糖版")
        field.assertTextContains("每份 30g\n无糖版")
        cancel.performScrollTo().performClick()
        backAtList()
        openPrompt()
        ui.onNodeWithContentDescription("关闭").performClick()
        backAtList()
        openPrompt()
        submit.performScrollTo().performClick()
        waitForLabel("添加照片")
        ui.onNodeWithText("拍营养成分表").assertDoesNotExist()
        ui.onNodeWithText("拍照").assertExists()
        ui.onNodeWithText("从相册选择").assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        backAtList()
    }

    @Test fun recognizedDraftOpensOnlyOnSuccessAndNeverReplacesEditsOnReturn() = fixture {
        val owner = main { go("foods"); stack.last() }
        waitForLabel("拍照识别")
        ui.onNode(hasSetTextAction()).performTextReplacement("豆乳")
        main {
            openRecognizedFood(owner, Obj())
            check(stack.last() == owner)
        }
        val response = json(
            "draft" to json("name" to "原味豆乳", "unit" to "ml", "kcal" to 38, "protein" to 3),
            "missing" to listOf("sodium"), "uncertain" to listOf("protein")
        )
        main { openRecognizedFood(owner, response) }
        waitForLabel("确认识别结果")
        ui.onNodeWithText("待补充 · 钠（mg）").assertExists()
        ui.onNodeWithText("待核对 · 蛋白质（g）").assertExists()
        ui.onNodeWithText("每 100ml").assertIsSelected()
        ui.onNode(hasSetTextAction() and hasText("原味豆乳")).performTextReplacement("已校对豆乳")
        main {
            val editor = stack.last()
            openRecognizedFood(owner, response)
            check(stack.last() == editor)
            go("food-edit")
        }
        waitForLabel("新增食物")
        ui.onAllNodes(hasSetTextAction() and isFocused()).assertCountEquals(0)
        ui.onNodeWithText("如：鸡胸肉（生）").assertExists()
        ui.onNodeWithText("已校对豆乳").assertDoesNotExist()
        main { back() }
        waitForLabel("确认识别结果")
        ui.onNode(hasSetTextAction() and hasText("已校对豆乳")).assertExists()
        main { back() }
        waitForLabel("拍照识别")
        backAtList()
        main { check((get("/foods/count") as Obj).optInt("mine", -1) == 0) }
    }
}
