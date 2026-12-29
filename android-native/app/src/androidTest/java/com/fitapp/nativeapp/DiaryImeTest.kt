package com.fitapp.nativeapp

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DiaryImeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @Volatile private var ime = 0

    @Test fun keyboardAndSaveKeepHeaderDateAndToolsInPlace() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        // 合成空草稿只接收焦点。直接切换 dirty 显示保存按钮，不读写账号草稿。
        val draft = Draft(app, 0L, json("writtenAt" to "2026-01-08T10:30:00"), restored = false)
        ui.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        ui.setContent {
            val bottom = WindowInsets.ime.getBottom(LocalDensity.current)
            SideEffect { ime = bottom }
            FitTheme {
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    Box(Modifier.width(320.dp).fillMaxHeight().testTag("diary-window")) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                            DiaryEntryContent(draft)
                        }
                    }
                }
            }
        }
        val anchors = listOf("写日记", "编辑", "预览", "2026-01-08", "粗体").associateWith {
            ui.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot().top
        }
        val field = ui.onAllNodes(hasSetTextAction())[1]
        val host = ui.onNodeWithTag("diary-window")
        val initialHeight = host.fetchSemanticsNode().size.height
        val beforeHeight = field.fetchSemanticsNode().size.height
        field.performTouchInput { click() }
        ui.waitUntil(5000) { ime > 0 && host.fetchSemanticsNode().size.height < initialHeight }
        ui.runOnIdle { draft.dirty = true }
        for ((label, top) in anchors) {
            val after = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(label, top.value, after.top.value, 2f)
        }
        val body = field.assertIsFocused().assertIsDisplayed().fetchSemanticsNode()
        val window = host.fetchSemanticsNode().boundsInRoot
        assertTrue("正文位于键盘上方", body.positionInRoot.y + body.size.height <= window.bottom + 1f)
        if (body.positionInRoot.y + beforeHeight > window.bottom + 1f) {
            assertTrue("正文随可用空间缩短", body.size.height < beforeHeight)
        }
        ui.onNodeWithText("保存").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("预览").performClick()
        ui.onNodeWithText("还没有内容").assertIsDisplayed()
        ui.onNodeWithText("编辑").performClick()
        ui.onNodeWithText("放弃草稿").performScrollTo().assertIsDisplayed()
    }

    @Test fun reducedViewportTracksMiddleAndTailWithoutLosingText() {
        val initial = (1..60).joinToString("\n") { "日记第${it}行" }
        var value by mutableStateOf(TextFieldValue(initial))
        var height by mutableStateOf(260.dp)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                    Box(Modifier.width(248.dp).height(height).testTag("body-window")) {
                        DiaryBody(value) { value = it }
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        val middle = initial.indexOf("\n日记第31行")
        field.performSemanticsAction(SemanticsActions.SetSelection) { it(middle, middle, true) }
        assertCursorVisible(middle)
        ui.runOnIdle { height = 88.dp }
        assertCursorVisible(middle)
        val addition = "\n中间新增一行"
        field.performTextInput(addition)
        assertCursorVisible(middle + addition.length)
        val end = initial.length + addition.length
        field.performSemanticsAction(SemanticsActions.SetSelection) { it(end, end, true) }
        field.performTextInput("\n末行")
        val expected = initial.replaceRange(middle, middle, addition) + "\n末行"
        assertCursorVisible(expected.length)
        ui.runOnIdle { assertEquals(expected, value.text) }
    }

    private fun assertCursorVisible(offset: Int) {
        val window = ui.onNodeWithTag("body-window").fetchSemanticsNode().boundsInRoot
        val field = ui.onNode(hasSetTextAction()).assertIsFocused().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(field.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
        assertEquals(offset, field.config[SemanticsProperties.TextSelectionRange].end)
        val layout = layouts.single()
        val line = layout.getLineForOffset(offset)
        val top = field.positionInRoot.y + layout.getLineTop(line)
        val bottom = field.positionInRoot.y + layout.getLineBottom(line)
        assertTrue("第 ${line + 1} 行范围 $top..$bottom 超出 $window",
            top >= window.top - 1f && bottom <= window.bottom + 1f)
    }
}
