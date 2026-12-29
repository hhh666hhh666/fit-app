package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class BottomTabPressTest {
    @get:Rule val ui = createComposeRule()

    @Test fun pressLeavesTheOutsideClearAndKeepsTheSelectedPill() {
        var current by mutableStateOf("首页")
        var changes = 0
        ui.setContent {
            FitTheme {
                Row(Modifier.width(156.dp).height(62.dp).background(TabFrost)) {
                    listOf("首页" to Glyph.Home, "日志" to Glyph.Log).forEach { (label, icon) ->
                        BottomTab(label, icon, current == label, Modifier.weight(1f)) {
                            changes++
                            current = label
                        }
                    }
                }
            }
        }

        val home = ui.onNodeWithText("首页").assertIsSelected()
        val log = ui.onNodeWithText("日志").assertIsNotSelected()
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        // 外列中心线的 5% 在胶囊外，20% 在胶囊内、图标与文字之外。
        for (tab in listOf(home, log)) {
            tab.assert(isTab).assertHasClickAction()
            val before = tab.captureToImage().toPixelMap()
            val outside = before.width / 20
            val inside = before.width / 5
            val mid = before.height / 2
            if (tab === home) assertNotEquals(before[outside, mid], before[inside, mid])
            else assertEquals(before[outside, mid], before[inside, mid])
            tab.performTouchInput { down(center) }
            try {
                ui.mainClock.advanceTimeBy(240)
                val pressed = tab.captureToImage().toPixelMap()
                for (x in listOf(outside, inside, before.width - 1 - outside)) {
                    assertEquals("按住标签时底色发生变化 x=$x", before[x, mid], pressed[x, mid])
                }
            } finally {
                tab.performTouchInput { up() }
            }
            ui.waitForIdle()
            assertEquals(if (tab === home) 0 else 1, changes)
        }
        home.assertIsNotSelected()
        log.assertIsSelected()
    }
}
