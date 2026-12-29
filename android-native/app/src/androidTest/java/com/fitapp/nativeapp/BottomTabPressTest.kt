package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BottomTabPressTest {
    @get:Rule val ui = createComposeRule()

    @Test fun pressLeavesTheOutsideClearAndKeepsTheSelectedPill() {
        var current by mutableStateOf("profile")
        var changes = 0
        ui.setContent {
            FitTheme {
                BottomTabRow(current, Modifier.width(390.dp).height(62.dp).background(TabFrost)) {
                    changes++
                    current = it
                }
            }
        }

        val home = ui.onNodeWithText("首页").assertIsNotSelected()
        val log = ui.onNodeWithText("日志").assertIsNotSelected()
        // 半透明底栏透出渐变。先拍未选中状态，始终在同一个标签的同一坐标比较。
        val unselectedHome = home.captureToImage().toPixelMap()
        val unselectedLog = log.captureToImage().toPixelMap()
        ui.runOnIdle { current = "home" }
        home.assertIsSelected()
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        // 窄屏胶囊可能占满整列宽度。圆角外与胶囊内各取一点，避开图标和文字。
        for (tab in listOf(home, log)) {
            tab.assert(isTab).assertHasClickAction()
            val before = tab.captureToImage().toPixelMap()
            val outside = before.width / 20
            val inside = before.width / 5
            val mid = before.height / 2
            val corner = before.height / 7
            val base = if (tab === home) unselectedHome else unselectedLog
            if (before.width > before.height * 1.1f) assertEquals(base[outside, mid], before[outside, mid])
            assertEquals(base[outside, corner], before[outside, corner])
            if (tab === home) assertNotEquals(base[inside, mid], before[inside, mid])
            else assertEquals(base[inside, mid], before[inside, mid])
            tab.performTouchInput { down(center) }
            try {
                ui.mainClock.advanceTimeBy(240)
                val pressed = tab.captureToImage().toPixelMap()
                for (x in listOf(outside, inside, before.width - 1 - outside)) {
                    assertEquals("按住标签时底色发生变化 x=$x", before[x, mid], pressed[x, mid])
                    assertEquals("按住标签时圆角外出现灰块 x=$x", before[x, corner], pressed[x, corner])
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

    @Test fun onePillSlidesAcrossTheTrainingSlotAndReversesFromItsCurrentPosition() {
        var current by mutableStateOf("home")
        ui.setContent {
            FitTheme {
                Box(Modifier.width(275.dp).height(62.dp).background(Surface)
                    .bottomTabIndicator(current).testTag("track"))
            }
        }
        // 使用窄轨道单独观察绘制层。中央水平扫描线应始终只有一段胶囊，宽度正好一列。
        fun position(): Float {
            val pixels = ui.onNodeWithTag("track").captureToImage().toPixelMap()
            val ink = (0 until pixels.width).filter { pixels[it, pixels.height / 2].red < .975f }
            assertTrue("胶囊消失", ink.isNotEmpty())
            assertEquals("出现多段选中底色", ink.last() - ink.first() + 1, ink.size)
            assertEquals("胶囊宽度异常", pixels.width / 5f, ink.size.toFloat(), 2f)
            return (ink.first() + ink.last() + 1) / (2f * pixels.width)
        }
        fun move(to: String, millis: Long): Float {
            ui.runOnUiThread { current = to }
            ui.mainClock.advanceTimeBy(millis)
            return position()
        }

        assertEquals(.1f, position(), .005f)
        ui.mainClock.autoAdvance = false
        try {
            val outward = move("profile", 80)
            assertTrue("应正在横跨中钮，实际 $outward", outward in 0.4f..0.72f)
            val reversing = move("home", 16)
            assertEquals("改向瞬间跳到另一列", outward, reversing, .16f)
            ui.mainClock.advanceTimeBy(96)
            val returning = position()
            assertTrue("应从当前位置滑回，实际 $returning", returning > .11f && returning < outward)
            ui.mainClock.advanceTimeBy(224)
            assertEquals(.1f, position(), .005f)
            assertEquals(.3f, move("log", 320), .005f)
            val crossing = move("stats", 80)
            assertTrue("日志到统计应经过空列，实际 $crossing", crossing in 0.44f..0.61f)
            ui.mainClock.advanceTimeBy(240)
            assertEquals(.7f, position(), .005f)
            assertEquals(.9f, move("profile", 320), .005f)
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }
}
