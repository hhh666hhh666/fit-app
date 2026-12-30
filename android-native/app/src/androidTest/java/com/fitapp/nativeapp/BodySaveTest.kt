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

    private fun startSaving() {
        editor.edit(first)
        ui.setContent {
            // 与 app.run 一样，写入不随弹层关闭而取消。
            val scope = rememberCoroutineScope()
            FitTheme {
                BodyForm(editor, jin = true, runSave = { block -> request = scope.launch { block() } },
                    write = { id, payload ->
                        writes.add(id to payload)
                        response.await()
                        stored = Obj(payload.toString()).put("id", id).put("date", payload.getString("measuredAt"))
                        stored
                    }, onUnitChanged = {}, updates = updates, saved = { page = 0 })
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
