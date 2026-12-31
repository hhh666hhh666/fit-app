package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WorkoutVerificationTest {
    @get:Rule val ui = createComposeRule()

    private fun rows(first: Int, count: Int) = Arr().apply {
        repeat(count) { index ->
            val n = first + index
            put(json("id" to (200L - n), "title" to "训练$n",
                "createdAt" to "2026-10-01T12:00:00", "durationSec" to 60))
        }
    }

    private fun render(read: suspend (String) -> Arr, verify: (Long?) -> Unit) {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        ui.setContent {
            FitTheme { WorkoutVerification(app, read, verify) { Label("待核实的训练") } }
        }
    }

    @Test fun olderPageRetriesAtSameOffsetAndOnlyAssociatesAfterConfirmation() {
        val reads = mutableListOf<String>()
        val choices = mutableListOf<Long?>()
        val first = "/workouts?offset=0&limit=21"
        val older = "/workouts?offset=20&limit=21"
        render({ path ->
            reads.add(path)
            when {
                path == first -> rows(1, 21)
                reads.size == 2 -> error("模拟读取失败")
                else -> rows(21, 1)
            }
        }) { choices.add(it) }
        ui.onNodeWithText("训练20").assertExists()
        ui.onNodeWithText("训练21").assertDoesNotExist()
        ui.onNodeWithText("查看更早记录").performScrollTo().performClick()
        ui.onNodeWithText("模拟读取失败", substring = true).assertExists()
        ui.onNodeWithText("是这条记录").assertDoesNotExist()
        ui.onNodeWithText("已核实没有记录，重新提交").assertDoesNotExist()
        ui.onNodeWithText("重试").performScrollTo().performClick()
        ui.onNodeWithText("训练21").assertExists()
        ui.onNodeWithText("查看更早记录").assertDoesNotExist()
        ui.onNodeWithText("查看较新记录").performScrollTo().performClick()
        ui.onNodeWithText("训练1").assertExists()
        ui.onNodeWithText("查看更早记录").performScrollTo().performClick()
        ui.onNodeWithText("是这条记录").performScrollTo().performClick()
        ui.onNodeWithText("将关联「训练21」", substring = true).assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle {
            assertEquals(listOf(first, older, older, first, older), reads)
            assertEquals(emptyList<Long?>(), choices)
        }
        ui.onNodeWithText("是这条记录").performScrollTo().performClick()
        ui.onNodeWithText("确认").performClick()
        ui.runOnIdle { assertEquals(listOf(179L), choices) }
    }

    private fun restartAfterDrift() {
        ui.onNodeWithText("训练列表已变化", substring = true).assertExists()
        ui.onNodeWithText("是这条记录").assertDoesNotExist()
        ui.onNodeWithText("已核实没有记录，重新提交").assertDoesNotExist()
        ui.onNodeWithText("查看较新记录").assertDoesNotExist()
        ui.onNodeWithText("查看更早记录").assertDoesNotExist()
        ui.onNodeWithText("从第一页重新核对").performScrollTo().performClick()
    }

    @Test fun deletedEarlierRowCannotHideTheCandidateAndAllowAnUnverifiedResubmit() {
        val reads = mutableListOf<String>()
        val choices = mutableListOf<Long?>()
        render({ path ->
            reads.add(path)
            when (reads.size) {
                1 -> rows(1, 21)
                2 -> rows(22, 1) // 第 1 条已删除，第 21 条现在是首页末项。
                else -> rows(2, 21)
            }
        }) { choices.add(it) }
        ui.onNodeWithText("查看更早记录").performScrollTo().performClick()
        restartAfterDrift()
        ui.onNodeWithText("训练21").assertExists()
        ui.runOnIdle {
            assertEquals(listOf(0, 20, 0).map { "/workouts?offset=$it&limit=21" }, reads)
            assertEquals(emptyList<Long?>(), choices)
        }
    }

    @Test fun emptyOlderPageAndShiftOnTheWayBackBothRequireAFreshFirstPage() {
        val reads = mutableListOf<String>()
        val choices = mutableListOf<Long?>()
        render({ path ->
            reads.add(path)
            when (reads.size) {
                1, 3 -> rows(1, 21)
                2 -> Arr()
                4 -> rows(21, 1)
                else -> rows(0, 21) // 新记录排到首位，预读项变成第 20 条。
            }
        }) { choices.add(it) }
        ui.onNodeWithText("查看更早记录").performScrollTo().performClick()
        restartAfterDrift()
        ui.onNodeWithText("查看更早记录").performScrollTo().performClick()
        ui.onNodeWithText("查看较新记录").performScrollTo().performClick()
        restartAfterDrift()
        ui.onNodeWithText("训练0").assertExists()
        ui.runOnIdle {
            assertEquals(listOf(0, 20, 0, 20, 0, 0).map { "/workouts?offset=$it&limit=21" }, reads)
            assertEquals(emptyList<Long?>(), choices)
        }
    }

    @Test fun exactPageHasNoEmptyNextPageAndResubmitRemainsExplicit() {
        val choices = mutableListOf<Long?>()
        render({ rows(1, 20) }) { choices.add(it) }
        ui.onNodeWithText("训练20").assertExists()
        ui.onNodeWithText("查看更早记录").assertDoesNotExist()
        fun retry() = ui.onNodeWithText("已核实没有记录，重新提交").performScrollTo().performClick()
        retry()
        ui.onNodeWithText("确定再次提交？").assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertEquals(emptyList<Long?>(), choices) }
        retry()
        ui.onNodeWithText("确认").performClick()
        ui.runOnIdle { assertEquals(listOf<Long?>(null), choices) }
    }
}
