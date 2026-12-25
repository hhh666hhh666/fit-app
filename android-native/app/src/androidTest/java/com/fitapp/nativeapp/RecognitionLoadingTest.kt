package com.fitapp.nativeapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import kotlin.math.abs

class RecognitionLoadingTest {
    @get:Rule val ui = createComposeRule()
    private val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
    private val first = "/food-recognition/logs?offset=0&limit=31"
    private val next = "/food-recognition/logs?offset=30&limit=31"
    private val summary = "/food-recognition/stats?range=all"
    private val retry = "加载失败，点此重试"

    @Before fun awaitApp() {
        ui.waitUntil(15000) { app.ready }
    }

    private fun logs(ids: IntRange) = Arr().apply {
        for (id in ids) put(json(
            "id" to id, "success" to true, "model" to "模型$id", "durationMs" to 320,
            "createdAt" to "2026-11-09T10:00:00", "tokensIn" to 150, "tokensOut" to 30,
            "price" to json("supported" to true, "total" to 0.1234)
        ))
    }

    @Test fun historyRetriesInitialFailureBeforeShowingEmptyState() {
        val calls = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                RecognitionHistory(app) { path ->
                    if (path == summary) json("requests" to 0) else {
                        calls += path
                        if (calls.size == 1) throw IOException()
                        Arr()
                    }
                }
            }
        }
        ui.onNodeWithText("还没有识别记录").assertDoesNotExist()
        ui.onNodeWithText(retry).assertIsDisplayed().performClick()
        ui.onNodeWithText("还没有识别记录").assertIsDisplayed()
        ui.onNodeWithText("加载更多").assertDoesNotExist()
        ui.onNodeWithText(retry).assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(first, first), calls) }
    }

    @Test fun exactThirtyStopsAtTheLastRowEvenWhenSummaryFails() {
        val calls = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                RecognitionHistory(app) { path ->
                    if (path == summary) throw IOException()
                    calls += path
                    logs(1..30)
                }
            }
        }
        ui.onNodeWithText("数据暂时无法读取").assertIsDisplayed()
        ui.onNodeWithText("共 30 条").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("模型30").assertIsDisplayed()
        for (text in listOf("上一页", "下一页", "第 1 页", "暂无更多记录", "加载更多", "¥")) {
            ui.onNodeWithText(text, substring = true).assertDoesNotExist()
        }
        ui.runOnIdle { assertEquals(listOf(first), calls) }
    }

    @Test fun bottomAppendRetriesDeduplicatesAndRestoresPositionAfterDetail() {
        val calls = mutableListOf<String>()
        val depth = ui.runOnIdle { app.stack.size }
        ui.setContent {
            FitTheme {
                val holder = rememberSaveableStateHolder()
                if (app.stack.size == depth) holder.SaveableStateProvider("history") {
                    RecognitionHistory(app) { path ->
                        if (path == summary) json("requests" to 32, "totalTokens" to 5760) else {
                            calls += path
                            when (path) {
                                first -> logs(1..31)
                                next -> if (calls.size == 2) throw IOException() else logs(30..32)
                                else -> error(path)
                            }
                        }
                    }
                } else {
                    RecognitionDetail(app, app.stack.last().id) { json("success" to true, "resultName" to "燕麦") }
                }
            }
        }
        ui.onNodeWithText("用量统计 · 全部").assertIsDisplayed()
        ui.onNodeWithText("模型31").assertDoesNotExist()
        ui.onNodeWithText("共 30 条").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(first), calls) }
        ui.onNodeWithText("加载更多").performScrollTo()
        ui.onNodeWithText(retry).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("模型1").assertExists()
        ui.onNodeWithText("模型30").assertIsDisplayed()
        ui.onNodeWithText("模型32").assertDoesNotExist()
        ui.onNodeWithText(retry).performClick()
        ui.onNodeWithText("共 32 条").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("模型30").assertCountEquals(1)
        ui.onNodeWithText("模型31").assertIsDisplayed()
        ui.onNodeWithText("加载更多").assertDoesNotExist()
        ui.onNodeWithText(retry).assertDoesNotExist()
        val last = ui.onNodeWithText("模型32").assertIsDisplayed()
        val top = last.getUnclippedBoundsInRoot().top
        try {
            last.performClick()
            ui.onNodeWithText("燕麦").assertIsDisplayed()
            ui.runOnIdle {
                assertEquals("recognition-log/detail", app.stack.last().route)
                assertEquals(32L, app.stack.last().id)
            }
        } finally {
            ui.runOnIdle { if (app.stack.size == depth + 1) app.back() }
        }
        ui.onNodeWithText("共 32 条").assertIsDisplayed()
        assertTrue(abs((last.assertIsDisplayed().getUnclippedBoundsInRoot().top - top).value) <= 2f)
        ui.runOnIdle { assertEquals(listOf(first, next, next, first, next), calls) }
    }

    @Test fun retrySameDetailClearsErrorAndSwitchingIdDropsOldResult() {
        val calls = mutableListOf<String>()
        val retryResult = CompletableDeferred<Obj>()
        val secondResult = CompletableDeferred<Obj>()
        var id by mutableStateOf(101L)
        ui.setContent {
            FitTheme {
                RecognitionDetail(app, id) { path ->
                    calls += path
                    when (calls.size) {
                        1 -> throw IOException()
                        2 -> retryResult.await()
                        else -> secondResult.await()
                    }
                }
            }
        }
        ui.onNodeWithText("数据暂时无法读取").assertIsDisplayed()
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("正在加载…").assertIsDisplayed()
        ui.onNodeWithText("数据暂时无法读取").assertDoesNotExist()
        ui.onNodeWithText("重试").assertDoesNotExist()
        retryResult.complete(json("success" to true, "resultName" to "燕麦"))
        ui.onNodeWithText("燕麦").assertIsDisplayed()
        ui.onNodeWithText("记录编号 #101").assertExists()
        ui.onNodeWithText("数据暂时无法读取").assertDoesNotExist()
        ui.runOnIdle { id = 202L }
        ui.onNodeWithText("正在加载…").assertIsDisplayed()
        ui.onNodeWithText("燕麦").assertDoesNotExist()
        ui.onNodeWithText("记录编号 #101").assertDoesNotExist()
        secondResult.complete(json("success" to true, "resultName" to "牛奶"))
        ui.onNodeWithText("牛奶").assertIsDisplayed()
        ui.onNodeWithText("记录编号 #202").assertExists()
        ui.runOnIdle { assertEquals(listOf(101, 101, 202).map { "/food-recognition/logs/$it" }, calls) }
    }

    @Test fun rapidRangeSwitchIgnoresLateResponsesIncludingEarlierVisitToSameRange() {
        val calls = mutableListOf<String>()
        val late = List(3) { CompletableDeferred<Obj>() }
        val settled = List(3) { CompletableDeferred<Unit>() }
        try {
            ui.setContent {
                FitTheme {
                    RecognitionStats(app) { path ->
                        val index = calls.size
                        calls += path
                        if (index < late.size) withContext(NonCancellable) {
                            late[index].await().also { settled[index].complete(Unit) }
                        } else json("requests" to 1, "totalTokens" to 1234, "avgTokens" to 1234)
                    }
                }
            }
            for (label in listOf("本月", "近 7 天", "全部")) {
                ui.onNodeWithText("正在加载…").assertIsDisplayed()
                ui.onNodeWithText(label).performClick()
            }
            ui.onAllNodesWithText("1,234").assertCountEquals(2)
            ui.runOnIdle {
                assertEquals(listOf(summary, "/food-recognition/stats?range=month",
                    "/food-recognition/stats?range=week", summary), calls)
            }
            late.forEach { it.complete(json("requests" to 1, "totalTokens" to 9876)) }
            ui.waitUntil(5000) { settled.all { it.isCompleted } }
            ui.onNodeWithText("9,876").assertDoesNotExist()
            ui.onAllNodesWithText("1,234").assertCountEquals(2)
            ui.onNodeWithText("全部").assertIsSelected()
        } finally {
            late.forEach { it.cancel() }
        }
    }
}
