package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FoodOverlapTest {
    @get:Rule val ui = createComposeRule()

    @Test fun outgoingReadSucceedsBeforeCurrentReadFails() = overlap(outgoingFirst = true)
    @Test fun outgoingReadSucceedsAfterCurrentReadFails() = overlap(outgoingFirst = false)

    private fun overlap(outgoingFirst: Boolean) {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        val original = ui.runOnIdle { app.stack.toList() }
        val initial = json("id" to 7, "name" to "old-name", "aliases" to listOf("old-alias"),
            "kcal" to 60, "protein" to 0.3, "carb" to 15, "fat" to 0.3, "sodium" to 1)
        val renamed = Obj(initial.toString()).put("name", "first-name")
        val write = CompletableDeferred<Unit>()
        val reads = mutableListOf<CompletableDeferred<Obj>>()
        val writes = mutableListOf<Obj>()
        val updates = FoodUpdates(get = { path ->
            assertEquals("/foods/7", path)
            if (!write.isCompleted) initial else CompletableDeferred<Obj>().also { reads.add(it) }.await()
        }, put = { path, body ->
            assertEquals("/foods/7", path)
            writes.add(body)
            if (writes.size == 1) write.await()
            app.refresh()
            Obj(body.toString()).put("id", 7)
        })
        var outgoing by mutableStateOf(true)
        var reopened by mutableStateOf(false)
        val current = hasAnyAncestor(hasTestTag("reopened"))
        fun field(value: String) = ui.onNode(current and hasSetTextAction() and hasText(value))
        fun assertBlocked() {
            ui.onNode(current and hasText("保存") and isEnabled()).assertDoesNotExist()
            ui.runOnIdle { assertEquals(1, writes.size) }
        }

        try {
            ui.runOnIdle { app.go("food-edit", 7) }
            ui.setContent {
                FitTheme {
                    CompositionLocalProvider(LocalPanelApp provides app) {
                        // 把退场帧固定到两次回读结束，两页共用同一个账号和写入任务。
                        Box {
                            if (outgoing) FoodEditor(app, 7, "", updates)
                            if (reopened) Box(Modifier.testTag("reopened")) {
                                FoodEditor(app, 7, "", updates)
                            }
                        }
                    }
                }
            }
            ui.onNode(hasSetTextAction() and hasText("old-name"))
                .performScrollTo().performTextReplacement("first-name")
            ui.onNodeWithText("保存").performClick()
            ui.runOnIdle {
                assertEquals("first-name", writes.single().str("name"))
                app.back()
                app.go("food-edit", 7)
                reopened = true
            }
            field("old-name").assertExists()
            ui.runOnIdle { write.complete(Unit) }
            // 两个编辑页按挂载顺序发起 GET，分别控制返回顺序。
            val (oldRead, newRead) = ui.runOnIdle { assertEquals(2, reads.size); reads.toList() }
            if (outgoingFirst) ui.runOnIdle { oldRead.complete(renamed) }
            assertBlocked()
            ui.runOnIdle { newRead.completeExceptionally(ApiError(-2, "回读失败")) }
            ui.onNode(current and hasText("回读失败")).assertExists()
            if (!outgoingFirst) ui.runOnIdle { oldRead.complete(renamed) }
            ui.runOnIdle { outgoing = false }
            field("old-alias").performScrollTo().performTextReplacement("new-alias")
            assertBlocked()
            ui.onNode(current and hasText("重试")).performScrollTo().performClick()
            assertBlocked()
            ui.runOnIdle {
                assertEquals(3, reads.size)
                reads.last().complete(renamed)
            }
            field("first-name").assertExists()
            field("new-alias").assertExists()
            ui.onNode(current and hasText("保存")).assertIsEnabled().performClick()
            ui.runOnIdle {
                assertEquals(2, writes.size)
                assertEquals("first-name", writes.last().getString("name"))
                assertEquals(listOf("new-alias"), writes.last().getJSONArray("aliases").texts())
                assertEquals(original, app.stack.toList())
            }
        } finally {
            ui.runOnIdle {
                reopened = false
                outgoing = false
                write.cancel()
                reads.forEach { it.cancel() }
                app.stack.clear()
                app.stack.addAll(original)
            }
        }
    }
}
