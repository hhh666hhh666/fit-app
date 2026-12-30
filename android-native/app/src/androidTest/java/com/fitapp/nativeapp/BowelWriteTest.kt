package com.fitapp.nativeapp

import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BowelWriteTest {
    @get:Rule val ui = createComposeRule()

    @Test fun quickAddOpensItsNewRecord() = quickAdd(editExisting = false)
    @Test fun delayedQuickAddDoesNotReplaceTheOpenDraft() = quickAdd(editExisting = true)
    @Test fun delayedQuickAddDoesNotReopenAfterEditingAnotherRecord() =
        quickAdd(editExisting = true, closeEditor = true)

    private fun quickAdd(editExisting: Boolean, closeEditor: Boolean = false) {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        val old = json("id" to 1, "occurredAt" to "2020-01-02T08:00:00", "kind" to "urine", "note" to "原备注")
        val added = json("id" to 2, "occurredAt" to "2020-01-03T08:00:00", "kind" to "stool")
        val release = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                BowelPage(app, "", get = { path ->
                    if (path.startsWith("/bowel/stats")) json()
                    else Arr().apply { if (release.isCompleted) put(added); put(old) }
                }) { kind ->
                    requests.add(kind)
                    withTimeout(15_000L) { release.await() }
                    app.refresh()
                    added
                }
            }
        }
        val quick = hasText("大便") and hasText("按现在记一次")
        try {
            ui.onNode(quick).performScrollTo().performClick()
            ui.onNode(quick).assertIsNotEnabled()
            val note = ui.onNode(hasSetTextAction())
            if (editExisting) {
                ui.onNodeWithText("原备注").performScrollTo().performClick()
                note.performScrollTo().performTextReplacement("尚未保存的备注")
                if (closeEditor) ui.onNodeWithContentDescription("关闭").performClick()
            }
            ui.runOnIdle { release.complete(Unit) }
            ui.onNode(quick).assertIsEnabled()
            ui.runOnIdle { assertEquals(listOf("stool"), requests) }
            if (!editExisting) {
                ui.onNodeWithText("已记一次大便").assertIsDisplayed()
            } else {
                ui.onNodeWithText("已记一次大便").assertDoesNotExist()
                if (closeEditor) note.assertDoesNotExist()
                else note.performScrollTo().assertTextContains("尚未保存的备注").assertIsEnabled()
            }
        } finally {
            release.cancel()
        }
    }

    @Test fun backDuringSaveKeepsFailedEditVisibleForRetry() = retryAfterFailure(delete = false, drag = false)
    @Test fun swipeDuringSaveKeepsFailedEditVisibleForRetry() = retryAfterFailure(delete = false, drag = true)
    @Test fun backDuringDeleteKeepsFailedEditVisibleForRetry() = retryAfterFailure(delete = true, drag = false)
    @Test fun swipeDuringDeleteKeepsFailedEditVisibleForRetry() = retryAfterFailure(delete = true, drag = true)

    private fun retryAfterFailure(delete: Boolean, drag: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = (instrumentation.targetContext.applicationContext as FitApplication).app
        val row = json("id" to 1, "occurredAt" to "2020-01-02T08:00:00", "kind" to "urine", "color" to 2)
        val open = mutableStateOf(true)
        val requests = mutableListOf<Pair<String, String?>>()
        val first = CompletableDeferred<Unit>()
        suspend fun write(path: String, note: String?) {
            requests.add(path to note)
            if (requests.size == 1) withTimeout(15_000L) { first.await() }
        }
        ui.setContent {
            FitTheme {
                if (open.value) BowelEditor(app, row, fresh = false,
                    update = { path, body -> write(path, body.getString("note")) },
                    remove = { path -> write(path, null) }) { open.value = false }
            }
        }
        fun submit() {
            if (delete) {
                ui.onNodeWithText("删除").assertIsDisplayed().assertIsEnabled().performClick()
                ui.onNodeWithText("移到回收站").performClick()
            } else ui.onNodeWithText("保存").assertIsDisplayed().assertIsEnabled().performClick()
        }
        val expected = "/bowel/1" to if (delete) null else "保留这条备注"
        val note = ui.onNode(hasSetTextAction())
        note.performScrollTo().performTextReplacement("保留这条备注")
        try {
            submit()
            ui.runOnIdle { assertEquals(listOf(expected), requests) }
            ui.onNodeWithContentDescription("关闭").assertIsNotEnabled()
            if (drag) {
                ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performTouchInput {
                    swipe(center, center.copy(y = center.y + 800f), durationMillis = 200)
                }
            } else instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            ui.waitForIdle()
            ui.onNodeWithText("编辑记录").assertIsDisplayed()
            ui.runOnIdle { first.completeExceptionally(ApiError(400, "模拟业务拒绝")) }
            ui.onNodeWithText("保存").assertIsDisplayed().assertIsEnabled()
            note.performScrollTo().assertIsDisplayed().assertTextContains("保留这条备注").assertIsEnabled()
            submit()
            ui.onNodeWithText("编辑记录").assertDoesNotExist()
            ui.runOnIdle { assertEquals(listOf(expected, expected), requests) }
        } finally {
            first.cancel()
        }
    }
}
