package com.fitapp.nativeapp

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BodySaveTest {
    @get:Rule val ui = createComposeRule()

    private val editor = BodyRecordEditor()
    private val updates = BodyRecordUpdates()
    private lateinit var stored: Obj
    private val first = json("id" to 1, "date" to "2026-12-25T07:45:00", "weight" to 70)
    private val response = CompletableDeferred<Unit>()
    private val writes = mutableListOf<Pair<Long, Obj>>()
    private lateinit var request: Job
    private var page = 2

    private fun weight() = ui.onNodeWithContentDescription("体重 斤")

    private fun startSaving(
        uncertain: Boolean = false, readPage: suspend (Int, Int) -> List<Obj> = { _, _ -> error("不应回读") }
    ) {
        editor.edit(first)
        ui.setContent {
            // 与 app.run 一样，写入不随弹层关闭而取消。
            val scope = rememberCoroutineScope()
            FitTheme {
                BodyForm(editor, jin = true, runSave = { block ->
                    request = scope.launch {
                        try { block() } catch (e: ApiError) {
                            if (!uncertain || e.code != -1 || writes.size != 1) throw e
                        }
                    }
                },
                    write = { id, payload ->
                        writes.add(id to payload)
                        response.await()
                        stored = Obj(payload.toString()).put("id", id).put("date", payload.getString("measuredAt"))
                        if (uncertain && writes.size == 1) throw ApiError(-1, "写入结果未确认")
                        stored
                    }, onUnitChanged = {}, updates = updates, readPage = readPage, refresh = {}, saved = { page = 0 })
            }
        }
        weight().performScrollTo().performTextReplacement("145.0")
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("处理中…").assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(1L, writes.single().first)
            assertEquals(72.5, writes.single().second.getDouble("weight"), 0.0)
        }
    }

    private fun finishSaving() {
        ui.runOnIdle { response.complete(Unit) }
        ui.waitUntil(5_000) { request.isCompleted }
        ui.runOnIdle { assertFalse(request.isCancelled) }
    }

    @Test fun onlyTheSubmittingFormIsLockedAndClosesOnSuccess() {
        startSaving()
        for (label in listOf("日期", "时刻", "千克")) ui.onNodeWithText(label).assertIsNotEnabled()
        for (label in listOf("体重 斤", "体脂率（%）", "腰围 cm", "备注")) {
            ui.onNodeWithContentDescription(label).assertIsNotEnabled()
        }
        ui.onNodeWithContentDescription("关闭").assertIsEnabled()
        finishSaving()
        ui.onNodeWithText("编辑记录").assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, page) }
    }

    @Test fun delayedSuccessKeepsAnotherRecordOpen() {
        startSaving()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("编辑记录").assertDoesNotExist()
        ui.runOnIdle { editor.edit(json("id" to 2, "weight" to 73)) }
        checkReplacement(2, "146.0")
    }

    @Test fun reopeningTheSameRowBeforeTheNextFrameGetsAFreshForm() {
        startSaving()
        ui.runOnIdle {
            editor.dismiss()
            editor.edit(first)
        }
        checkReplacement(1, "140.0")
    }

    @Test fun delayedSuccessKeepsANewMeasurementOpen() {
        startSaving()
        ui.runOnIdle {
            editor.dismiss()
            editor.add()
            editor.prefill(checkNotNull(editor.pending), first)
        }
        checkReplacement(0, "140.0")
    }

    @Test fun savingOnlyANoteAfterReopeningKeepsTheConfirmedWeight() {
        first.put("weight", 71)
        startSaving()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("编辑记录").assertDoesNotExist()
        ui.runOnIdle { editor.edit(first) }
        weight().performScrollTo().assertTextContains("142.0")
        val note = ui.onNodeWithContentDescription("备注")
        note.performScrollTo().performTextReplacement("只改备注")
        ui.onNodeWithText("保存").assertIsNotEnabled()
        finishSaving()
        ui.runOnIdle {
            assertEquals(1, writes.size)
            runBlocking { updates.read { listOf(stored) } }
        }
        weight().performScrollTo().assertTextContains("145.0")
        note.performScrollTo().assertTextContains("只改备注")
        ui.onNodeWithText("保存").assertIsEnabled().performClick()
        ui.onNodeWithText("编辑记录").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(1L, writes.last().first)
            assertEquals(72.5, writes.last().second.getDouble("weight"), 0.0)
            assertEquals("只改备注", writes.last().second.getString("note"))
            editor.edit(runBlocking { updates.read { listOf(stored) } }.single())
        }
        weight().performScrollTo().assertTextContains("145.0")
        note.performScrollTo().assertTextContains("只改备注")
    }

    @Test fun failedAndMissingRereadsKeepTheNoteUntilTheMovedRecordIsFound() {
        val responsePage = CompletableDeferred<Unit>()
        first.put("waist", 81)
        val others = List(121) { json("id" to it + 2) }
        val offsets = mutableListOf<Int>()
        var attempt = 0
        startSaving(uncertain = true) { limit, offset ->
            offsets.add(offset)
            if (offset == 0) attempt++
            when {
                offset == 0 -> others.take(limit)
                attempt == 1 -> throw ApiError(-2, "网络异常")
                attempt == 2 -> others.drop(offset).take(limit)
                else -> {
                    responsePage.await()
                    (others + stored).drop(offset).take(limit)
                }
            }
        }
        ui.runOnIdle {
            editor.dismiss()
            editor.edit(first)
        }
        val note = ui.onNodeWithContentDescription("备注")
        val waist = ui.onNodeWithContentDescription("腰围 cm")
        waist.performScrollTo().assertTextContains("81").performTextClearance()
        note.performScrollTo().performTextReplacement("保留备注")
        finishSaving()
        for (message in listOf("读取失败", "未找到这条记录")) {
            ui.onNodeWithText("重新读取").performClick()
            ui.onNodeWithText(message, substring = true).assertIsDisplayed()
            ui.onNodeWithText("保存").assertIsNotEnabled()
            note.assertTextContains("保留备注")
            ui.runOnIdle { assertEquals(1, writes.size) }
        }
        ui.onNodeWithText("重新读取").performClick()
        ui.onNodeWithText("读取中…").assertIsNotEnabled()
        ui.onNodeWithText("保存").assertIsNotEnabled()
        ui.runOnIdle { responsePage.complete(Unit) }
        weight().performScrollTo().assertTextContains("145.0")
        ui.onNodeWithText("保存").assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals(listOf(0, 100, 0, 100, 0, 100), offsets)
            assertEquals(2, writes.size)
            assertEquals(1L, writes.last().first)
            assertEquals(81, writes.first().second.getInt("waist"))
            val row = runBlocking { updates.read { listOf(stored) } }.single()
            assertEquals(72.5, row.getDouble("weight"), 0.0)
            assertEquals("保留备注", row.getString("note"))
            assertTrue(row.isNull("waist"))
        }
    }

    private fun checkReplacement(id: Long, initial: String) {
        weight().performScrollTo().assertIsEnabled().assertTextContains(initial).performTextReplacement("149.0")
        finishSaving()
        ui.onNodeWithText(if (id == 0L) "记录身体数据" else "编辑记录").assertIsDisplayed()
        weight().performScrollTo().assertIsDisplayed().assertTextContains("149.0")
        ui.runOnIdle { assertEquals(2, page) }
        ui.onNodeWithText("保存").assertIsEnabled().performClick()
        weight().assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(0, page)
            assertEquals(2, writes.size)
            assertEquals(id, writes.last().first)
            assertEquals(74.5, writes.last().second.getDouble("weight"), 0.0)
        }
    }
}
