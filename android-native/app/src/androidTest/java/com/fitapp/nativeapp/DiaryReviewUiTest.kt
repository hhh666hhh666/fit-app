package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DiaryReviewUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun allMonthsAndNewDraftStayInsideOneAccountAndOneServer() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalData::class.java).build()
        try {
            val records = db.records()
            suspend fun put(account: String, key: String, month: String, photo: Long) {
                val draft = json("writtenAt" to "2026-$month-03T10:00", "content" to photoMarkdown("diary", photo))
                records.put(LocalRecord(account, key, draft.toString()))
            }
            put("a/7", draftKey(33), "01", 17)
            put("a/7", draftKey(0), "12", 19)
            put("a/7", "cache:unrelated", "11", 20)
            put("a/8", draftKey(33), "01", 21)
            put("b/7", draftKey(33), "01", 22)
            val ids = draftPhotoIds(records.diaryDrafts("a/7"))
            assertEquals(setOf(17L, 19L), ids)
            assertEquals(true, diaryDeleteTouchesDraft(listOf(77L), ids, { emptySet() }) {
                photoMarkdown("diary", 17)
            })
        } finally {
            db.close()
        }
    }

    @Test fun onlyMissingPhotoLosesRetryButton() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.setContent {
            FitTheme {
                Column {
                    DiaryPhoto(app, load = { throw ApiError(404, "不存在") }) {}
                    DiaryPhoto(app, load = { throw ApiError(-2, "网络异常") }) {}
                }
            }
        }
        ui.onNodeWithText("图片已删除").assertIsDisplayed()
        ui.onNodeWithText("重试").assertIsDisplayed()
    }

    @Test fun photoChoiceOffByDefaultAndLabelTogglesOnce() {
        var changes = 0
        ui.setContent {
            FitTheme {
                var checked by remember { mutableStateOf(false) }
                Column {
                    DiaryDeletePicturesOption(checked) { checked = it; changes++ }
                }
            }
        }
        val row = ui.onNode(isToggleable())
        row.assertIsOff()
        ui.onNodeWithText("同时删除仅由这些日记引用的日记图片", useUnmergedTree = true)
            .performTouchInput { click() }
        row.assertIsOn()
        ui.runOnIdle { assertEquals(1, changes) }
        row.performClick().assertIsOff()
    }

    @Test fun dateStepsStopAtTodayAndCountAppearsNearLimit() {
        val today = LocalDate.of(2026, 12, 1)
        ui.setContent {
            FitTheme {
                var day by remember { mutableStateOf(today) }
                Column {
                    DiaryReferenceDay(day, today) { day = it }
                    DiaryLength(18999)
                    DiaryLength(19000)
                    DiaryLength(20001)
                }
            }
        }
        ui.onNodeWithText("18999 / 20000").assertDoesNotExist()
        ui.onNodeWithText("19000 / 20000").assertExists()
        ui.onNodeWithText("超出 1 字，删减后才能保存。").assertExists()
        ui.onNodeWithContentDescription("后一天").assertIsNotEnabled()
        ui.onNodeWithContentDescription("前一天").performClick()
        ui.onNodeWithText("2026-11-30").assertExists()
        ui.onNodeWithContentDescription("后一天").performClick().assertIsNotEnabled()
        ui.onNodeWithText("2026-12-01").assertExists()
    }
}
