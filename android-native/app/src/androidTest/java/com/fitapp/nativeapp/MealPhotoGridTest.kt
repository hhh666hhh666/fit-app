package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MealPhotoGridTest {
    @get:Rule val ui = createComposeRule()

    @Test fun photosFillFourSquaresBeforeTheAddButtonWraps() {
        val photos = listOf(41L, 17L, 53L, 6L).map { json("id" to it, "motion" to (it == 17L)) }
        var count by mutableIntStateOf(0)
        val opened = mutableListOf<Long>()
        var added = 0
        ui.setContent {
            FitTheme {
                Box(Modifier.fillMaxWidth().padding(horizontal = PageGutter).testTag("photo-grid")) {
                    MealPhotoGrid(photos.take(count), { opened.add(it) }, { added++ }) {}
                }
            }
        }
        val add = ui.onNodeWithContentDescription("再加几张照片")
        val empty = ui.onNodeWithText("拍照记录这一餐")
        fun photo(i: Int) = ui.onNodeWithContentDescription("查看餐照 $i", substring = true)
        add.assertDoesNotExist()
        empty.performClick()
        ui.runOnIdle { assertEquals(1, added); count = 2 }
        empty.assertDoesNotExist()
        ui.onNodeWithText("实况", useUnmergedTree = true).assertIsDisplayed()
        val second = photo(2).assertIsDisplayed().getUnclippedBoundsInRoot()
        val third = add.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(third.left > second.right)
        assertEquals(second.top.value, third.top.value, 1f)
        assertEquals(second.width.value, third.width.value, 1f)
        photo(2).performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf(17L), opened); count = 4 }

        val grid = ui.onNodeWithTag("photo-grid").getUnclippedBoundsInRoot()
        val row = (1..4).map { photo(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertEquals(grid.left.value, row.first().left.value, 1f)
        assertEquals(grid.right.value, row.last().right.value, 1f)
        assertTrue(row.zipWithNext().all { (a, b) -> a.right < b.left })
        for (cell in row) {
            assertEquals(second.width.value, cell.width.value, 1f)
            assertEquals(cell.width.value, cell.height.value, 1f)
            assertEquals(row.first().top.value, cell.top.value, 1f)
        }
        val next = add.getUnclippedBoundsInRoot()
        assertTrue(next.top > row.first().bottom)
        assertEquals(grid.left.value, next.left.value, 1f)
        add.performTouchInput { click() }
        ui.runOnIdle { assertEquals(2, added); assertEquals(listOf(17L), opened) }
    }

    @Test fun clearingTimeDoesNotCloseTheMealOrLeaveASecondCloseButton() {
        var time by mutableStateOf("08:00")
        var clearable by mutableStateOf(false)
        var closes = 0
        ui.setContent {
            FitTheme {
                Box(Modifier.fillMaxWidth().padding(horizontal = PageGutter)) {
                    MealHeading("2026-12-29", "breakfast", time, clearable, { closes++ }, { time = it })
                }
            }
        }
        val clear = ui.onNodeWithContentDescription("清除这一餐的时刻")
        val close = ui.onNodeWithContentDescription("关闭")
        clear.assertDoesNotExist()
        ui.runOnIdle { clearable = true }
        ui.onNodeWithText("清除").assertDoesNotExist()
        val clock = ui.onNodeWithText("08:00").assertIsDisplayed().getUnclippedBoundsInRoot()
        val x = clear.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(clock.right <= x.left && x.right <= close.getUnclippedBoundsInRoot().left)
        clear.performTouchInput { click() }
        ui.runOnIdle { assertEquals("", time); assertEquals(0, closes) }
        clear.assertDoesNotExist()
        close.assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, closes) }
    }
}
