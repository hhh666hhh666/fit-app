package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SummaryReadRetryTest {
    @get:Rule val ui = createComposeRule()

    @Test fun failedSummaryReadBecomesRetryableAndReloadsTheSavedWorkout() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        val move = Move(11, "深蹲", "leg", sets = listOf(Lift("30", "8"), Lift("30", "6")))
        val workout = Workout("力量", 1_000L, listOf(move)).complete(0, 21_000L).complete(1, 51_000L)
        val frozen = TrainingState(active = workout).freeze(81_000L)
        val id = requireNotNull(TrainingState.decode(frozen.settle(108L).encode()).result)
        val response = Obj(requireNotNull(frozen.pending).getJSONObject("body").toString()).put("id", id)
        val reads = mutableListOf<Long>()
        val retryResponse = CompletableDeferred<String>()

        ui.setContent {
            FitTheme {
                Column {
                    TrainingLoad(app, id to 0, load = {
                        reads.add(id)
                        // 在响应边界模拟首次 503，让协议层和读取错误分类处理真实异常。
                        try {
                            if (reads.size == 1) Protocol.decode(503, "{}") as Obj
                            else Protocol.decode(200, retryResponse.await()) as Obj
                        } catch (e: IOException) {
                            throw RequestKind.forRequest("GET", "/workouts/$id").failure(e)
                        }
                    }, failureLabel = "训练已保存，汇总暂不可用") { data ->
                        val moves = data.arr("blocks").objects().map(Move::history)
                        TrainingPair("时长", workoutClock(data.getInt("durationSec")))
                        TrainingPair("组数", moves.sumOf { it.sets.size }.toString())
                    }
                }
            }
        }
        ui.onNodeWithText("训练已保存，汇总暂不可用 · 服务响应异常，请重新加载").assertIsDisplayed()
        ui.onNodeWithText("未确认", substring = true).assertDoesNotExist()
        ui.onNodeWithText("时长").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(108L), reads) }

        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("加载中…").assertIsDisplayed()
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.onNodeWithText("训练已保存", substring = true).assertDoesNotExist()
        retryResponse.complete(json("code" to 0, "data" to response).toString())
        ui.onNodeWithText("01:20").assertIsDisplayed()
        ui.onNodeWithText("2").assertIsDisplayed()
        ui.onNodeWithText("加载中…").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(108L, 108L), reads) }
    }
}
