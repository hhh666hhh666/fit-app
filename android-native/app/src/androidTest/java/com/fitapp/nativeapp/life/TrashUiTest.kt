package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TrashUiTest {
    @get:Rule val ui = createComposeRule()

    private val session = json(
        "id" to 11, "type" to "session", "title" to "周末轻量恢复",
        "summary" to "12月26日 16:52 开始 · 已完成 2 组",
        "deletedAt" to "2026-12-26T16:53:18", "remainingDays" to 29
    )

    private fun layout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    @Test fun compactRowKeepsFullSummaryAndDeletionTimeInTheSheet() {
        var single by mutableStateOf<Obj?>(null)
        var action = ""
        ui.setContent {
            FitTheme {
                TrashRows(listOf(session), false, emptySet(), { single = it }, { _, _ -> error("意外进入多选") }) {
                    _, _ -> error("训练没有缩略图")
                }
                single?.let { row ->
                    TrashItemSheet(row, { single = null }) { action = it }
                }
            }
        }
        val summary = "没结束的训练 · 12月26日 16:52 开始 · 已完成 2 组"
        val title = layout("周末轻量恢复")
        assertEquals(FontWeight.Normal, title.layoutInput.style.fontWeight)
        assertEquals(1, title.lineCount)
        assertEquals(1, layout(summary).lineCount)
        assertEquals(FontWeight.Bold, layout("剩 29 天").layoutInput.style.fontWeight)
        ui.onNodeWithText("2026-12-26", substring = true).assertDoesNotExist()
        ui.onNodeWithText("周末轻量恢复").performClick()
        ui.onNodeWithText("删除时间 2026-12-26 16:53").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("永久删除").assertHasClickAction()
        ui.onNodeWithText("恢复").performScrollTo().performClick()
        ui.runOnIdle { assertEquals("恢复", action) }
    }

    @Test fun longPressAndTapSelectOnlyTheirOwnRowsWithLargeTextAndThumbnails() {
        val photo = json("id" to 12, "type" to "diary_photo", "hasThumb" to true,
            "title" to "12月26日 上传", "remainingDays" to 28)
        var selecting by mutableStateOf(false)
        var selected by mutableStateOf(emptySet<Long>())
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                FitTheme {
                    Box(Modifier.requiredWidth(260.dp)) {
                        TrashRows(listOf(session, photo), selecting, selected, open = { error("意外打开详情") },
                            toggle = { id, _ ->
                                selecting = true
                                selected = if (id in selected) selected - id else selected + id
                            }) { id, modifier -> Box(modifier.testTag("thumb-$id")) }
                    }
                }
            }
        }
        val first = ui.onNodeWithText("周末轻量恢复")
        val second = ui.onNodeWithText("12月26日 上传")
        first.performTouchInput { longClick() }
        first.assertIsOn()
        second.assertIsOff()
        val days = ui.onNodeWithText("剩 28 天", useUnmergedTree = true)
        val photoTitle = ui.onNodeWithText("12月26日 上传", useUnmergedTree = true)
        val photoType = ui.onNodeWithText("日记图片", useUnmergedTree = true)
        val thumb = ui.onNodeWithTag("thumb-12", useUnmergedTree = true)
        days.assertTextFits("剩 28 天", layout("剩 28 天"))
        assertEquals(1, layout("12月26日 上传").lineCount)
        assertTrue(thumb.getUnclippedBoundsInRoot().right <= photoTitle.getUnclippedBoundsInRoot().left)
        assertTrue(photoTitle.getUnclippedBoundsInRoot().bottom <= photoType.getUnclippedBoundsInRoot().top)
        assertTrue(photoTitle.getUnclippedBoundsInRoot().right <= days.getUnclippedBoundsInRoot().left)
        second.performClick().assertIsOn()
        first.performClick().assertIsOff()
        ui.runOnIdle { assertEquals(setOf(12L), selected) }
    }

    @Test fun filtersShowPlanAndScrollToFoodWithoutResettingTheSameCategory() {
        var category by mutableStateOf("全部")
        var enabled by mutableStateOf(true)
        val changes = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                FitTheme {
                    Box(Modifier.requiredWidth(352.dp).testTag("filters")) {
                        TrashFilters(category, enabled) {
                            category = it
                            changes += it
                        }
                    }
                }
            }
        }
        val end = ui.onNodeWithTag("filters").getUnclippedBoundsInRoot().right
        assertTrue(ui.onNodeWithText("计划").getUnclippedBoundsInRoot().right <= end)
        ui.onNodeWithText("全部").assertIsSelected().performClick()
        ui.onNodeWithText("食物").performScrollTo().performClick().assertIsSelected()
        ui.runOnIdle {
            assertEquals(listOf("食物"), changes)
            enabled = false
        }
        ui.onNodeWithText("动作").assertIsNotEnabled()
    }
}
