package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PressDrawingTest {
    @get:Rule val ui = createComposeRule()

    @Test fun trainingChoiceButtonsKeepTheirBackgroundWhileHeld() {
        ui.setContent {
            FitTheme {
                Confirm("训练进行中", "中钮测试 · 已完成 1/2 组", {},
                    confirmText = "结束训练", dismissText = "继续上次", buttons = ConfirmButtons.TrainingChoice) {}
            }
        }
        checkButtonBackground("继续上次", "结束训练")
    }

    @Test fun endConfirmationButtonsKeepTheirBackgroundWhileHeld() {
        ui.setContent {
            FitTheme {
                Confirm("结束本次训练？", "已完成全部 2 组。\n结束后将保存到训练日志。", {},
                    confirmText = "保存并结束", dismissText = "取消", buttons = ConfirmButtons.TrainingEnd) {}
            }
        }
        checkButtonBackground("取消", "保存并结束")
    }

    private fun checkButtonBackground(vararg labels: String) {
        for (label in labels) {
            val button = ui.onNodeWithText(label).assertHasClickAction()
            val before = button.captureToImage().toPixelMap()
            button.performTouchInput { down(center) }
            try {
                ui.mainClock.advanceTimeBy(240)
                val held = button.captureToImage().toPixelMap()
                // 大字下五字按钮会占到左右八分之一处。只比较上下内边距，避开缩放的字形和描边。
                for (y in listOf(before.height / 8, before.height * 7 / 8)) {
                    for (x in listOf(before.width / 3, before.width / 2, before.width * 2 / 3)) {
                        assertEquals("$label 底色", CanvasBottom, before[x, y])
                        assertEquals("$label 按住", before[x, y], held[x, y])
                    }
                }
            } finally { button.performTouchInput { cancel() } }
        }
    }

    @Test fun rowPressLeavesCornersClearAndDoesNotLeakIntoNeighbor() {
        ui.setContent {
            FitTheme {
                Column(Modifier.background(Surface)) {
                    Box(Modifier.size(120.dp, 56.dp).testTag("row").fitCombinedClick(onLongClick = {}) {})
                    Box(Modifier.size(120.dp, 56.dp).testTag("next").fitClick {})
                }
            }
        }
        val next = ui.onNodeWithTag("next")
        val neighbor = next.captureToImage().toPixelMap()
        inspect("row") { before, held ->
            val x = before.width / 2
            val y = before.height / 2
            assertNotEquals(before[x, y], held[x, y])
            for (u in listOf(1, before.width - 2)) for (v in listOf(1, before.height - 2)) {
                assertEquals(before[u, v], held[u, v])
            }
            assertEquals(neighbor[x, y], next.captureToImage().toPixelMap()[x, y])
        }
    }

    @Test fun textFadesAndButtonScalesWithoutDarkeningTheirHitTargets() {
        ui.setContent {
            FitTheme {
                Column(Modifier.background(Surface)) {
                    for (style in listOf(PressStyle.Text, PressStyle.Scale)) {
                        Box(Modifier.size(120.dp, 60.dp).testTag(style.name).fitClick(press = style) {}
                            .padding(8.dp).background(Ink))
                    }
                }
            }
        }
        inspect("Text") { before, held ->
            val x = before.width / 2
            val y = before.height / 2
            assertEquals(before[1, y], held[1, y])
            assertTrue(held[x, y].red > before[x, y].red)
        }
        inspect("Scale") { before, held ->
            val y = before.height / 2
            assertEquals(before[1, y], held[1, y])
            assertEquals(before[before.width / 2, y], held[before.width / 2, y])
            val start = (1 until before.width).first { before[it, y] != before[1, y] }
            assertNotEquals(before[start, y], held[start, y])
        }
    }

    @Test fun stateControlsNeverFlashAcrossTheRow() {
        ui.setContent {
            FitTheme {
                Column(Modifier.background(Surface)) {
                    Box(Modifier.size(120.dp, 52.dp).testTag("switch").fitToggleable(false) {})
                    Box(Modifier.size(120.dp, 52.dp).testTag("radio").fitSelectable(false) {})
                }
            }
        }
        for (tag in listOf("switch", "radio")) inspect(tag) { before, held ->
            for (x in listOf(1, before.width / 2, before.width - 2)) {
                val y = before.height / 2
                assertEquals(before[x, y], held[x, y])
            }
        }
    }

    private fun inspect(tag: String, check: (PixelMap, PixelMap) -> Unit) {
        val control = ui.onNodeWithTag(tag)
        val before = control.captureToImage().toPixelMap()
        control.performTouchInput { down(center) }
        try {
            ui.mainClock.advanceTimeBy(240)
            check(before, control.captureToImage().toPixelMap())
        } finally {
            control.performTouchInput { cancel() }
        }
        ui.mainClock.advanceTimeBy(300)
        val released = control.captureToImage().toPixelMap()
        val y = before.height / 2
        for (x in 0 until before.width) assertEquals(before[x, y], released[x, y])
    }
}
