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
