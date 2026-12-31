package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DiaryViewerRefreshTest {
    @get:Rule val ui = createComposeRule()
    private val diary = AlbumRow("diary", 17)
    private val meal = AlbumRow("diet", 17)

    @Test fun refreshKeepsTheViewedOccurrenceButAnAccountOrDocumentChangeClosesIt() {
        var doc by mutableStateOf(parseDiary(listOf(diary, meal, diary).joinToString("\n") { it.markdown() }))
        var epoch by mutableIntStateOf(1)
        var revision by mutableIntStateOf(1)
        lateinit var state: DiaryPhotoSession
        ui.setContent {
            val photos = rememberDiaryPhotos(doc, epoch, revision)
            SideEffect { state = photos }
        }
        val first = ui.runOnIdle {
            state.ready.putAll(mapOf(0 to diary, 1 to meal, 2 to diary))
            state.viewer = 2
            state.deleted(meal.path)
            revision++
            state
        }
        ui.runOnIdle {
            assertNotSame(first, state)
            assertTrue(state.removed.isEmpty())
            assertEquals(2, state.viewer)
            assertEquals(listOf(0, 2), diaryViewer(state.ready, 2)!!.positions)
            doc = parseDiary(diary.markdown())
        }
        ui.runOnIdle {
            assertNull(state.viewer)
            assertTrue(state.ready.isEmpty())
            state.ready[0] = diary
            state.viewer = 0
            epoch++
        }
        ui.runOnIdle {
            assertNull(state.viewer)
            assertTrue(state.ready.isEmpty())
        }
    }

    @Test fun networkFailureDoesNotDismissTheViewerButMissingPhotoRemovesEveryOccurrence() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        val doc = parseDiary(listOf(diary, meal, diary).joinToString("\n") { it.markdown() })
        var revision by mutableIntStateOf(0)
        lateinit var state: DiaryPhotoSession
        ui.setContent {
            FitTheme {
                val photos = rememberDiaryPhotos(doc, 1, revision)
                SideEffect { state = photos }
                if (revision > 0) key(photos) {
                    DiaryPhoto(app, load = {
                        throw if (revision == 1) ApiError(-2, "网络异常") else ApiError(404, "不存在")
                    }, missing = { photos.deleted(diary.path) }) {}
                }
            }
        }
        ui.runOnIdle {
            state.ready.putAll(mapOf(0 to diary, 1 to meal, 2 to diary))
            state.viewer = 2
            revision++
        }
        ui.onNodeWithText("重试").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(2, state.viewer)
            revision++
        }
        ui.onNodeWithText("图片已删除").assertIsDisplayed()
        ui.runOnIdle {
            assertNull(state.viewer)
            assertEquals(mapOf(1 to meal), state.ready)
            assertTrue(state.removed[diary.path] == true)
        }
    }
}
