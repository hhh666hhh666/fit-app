package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ComboEditorTest {
    @get:Rule val ui = createComposeRule()

    private fun show(draft: Obj, units: Map<Long, String> = emptyMap(), close: () -> Unit = {}) {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme { ComboEditor(app, draft, units, close) }
        }
    }

    private fun text(value: String) = ui.onNodeWithText(value)
    private fun field(value: String) = ui.onNode(hasSetTextAction() and hasText(value))
    private fun remove(name: String) = ui.onNodeWithContentDescription("移除$name")

    private fun sameLine(vararg nodes: SemanticsNodeInteraction) {
        val boxes = nodes.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        for ((left, right) in boxes.zipWithNext()) {
            assertTrue("控件重叠或顺序不对 $boxes", left.right <= right.left + 1.dp)
            assertEquals("控件没有垂直居中 $boxes", (left.top + left.bottom).value / 2,
                (right.top + right.bottom).value / 2, 1f)
        }
    }

    @Test fun nameAndPortionsStayInlineWithTheirLabels() {
        val bread = json("foodId" to 1, "foodName" to "全麦吐司", "unit" to "g", "grams" to 40)
        val milk = json("foodId" to 2, "foodName" to "原味豆乳", "unit" to "ml", "grams" to 250)
        show(json("id" to 3, "name" to "下午加餐", "items" to listOf(bread, milk)))
        text("编辑组合").assertIsDisplayed()
        sameLine(text("组合名"), field("下午加餐"))
        sameLine(text("全麦吐司"), field("40"), text("g"), remove("全麦吐司"))
        sameLine(text("原味豆乳"), field("250"), text("ml"), remove("原味豆乳"))
        remove("原味豆乳").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val add = text("添加食物").performScrollTo().assertHasClickAction().getUnclippedBoundsInRoot()
        val save = text("保存").assertIsDisplayed().assertIsEnabled().getUnclippedBoundsInRoot()
        assertTrue(add.bottom <= save.top)
        assertEquals(add.left.value, save.left.value, 1f)
        assertEquals(add.right.value, save.right.value, 1f)
    }

    @Test fun newComboKeepsUnsavedNameUntilDiscardConfirmed() {
        var closed = 0
        show(Obj()) { closed++ }
        text("新建组合").assertIsDisplayed()
        text("还没有添加食物").assertIsDisplayed()
        text("如：减脂早餐").assertIsDisplayed()
        val name = "餐".repeat(64)
        ui.onNode(hasSetTextAction()).performTextReplacement(name + "末尾")
        field(name).assertExists()
        text("保存").assertIsNotEnabled()
        val close = ui.onNodeWithContentDescription("关闭")
        fun requestDiscard() {
            close.assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(0, closed) }
            val title = text("放弃未保存的改动？")
            ui.waitUntil(5000) { title.isDisplayed() }
            title.assertIsDisplayed()
        }
        requestDiscard()
        text("取消").performClick()
        ui.waitUntil(5000) { field(name).isDisplayed() && close.isDisplayed() }
        field(name).assertIsDisplayed()
        ui.runOnIdle { assertEquals(0, closed) }
        requestDiscard()
        text("放弃").performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun changingOnlyAnAmountStillRequiresConfirmationAndRevertingItClosesCleanly() {
        val item = json("foodId" to 1, "foodName" to "豆乳", "unit" to "ml", "grams" to 250)
        var closed = 0
        show(json("id" to 5, "name" to "早餐", "items" to listOf(item))) { closed++ }
        val close = ui.onNodeWithContentDescription("关闭")
        field("250").performTextReplacement("125")
        field("125").assertExists()
        close.performClick()
        ui.waitUntil(5000) { text("放弃未保存的改动？").isDisplayed() }
        ui.runOnIdle { assertEquals(0, closed) }
        text("取消").performClick()
        ui.waitUntil(5000) { field("125").isDisplayed() }
        field("125").performTextReplacement("250.0")
        field("250.0").assertExists()
        close.performClick()
        ui.runOnIdle { assertEquals(1, closed) }
        text("放弃未保存的改动？").assertDoesNotExist()
    }

    @Test fun invalidSourcesAndAmountsBlockSaveAndRemoveOnlyTheRequestedRow() {
        val deleted = json("foodName" to "旧食物", "grams" to 90)
        val conflict = json("foodId" to 7, "foodName" to "豆乳", "unit" to "ml", "grams" to 250)
        val unknown = json("foodId" to 8, "foodName" to "米饭", "grams" to 150)
        val draft = json("name" to "午餐", "items" to listOf(deleted, conflict, unknown))
        show(draft, mapOf(7L to "g"))
        text("已下架，请先移除").assertExists()
        field("90").assertDoesNotExist()
        text("单位冲突").assertExists()
        text("请移除后重新选择该食物").assertExists()
        text("单位未记录").assertExists()
        text("保存").assertIsNotEnabled()
        remove("豆乳").performScrollTo().performClick()
        text("单位冲突").assertDoesNotExist()
        text("保存").assertIsNotEnabled()
        remove("旧食物").performScrollTo().performClick()
        text("保存").assertIsEnabled()
        text("单位未记录").assertExists()
        text("g").assertDoesNotExist()
        field("150").performTextReplacement("0")
        text("保存").assertIsNotEnabled()
        field("0").performTextReplacement("10000")
        text("保存").assertIsNotEnabled()
        field("10000").performTextReplacement("125.5")
        text("保存").assertIsEnabled()
        field("午餐").performTextReplacement("  ")
        text("保存").assertIsNotEnabled()
        assertEquals(3, draft.arr("items").length())
        assertEquals(150, unknown.getInt("grams"))
    }

    @Test fun longDraftScrollsWithoutPushingSaveOrCloseOffscreen() {
        val rows = (1..20).map { json("foodId" to it, "foodName" to "食物$it", "grams" to it, "unit" to "g") }
        show(json("name" to "组合", "items" to rows))
        val save = text("保存").assertIsDisplayed()
        val bottom = save.getUnclippedBoundsInRoot().bottom
        field("20").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        field("20").performTextReplacement("125.5")
        field("125.5").performScrollTo().assertIsFocused().assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭").assertIsDisplayed()
        val add = text("添加食物").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val footer = save.assertIsDisplayed().assertIsEnabled().getUnclippedBoundsInRoot()
        assertTrue(add.bottom <= footer.top)
        assertTrue(footer.bottom <= bottom + 1.dp)
    }

    @Test fun largeTextLeavesRoomForAmountAndRemoveOnANarrowSheet() {
        val name = "高蛋白低糖原味豆乳超长食物名"
        val row = json("foodId" to 1, "foodName" to name, "grams" to "9999.99", "unit" to "ml")
        var removed: Int? = null
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                FitTheme {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        ComboEditItems(listOf(row), emptyMap(), emptySet(), true, { _, _ -> }, { removed = it })
                    }
                }
            }
        }
        sameLine(text(name), field("9999.99"), text("ml"), remove(name))
        text(name).assertWidthIsAtLeast(40.dp)
        remove(name).assertWidthIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(0, removed) }
    }
}
