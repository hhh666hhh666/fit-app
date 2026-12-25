package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LogSelectionHeaderTest {
    @get:Rule val ui = createComposeRule()

    @Test fun regularHeaderKeepsOneRowAcrossPages() = checkHeader(393, 1f, stacked = false)
    @Test fun narrowLargeFontKeepsButtonsBelowCount() = checkHeader(320, 1.5f, stacked = true)

    private fun checkHeader(width: Int, fontScale: Float, stacked: Boolean) {
        var loaded by mutableStateOf((1L..10L).toSet())
        var selected by mutableStateOf(setOf(1L))
        var busy by mutableStateOf(false)
        val deletes = mutableListOf<Int>()
        var cancels = 0
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                FitTheme {
                    Column(Modifier.requiredWidth(width.dp)) {
                        LogSelectionHeader(selected.size, selected.containsAll(loaded), busy,
                            onToggleAll = { selected = selected.toggleScope(loaded) },
                            onDelete = { deletes += selected.size }, onCancel = { cancels++ })
                        Label("第一条记录")
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
        fun actions(all: Boolean) = listOf(if (all) "取消全选" else "全选", "删除", "取消").map(::bounds)
        val original = actions(false)
        val listTop = bounds("第一条记录").top
        original.forEach {
            assertTrue("各操作应有独立的 48dp 触控区，实际 $it",
                it.right - it.left >= 47.5.dp && it.bottom - it.top >= 47.5.dp)
            assertTrue(it.bottom <= listTop)
        }
        original.zipWithNext { a, b -> assertTrue(a.right < b.left && a.top == b.top) }
        fun checkLayout(count: Int, all: Boolean) {
            val label = bounds("已选 $count 项")
            val toggle = original.first()
            if (stacked) assertTrue(label.bottom <= toggle.top)
            else assertTrue(label.right <= toggle.left && label.top >= toggle.top && label.bottom <= toggle.bottom)
            assertEquals("选中 $count 项时操作热区发生变化", original, actions(all))
            assertEquals("选中 $count 项时列表起点发生变化", listTop, bounds("第一条记录").top)
        }

        checkLayout(1, false)
        ui.onNodeWithText("全选").performTouchInput { click() }
        checkLayout(10, true)
        ui.runOnIdle { loaded = (1L..51L).toSet() }
        checkLayout(10, false)
        ui.onNodeWithText("全选").performTouchInput { click() }
        checkLayout(51, true)
        ui.onNodeWithText("删除").assertIsEnabled().performClick()
        ui.onNodeWithText("取消全选").performTouchInput { click() }
        checkLayout(0, false)
        ui.onNodeWithText("删除").assertIsNotEnabled().performTouchInput { click() }
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle {
            assertEquals(listOf(51), deletes)
            assertEquals(1, cancels)
            busy = true
        }
        checkLayout(0, false)
        for (action in listOf("全选", "删除", "取消")) ui.onNodeWithText(action).assertIsNotEnabled()
    }
}
