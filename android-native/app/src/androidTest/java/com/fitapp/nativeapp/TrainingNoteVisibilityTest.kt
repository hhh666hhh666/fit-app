package com.fitapp.nativeapp

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

// 用合成可滚动容器与固定完成底栏驱动训练汇总备注框，不读写真实网络或账户数据。
class TrainingNoteVisibilityTest {
    @get:Rule val compose = createComposeRule()

    private fun noteField() = compose.onNode(hasSetTextAction())

    private fun longNote(lines: Int = 24): String =
        (1..lines).joinToString("\n") { "第${it.toString().padStart(2, '0')}行 训练备注" }

    private fun focusNote() {
        noteField().performSemanticsAction(SemanticsActions.RequestFocus) { action ->
            action()
        }
        compose.waitForIdle()
    }

    private fun setCursor(offset: Int, end: Int = offset) {
        noteField().performSemanticsAction(SemanticsActions.SetSelection) { action ->
            action(offset, end, true)
        }
        compose.waitForIdle()
    }

    private fun noteMetrics(): Triple<Rect, TextLayoutResult, TextRange> {
        val node = noteField().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        val ok = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true
        assertTrue("应能读取备注输入框文本排版", ok)
        assertEquals("应只有一份文本排版结果", 1, layouts.size)
        val selection = node.config[SemanticsProperties.TextSelectionRange]
        return Triple(
            Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat())),
            layouts.single(),
            selection
        )
    }

    private fun assertCursorLineVisibleAndFooterFixed(expectedOffset: Int) {
        val viewportRect = compose.onNodeWithTag("noteViewport").fetchSemanticsNode().boundsInRoot
        val doneRect = compose.onNodeWithTag("noteDone").fetchSemanticsNode().boundsInRoot
        val (fieldRect, layout, selection) = noteMetrics()

        assertEquals("光标位置应符合预期", expectedOffset, selection.end)
        val safeOffset = selection.end.coerceIn(0, layout.layoutInput.text.length)
        val line = layout.getLineForOffset(safeOffset).coerceIn(0, (layout.lineCount - 1).coerceAtLeast(0))
        val lineTop = fieldRect.top + layout.getLineTop(line)
        val lineBottom = fieldRect.top + layout.getLineBottom(line)

        assertTrue("光标行顶部应在视口内（top=$lineTop, viewportTop=${viewportRect.top}）", lineTop >= viewportRect.top - 1f)
        assertTrue("光标行底部应在视口内（bottom=$lineBottom, viewportBottom=${viewportRect.bottom}）", lineBottom <= viewportRect.bottom + 1f)
        assertTrue("固定完成按钮应位于视口下方（doneTop=${doneRect.top}, viewportBottom=${viewportRect.bottom}）", doneRect.top >= viewportRect.bottom - 1f)
        assertTrue("光标行不应被固定完成按钮遮挡（bottom=$lineBottom, doneTop=${doneRect.top}）", lineBottom <= doneRect.top + 1f)
        compose.onNodeWithTag("noteDone").assertIsDisplayed()
    }

    private fun renderSyntheticPage(
        initialNote: String,
        initialViewportHeight: Dp = 260.dp
    ): SyntheticHost {
        val host = SyntheticHost(initialNote, initialViewportHeight)
        compose.setContent {
            val scroll = rememberScrollState()
            host.scroll = scroll
            Column(Modifier.fillMaxWidth()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(host.viewportHeight)
                        .testTag("noteViewport")
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(scroll)
                            .padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Spacer(Modifier.height(48.dp))
                        SummaryNoteField(
                            value = host.note,
                            onChange = { host.note = it },
                            hint = "添加备注…",
                            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp)
                        )
                    }
                }
                NoteLimitWarning(host.note)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .heightIn(min = ButtonHeight)
                        .testTag("noteDone"),
                    propagateMinConstraints = true
                ) {
                    Action("完成", Modifier.fillMaxWidth(), enabled = host.note.length <= WorkoutNoteLimit) {
                        host.doneClicks++
                    }
                }
            }
        }
        compose.waitForIdle()
        return host
    }

    private class SyntheticHost(initialNote: String, initialViewportHeight: Dp) {
        var note by mutableStateOf(initialNote)
        var viewportHeight by mutableStateOf(initialViewportHeight)
        var doneClicks by mutableIntStateOf(0)
        lateinit var scroll: ScrollState
    }

    @Test fun tailAppendTwoLinesKeepsCursorLineVisibleAboveDoneBar() {
        val initial = longNote(24)
        val host = renderSyntheticPage(initialNote = initial, initialViewportHeight = 260.dp)
        compose.runOnIdle { assertTrue("合成长文应可滚动", host.scroll.maxValue > 0) }

        focusNote()
        setCursor(initial.length)
        noteField().assertIsFocused()

        // 模拟软键盘弹出缩小滚动视口后连续输入两行。
        compose.runOnIdle { host.viewportHeight = 170.dp }
        compose.waitForIdle()
        noteField().performTextInput("\n新增第1行")
        compose.waitForIdle()
        noteField().performTextInput("\n新增第2行")
        compose.waitForIdle()

        assertTrue("应完整保留新增两行", host.note.endsWith("新增第1行\n新增第2行"))
        noteField().assertIsFocused()
        compose.runOnIdle { assertTrue("尾行输入后外层容器应向下滚动", host.scroll.value > 0) }
        assertCursorLineVisibleAndFooterFixed(host.note.length)

        compose.onNodeWithTag("noteDone").performClick()
        compose.runOnIdle { assertEquals("固定完成操作应可点击", 1, host.doneClicks) }
    }

    @Test fun middleInsertTwoLinesFollowsCursorWithoutJumpingToEnd() {
        val initial = longNote(24)
        val host = renderSyntheticPage(initialNote = initial, initialViewportHeight = 170.dp)
        val insertAt = initial.indexOf("\n第09行")
        assertTrue("应定位到第08行末尾", insertAt > 0)

        focusNote()
        setCursor(insertAt)
        noteField().assertIsFocused()

        val inserted = "\n中间插1\n中间插2"
        noteField().performTextInput("\n中间插1")
        compose.waitForIdle()
        noteField().performTextInput("\n中间插2")
        compose.waitForIdle()

        assertTrue("应保留中间插入的两行", host.note.contains(inserted))
        assertTrue("应保留末尾原有内容", host.note.endsWith("第24行 训练备注"))
        noteField().assertIsFocused()
        assertCursorLineVisibleAndFooterFixed(insertAt + inserted.length)

        val viewportRect = compose.onNodeWithTag("noteViewport").fetchSemanticsNode().boundsInRoot
        val (fieldRect, layout, _) = noteMetrics()
        val lastLineBottom = fieldRect.top + layout.getLineBottom((layout.lineCount - 1).coerceAtLeast(0))
        compose.runOnIdle {
            assertTrue("中间插入不应强制滚到最底", host.scroll.value < host.scroll.maxValue)
        }
        assertTrue("中间插入时末尾行应仍在视口下方", lastLineBottom > viewportRect.bottom)
    }

    @Test fun deleteLineAtMiddleAndTailKeepsCursorLineVisible() {
        val initial = longNote(24)
        val host = renderSyntheticPage(initialNote = initial, initialViewportHeight = 170.dp)

        // 中间删行
        val deleteMiddleStart = initial.indexOf("第10行")
        val deleteMiddleEnd = initial.indexOf("第11行")
        assertTrue("应定位到第10行完整范围", deleteMiddleStart > 0 && deleteMiddleEnd > deleteMiddleStart)
        focusNote()
        setCursor(deleteMiddleStart, deleteMiddleEnd)
        noteField().performTextInput("")
        compose.waitForIdle()

        assertFalse("中间第10行应已删除", host.note.contains("第10行"))
        assertTrue("相邻行应保留", host.note.contains("第09行") && host.note.contains("第11行"))
        noteField().assertIsFocused()
        assertCursorLineVisibleAndFooterFixed(deleteMiddleStart)
        compose.runOnIdle {
            assertTrue("中间删行不应强制滚到最底", host.scroll.value < host.scroll.maxValue)
        }

        // 尾部删行
        val deleteTailStart = host.note.indexOf("\n第24行")
        assertTrue("应定位到尾部第24行", deleteTailStart > 0)
        setCursor(deleteTailStart, host.note.length)
        noteField().performTextInput("")
        compose.waitForIdle()

        assertFalse("尾部第24行应已删除", host.note.contains("第24行"))
        assertTrue("倒数第二行应成为尾行", host.note.endsWith("第23行 训练备注"))
        noteField().assertIsFocused()
        assertCursorLineVisibleAndFooterFixed(host.note.length)

        compose.onNodeWithTag("noteDone").performClick()
        compose.runOnIdle { assertEquals("删行后完成操作仍应可点击", 1, host.doneClicks) }
    }

    @Test fun noteLimitDoesNotSplitAnEmoji() {
        val body = "字".repeat(499)
        val host = renderSyntheticPage(initialNote = body)
        focusNote()
        setCursor(body.length)
        noteField().performTextInput("🏃")
        compose.waitForIdle()
        assertEquals(body + "🏃", host.note)
        assertCursorLineVisibleAndFooterFixed(501)
        compose.onNodeWithText("备注超过 500 字，请减少 1 字").assertIsDisplayed()
        compose.onNodeWithText("完成").assertIsNotEnabled()
    }

    @Test fun noteInputEnforces500CharLimitAndKeepsDoneAction() {
        val base = (1..40).joinToString("\n") { "第${it.toString().padStart(2, '0')}行备注测试文本内容" }.take(498)
        assertEquals(498, base.length)
        val host = renderSyntheticPage(initialNote = base, initialViewportHeight = 170.dp)

        focusNote()
        setCursor(base.length)
        noteField().performTextInput("12345")
        compose.waitForIdle()

        assertEquals("超出上限时保留用户原文", base + "12345", host.note)
        compose.onNodeWithText("备注超过 500 字，请减少 3 字").assertIsDisplayed()
        compose.onNodeWithText("完成").assertIsNotEnabled()
        noteField().assertIsFocused()
        assertCursorLineVisibleAndFooterFixed(host.note.length)

        setCursor(500, host.note.length)
        noteField().performTextInput("")
        compose.waitForIdle()
        assertEquals(base + "12", host.note)
        compose.onNodeWithText("备注超过 500 字，请减少 3 字").assertDoesNotExist()
        compose.onNodeWithText("完成").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("修正后完成操作应可点击", 1, host.doneClicks) }
    }
}
