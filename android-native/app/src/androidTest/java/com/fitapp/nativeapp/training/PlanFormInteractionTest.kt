package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CompletableDeferred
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

    private fun render(
        live: Boolean = false, delete: (suspend () -> Unit)? = null,
        commit: suspend (String, List<Move>) -> Unit = { _, moves -> saved = moves }
    ) {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlanForm(app, "测试", source, live, delete = delete, commit = commit)
                }
            }
        }
    }

    @Test fun pendingSaveIgnoresQueuedChangesAndAllowsRetryOnFailure() {
        val response = CompletableDeferred<Unit>()
        val attempts = mutableListOf<Pair<String, List<Move>>>()
        render { name, moves ->
            attempts.add(name to moves)
            if (attempts.size == 1) {
                response.await()
                error("请重新提交")
            }
        }
        ui.onNodeWithText("测试").performTextReplacement("草稿")
        ui.onNodeWithText("卧推").performScrollTo().performClick()
        ui.onNodeWithText("20").performScrollTo().performTextReplacement("23")
        fun click(text: String) = requireNotNull(ui.onNodeWithText(text).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        fun input(text: String) = requireNotNull(ui.onNodeWithText(text).fetchSemanticsNode()
            .config[SemanticsActions.SetText].action)
        val submit = click("保存计划")
        val rename = input("草稿")
        val weight = input("23")
        val addSet = click("＋")
        val moveDown = click("下移")
        val group = click("A")
        ui.runOnIdle {
            submit()
            rename(AnnotatedString("迟到"))
            weight(AnnotatedString("99"))
            addSet()
            group()
            moveDown()
            submit()
        }
        ui.onNodeWithText("保存中…").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(3).assertAll(isNotEnabled())
        for (label in listOf("草稿", "23", "循环组", "＋ 添加动作", "卧推", "下移", "替换", "A", "−", "＋")) {
            ui.onNodeWithText(label).assertIsNotEnabled()
        }
        ui.onAllNodesWithText("移除").assertCountEquals(2).assertAll(isNotEnabled())
        ui.onNodeWithContentDescription("输入目标组数").assertIsNotEnabled()
        ui.runOnIdle { response.complete(Unit) }
        ui.onNodeWithText("请重新提交").assertExists()
        ui.onNodeWithText("草稿").assertIsEnabled()
        ui.onNodeWithText("23").assertIsEnabled()
        ui.onNodeWithText("＋").performScrollTo().performClick()
        ui.onNodeWithText("保存计划").performScrollTo().performClick()
        ui.runOnIdle {
            val bench = source.first().copy(sets = listOf(Lift("23", "6")))
            assertEquals(2, attempts.size)
            assertEquals("草稿" to (listOf(bench) + source.drop(1)), attempts.first())
            assertEquals("草稿" to (listOf(bench.resizedTo(2)) + source.drop(1)), attempts.last())
        }
    }

    @Test fun applyingLiveChangesLocksTheStairTarget() {
        val response = CompletableDeferred<Unit>()
        render(live = true) { _, moves -> response.await(); saved = moves }
        ui.onNodeWithText("爬楼").performScrollTo().performClick()
        ui.onNodeWithText("10").performScrollTo().performTextReplacement("12")
        ui.onNodeWithText("应用到本次").performScrollTo().performClick()
        ui.onNodeWithText("12").assertIsNotEnabled()
        ui.onNodeWithText("循环组").assertIsNotEnabled()
        ui.onNodeWithText("上移").assertIsNotEnabled()
        ui.runOnIdle { response.complete(Unit) }
        ui.onNodeWithText("应用到本次").assertIsEnabled()
        ui.runOnIdle { assertEquals("12", requireNotNull(saved).last().sets.single().floors) }
    }

    @Test fun pendingDeletionAlsoLocksThePlan() {
        val response = CompletableDeferred<Unit>()
        render(delete = { response.await() })
        ui.onNodeWithText("卧推").performScrollTo().performClick()
        ui.onNodeWithText("删除计划").performScrollTo().performClick()
        ui.onNodeWithText("删除").performClick()
        ui.onNodeWithText("删除计划").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(3).assertAll(isNotEnabled())
        ui.onNodeWithText("＋ 添加动作").assertIsNotEnabled()
        ui.onNodeWithText("保存中…").assertIsNotEnabled()
        ui.runOnIdle { response.complete(Unit) }
        ui.onNodeWithText("保存修改").assertIsEnabled()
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
