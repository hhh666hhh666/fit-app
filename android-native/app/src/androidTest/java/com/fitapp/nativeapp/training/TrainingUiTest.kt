package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

// 用内存中的训练和拦截保存回调驱动真实表单，不读写测试账号的训练记录。
class TrainingUiTest {
    @get:Rule val compose = createComposeRule()

    private fun render(content: @Composable (FitApp) -> Unit) {
        compose.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            Column(Modifier.verticalScroll(rememberScrollState())) { content(app) }
        }
    }

    private fun field(text: String) = compose.onNode(hasSetTextAction() and hasText(text))

    @Test fun muscleFiltersKeepOneSelectionAndReachTheLastTab() {
        var selected by mutableStateOf("")
        var created = 0
        render {
            Column(Modifier.requiredWidth(260.dp)) {
                TrainingCreateButton("新增") { created++ }
                MuscleFilters(mapOf("chest" to 11, "cardio" to 2), selected) { selected = it }
            }
        }
        compose.onNodeWithText("＋ 新增").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("全部").assertIsSelected()
        compose.onNodeWithText("胸 11").performClick().assertIsSelected()
        compose.onNodeWithText("有氧 2").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("胸 11").assertIsNotSelected()
        compose.onNodeWithText("全部").performScrollTo().assertIsNotSelected().performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals("", selected)
            assertEquals(1, created)
        }
    }

    @Test fun todayBadgeDoesNotCrowdPlanOrStealEditOnNarrowLargeText() {
        val title = "胸肩推举和背部力量循环"
        val plan = json("name" to title, "exerciseNames" to listOf("杠铃卧推", "引体向上"),
            "exerciseCount" to 4, "lastTrainedAt" to "2026-12-28", "lastHasStrength" to true,
            "lastVolume" to 390)
        var edits = 0
        var previews = 0
        render {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                Column(Modifier.requiredWidth(260.dp)) {
                    TrainingPlanCard(plan, today = true, onEdit = { edits++ }) { previews++ }
                }
            }
        }
        fun bounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).run {
            val layout = mutableListOf<TextLayoutResult>()
            performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertTextFits(text, layout.single())
            getUnclippedBoundsInRoot()
        }
        val badge = bounds("今天 · 建议")
        assertTrue(bounds(title).bottom <= badge.top)
        assertTrue(badge.right <= bounds("编辑").left)
        assertTrue(bounds("上次 12月28日").bottom <= bounds("4 个动作 · 容量 390 kg").top)
        compose.onNodeWithText("编辑").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, edits)
            assertEquals(0, previews)
        }
        compose.onNodeWithText(title).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, previews) }
    }

    @Test fun cancellingPlanDeletionPreservesTheEdit() {
        var deletes = 0
        render { app ->
            PlanForm(app, "原计划", emptyList(), false, delete = { deletes++ }) { _, _ -> }
        }
        field("原计划").performTextReplacement("未保存修改")
        compose.onNodeWithText("删除计划").performClick()
        compose.onNodeWithText("删除计划「原计划」？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        field("未保存修改").assertExists()
        compose.runOnIdle { assertEquals(0, deletes) }
    }

    @Test fun pausedSetKeepsControlsInPlaceAndDisablesChangesUntilResume() {
        val move = Move(null, "卧推", "chest", sets = listOf(Lift("20", "5")))
        var editable by mutableStateOf(true)
        var changes = 0
        render { app ->
            SessionMoveCard(app, move, 0, emptySet(), flash = null, editable = editable, saved = true,
                onChange = { changes++ }, onComplete = { changes++ }, onUndo = { changes++ },
                editPlan = { changes++ })
        }
        val complete = compose.onNodeWithContentDescription("完成第 1 组")
        val add = compose.onNodeWithText("加一组")
        val edit = compose.onNodeWithText("编辑本次计划")
        val controls = listOf(complete, add, edit)
        val before = controls.map { it.assertIsEnabled().getUnclippedBoundsInRoot() }
        compose.runOnIdle { editable = false }
        controls.forEachIndexed { i, node ->
            assertEquals(before[i], node.assertIsNotEnabled().getUnclippedBoundsInRoot())
            node.performScrollTo().performTouchInput { click() }
        }
        for (v in listOf("20", "5")) compose.onNodeWithText(v).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, changes)
            editable = true
        }
        controls.forEach { it.assertIsEnabled() }
        field("20").assertIsEnabled().performTextReplacement("21")
        compose.runOnIdle { assertEquals(1, changes) }
    }

    @Test fun completeSetsInOrderThenUndoFromFirst() {
        val move = Move(null, "卧推", "chest", sets = listOf(Lift(), Lift("22", "6")))
        var session by mutableStateOf(Workout("测试", 1000L, listOf(move)))
        render { app ->
            SessionMoveCard(app, session.block, session.next()?.second ?: -1, emptySet(),
                flash = null, editable = true, saved = true,
                onChange = { session = session.replace(it) },
                onComplete = { session = session.complete(it, 31000L + it * 40000L) },
                onUndo = { session = session.undo(it) })
        }
        compose.onNodeWithContentDescription("完成第 2 组").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("20")
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("5")
        compose.onNodeWithContentDescription("完成第 1 组").performClick()
        compose.runOnIdle { assertEquals(1, session.doneCount) }
        compose.onNodeWithContentDescription("完成第 2 组").performClick()
        compose.runOnIdle { assertEquals(232.0, session.volume, 0.01) }
        compose.onNodeWithText("20 kg × 5").performTouchInput { longClick() }
        compose.onNodeWithText("取消完成").performClick()
        compose.onNodeWithText("本动作第 1 组和后续已完成组都将回到未完成。").assertExists()
        compose.onNodeWithText("确认").performClick()
        compose.runOnIdle { assertEquals(0, session.doneCount) }
        compose.onNodeWithContentDescription("完成第 1 组").assertExists()
        compose.onNodeWithText("加一组").performScrollTo().performClick()
        compose.runOnIdle {
            val sets = session.block.sets
            assertEquals(3, sets.size)
            assertEquals(sets[1].reset(), sets[2])
        }
    }

    @Test fun templateExpandsAfterThreeAndReordersWithoutChangingSource() {
        val source = listOf("卧推", "飞鸟", "推举", "深蹲").mapIndexed { i, name ->
            Move(i + 1L, name, "chest", sets = listOf(Lift("20", "5")))
        }
        var saved: List<Move>? = null
        render { app -> PlanForm(app, "计划", source, false) { _, moves -> saved = moves } }
        compose.onNodeWithText("深蹲").assertDoesNotExist()
        compose.onNodeWithText("展开全部 4 个动作").performScrollTo().performClick()
        compose.onNodeWithText("深蹲").assertExists()
        compose.onNodeWithText("收起").performScrollTo().performClick()
        compose.onNodeWithText("深蹲").assertDoesNotExist()
        compose.onNodeWithText("展开全部 4 个动作").performScrollTo().performClick()
        compose.onNodeWithText("深蹲").performScrollTo().performClick()
        compose.onNodeWithText("上移").assertIsDisplayed().performClick()
        compose.onNodeWithText("下移").assertExists()
        compose.onNodeWithText("A").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("A").assertIsSelected()
        field("20").performTextReplacement("32.5")
        compose.onNodeWithText("保存计划").performScrollTo().performClick()
        compose.runOnIdle {
            val moved = requireNotNull(saved)[2]
            assertEquals("深蹲", moved.name)
            assertEquals(1, moved.circuit)
            assertEquals("32.5", moved.sets.single().weight)
            assertEquals("20", source.last().sets.single().weight)
        }
    }

    @Test fun historyEditorKeepsUnitsAndExplicitZerosWhenAddingASet() {
        val data = json("title" to "原训练", "durationSec" to 125, "calories" to 60)
        val move = Move(null, "卧推", "chest", sets = listOf(Lift("20", "5", seconds = 40)))
        var saved: Obj? = null
        render { app -> DetailForm(app, data, listOf(move)) { saved = it } }
        compose.onNodeWithText("02:05").assertExists()
        compose.onNodeWithText("100 kg").assertExists()
        field("原训练").performTextReplacement("训练修改")
        field("60").performTextReplacement("0")
        field("00:40").performTextReplacement("00:00")
        compose.onNodeWithText("＋ 加一组").performScrollTo().performClick()
        compose.onAllNodesWithText("分:秒").assertCountEquals(2)
        compose.onAllNodesWithText("kg").assertCountEquals(2)
        compose.onNodeWithText("保存修改").performScrollTo().performClick()
        compose.runOnIdle {
            val body = requireNotNull(saved)
            assertEquals("训练修改", body.getString("title"))
            assertEquals(0, body.getInt("calories"))
            val sets = body.arr("blocks").getJSONObject(0).arr("sets")
            assertEquals(2, sets.length())
            assertEquals(0, sets.getJSONObject(0).getInt("durationSec"))
            assertTrue(sets.getJSONObject(1).isNull("durationSec"))
        }
    }

    @Test fun emptyDurationAndCaloriesClearValuesAfterValidation() {
        val data = json("title" to "爬楼", "calories" to 210)
        val block = Move(null, "楼梯", "cardio", metric = "floors",
            sets = listOf(Lift(floors = "10", seconds = 102)))
        var saved: Obj? = null
        render { app -> DetailForm(app, data, listOf(block)) { saved = it } }
        field("210").performTextClearance()
        field("01:42").performTextReplacement("01:67")
        compose.onNodeWithText("保存修改").performScrollTo().performClick()
        compose.onNodeWithText("组用时请按 01:42 填写").assertExists()
        compose.runOnIdle { assertNull(saved) }
        field("01:67").performTextClearance()
        compose.onNodeWithText("保存修改").performScrollTo().performClick()
        compose.runOnIdle {
            val body = requireNotNull(saved)
            val set = body.arr("blocks").getJSONObject(0).arr("sets").getJSONObject(0)
            assertTrue(body.has("calories") && body.isNull("calories"))
            assertTrue(set.has("durationSec") && set.isNull("durationSec"))
            assertEquals(10, set.getInt("floors"))
            assertEquals(0.0, set.getDouble("weight"), 0.0)
            assertEquals(1, set.getInt("reps"))
        }
    }

    @Test fun circuitAllowsPrefillButCannotCompleteOutOfOrder() {
        var row by mutableStateOf(Move(null, "划船", "back", circuit = 1, sets = listOf(Lift("22", "6"))))
        render { app ->
            SessionMoveCard(app, row, -1, emptySet(), flash = null, editable = true, saved = true,
                onChange = { row = it }, onComplete = { error("不应越序完成") }, onUndo = {})
        }
        field("22").performTextReplacement("23")
        compose.onNodeWithContentDescription("完成第 1 组").assertIsNotEnabled()
        compose.runOnIdle { assertEquals("23", row.sets.single().weight) }
    }

    @Test fun tappingPendingRowDoesNotOpenMenuAndDeletionIsReversible() {
        val before = listOf(Lift("10", "7"), Lift("12", "8"))
        var row by mutableStateOf(Move(null, "卧推", "chest", sets = before))
        render { app ->
            SessionMoveCard(app, row, 0, emptySet(), flash = null, editable = true, saved = true,
                onChange = { row = it }, onComplete = {}, onUndo = {})
        }
        val target = compose.onNodeWithText("12 kg × 8").performScrollTo()
        target.assertHasNoClickAction()
        target.performTouchInput { click() }
        compose.onNodeWithText("删除这组").assertDoesNotExist()
        target.performTouchInput { longClick() }
        compose.onNodeWithText("删除这组").performClick()
        compose.runOnIdle { assertEquals(before.take(1), row.sets) }
        compose.onNodeWithText("撤销").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(before, row.sets) }
    }

    @Test fun completedSetIsPreservedUntilDeletionIsConfirmed() {
        val before = listOf(Lift("20", "8", done = true), Lift("12", "5"))
        var row by mutableStateOf(Move(null, "卧推", "chest", sets = before))
        render { app ->
            SessionMoveCard(app, row, row.completed, emptySet(), flash = null, editable = true, saved = true,
                onChange = { row = it }, onComplete = {}, onUndo = {})
        }
        fun requestDelete() {
            compose.onNodeWithText("20 kg × 8").performScrollTo().performTouchInput { longClick() }
            compose.onNodeWithText("删除这组").performScrollTo().performClick()
            compose.onNodeWithText("删除第 1 组？").assertExists()
            compose.runOnIdle { assertEquals(before, row.sets) }
        }
        requestDelete()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals(before, row.sets) }
        requestDelete()
        compose.onNodeWithText("删除").performClick()
        compose.runOnIdle { assertEquals(before.drop(1), row.sets) }
        compose.onNodeWithText("撤销").assertDoesNotExist()
    }
}
