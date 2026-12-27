package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlanFormInteractionTest {
    @get:Rule val ui = createComposeRule()
    private val source = listOf(
        Move(1, "卧推", "chest", sets = listOf(Lift("20", "6"))),
        Move(2, "蹲", "leg", sets = listOf(Lift("40", "8"))),
        Move(3, "爬楼", "cardio", metric = "floors", sets = listOf(Lift(floors = "10")))
    )
    private var saved: List<Move>? = null

    private fun render() {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlanForm(app, "测试", source, live = false) { _, moves -> saved = moves }
                }
            }
        }
    }

    @Test fun directSetCountDoesNotDiscardTheEnteredValues() {
        render()
        ui.onNodeWithText("卧推").performScrollTo().performClick()
        ui.onNodeWithContentDescription("输入目标组数").performScrollTo().performClick()
        val input = ui.onNode(hasSetTextAction() and hasContentDescription("目标组数输入框"))
        input.performTextReplacement("21")
        ui.onNodeWithText("应用组数").assertIsNotEnabled()
        input.performTextReplacement("3")
        ui.onNodeWithText("应用组数").assertIsEnabled().performClick()
        ui.onNodeWithText("保存计划").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(List(3) { Lift("20", "6") }, requireNotNull(saved).first().sets)
            assertEquals(1, source.first().sets.size)
        }
    }

    @Test fun editingCircuitsCanBeCancelledAndDoesNotGroupCardio() {
        render()
        fun edit() {
            ui.onNodeWithText("循环组").performScrollTo().performClick()
            val buttons = ui.onAllNodesWithText("A")
            buttons.assertCountEquals(2)
            buttons[0].performScrollTo().performClick()
            buttons[1].performScrollTo().performClick()
        }
        edit()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("循环A").assertDoesNotExist()
        edit()
        ui.onNodeWithText("应用分组").performClick()
        ui.onNodeWithText("保存计划").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf(1, 1, null), requireNotNull(saved).map { it.circuit })
            assertTrue(source.all { it.circuit == null })
        }
    }
}
