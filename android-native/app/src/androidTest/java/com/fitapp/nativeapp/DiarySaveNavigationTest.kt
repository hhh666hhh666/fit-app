package com.fitapp.nativeapp

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test

class DiarySaveNavigationTest {
    @get:Rule val ui = createComposeRule()

    @Test fun reopeningSameDraftBeforeSuccessFollowsTheSavedEntry() = finishWrite(reopen = true)
    @Test fun completingWhileAnotherDiaryIsOpenDoesNotReplaceIt() = finishWrite(reopen = false)
    @Test fun uncertainResultStillRequiresReviewAfterReopening() = finishWrite(reopen = true, uncertain = true)

    @Test fun zeroIdDoesNotClearPendingDraft() = finishWrite(reopen = true, uncertain = true, result = json("id" to 0))

    @Test fun savedIdentityMustBePositiveAndMatchAnExistingEntry() {
        assertEquals(28L, savedDiaryId(0, json("id" to 28)))
        assertEquals(28L, savedDiaryId(28, json("id" to 28L)))
        for (result in listOf(json(), json("id" to -2), json("id" to 28.5), json("id" to 29))) {
            val failure = runCatching { savedDiaryId(28, result) }.exceptionOrNull()
            assertEquals(-1, (failure as ApiError).code)
        }
    }

    @Test fun disposingPreviousEditorDoesNotCloseTheReopenedCleanDraft() {
        val app = isolatedApp()
        runBlocking(Dispatchers.Main) {
            val id = UUID.randomUUID().mostSignificantBits or Long.MIN_VALUE
            check(memoryDraft(app, id) == null && app.load(draftKey(id)) == null)
            val draft = draftFor(app, id)
            val old = launch(start = CoroutineStart.UNDISPATCHED) { draft.bindEditor {} }
            val incoming = launch(start = CoroutineStart.UNDISPATCHED) {
                draftFor(app, id).bindEditor { assertSame(draft, it) }
            }
            try {
                old.cancelAndJoin()
                assertSame(draft, memoryDraft(app, id))
                assertTrue(draft.current)
            } finally {
                incoming.cancelAndJoin()
            }
            assertFalse(draft.current)
            assertNull(memoryDraft(app, id))
        }
    }

    private fun isolatedApp(): FitApp {
        Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000L) { app.ready }
        ui.runOnIdle { check(app.userId == 0L && app.stack.size == 1 && app.uploads.isEmpty()) }
        return app
    }

    private fun finishWrite(reopen: Boolean, uncertain: Boolean = false, result: Obj? = null) {
        val app = isolatedApp()
        runBlocking(Dispatchers.Main) {
            // Negative keys are isolated from real entries and the shared new-entry draft.
            val id = UUID.randomUUID().mostSignificantBits or Long.MIN_VALUE
            check(memoryDraft(app, id) == null && app.load(draftKey(id)) == null)
            val draft = draftFor(app, id)
            val entered = CompletableDeferred<Unit>()
            val response = CompletableDeferred<Obj>()
            try {
                app.go("diary")
                app.go("diary-entry", id)
                val first = app.stack.last()
                draft.edit(TextFieldValue("正在编辑"))
                draft.save {
                    entered.complete(Unit)
                    response.await()
                }
                withTimeout(10_000L) { entered.await() }
                app.back()
                draft.releaseIfClean()
                app.go("diary-entry", if (reopen) id else 501L)
                val second = app.stack.last()
                assertNotEquals(first.instance, second.instance)
                if (reopen) assertSame(draft, draftFor(app, id))
                if (result != null) response.complete(result)
                else if (uncertain) response.completeExceptionally(ApiError(-1, "保存结果未确认"))
                else response.complete(json("id" to 502L))
                withTimeout(10_000L) { while (draft.saving) delay(10) }
                assertEquals(3, app.stack.size)
                assertEquals("diary", app.stack[1].route)
                if (uncertain) {
                    assertEquals(second, app.stack.last())
                    assertTrue(draft.current && draft.dirty && draft.uncertain)
                    val stored = Obj(app.load(draftKey(id))!!)
                    assertTrue(stored.getBoolean("pending"))
                    assertEquals("正在编辑", stored.getString("content"))
                } else {
                    assertNull(memoryDraft(app, id))
                    assertNull(app.load(draftKey(id)))
                    assertTrue(draft.closed && !draft.uncertain && !draft.dirty)
                    if (reopen) {
                        assertEquals("diary-entry", app.stack.last().route)
                        assertEquals(502L, app.stack.last().id)
                        assertNotEquals(second.instance, app.stack.last().instance)
                    } else assertEquals(second, app.stack.last())
                }
            } finally {
                response.completeExceptionally(ApiError(-1, "测试结束"))
                withTimeout(10_000L) {
                    while (draft.saving) delay(10)
                    if (draft.current) draft.discard()
                    while (draft.saving) delay(10)
                }
                while (app.stack.size > 1) app.back()
            }
        }
    }
}
