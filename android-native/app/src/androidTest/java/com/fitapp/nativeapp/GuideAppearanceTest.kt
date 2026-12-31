package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GuideAppearanceTest {
    @get:Rule val ui = createComposeRule()
    private val app get() =
        (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app

    private fun layout(text: String): TextLayoutResult {
        val node = ui.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    @Test fun guideUsesTintedExamplesWithoutRecoloringDiarySnippets() {
        ui.setContent {
            FitTheme {
                Column {
                    LifeMarkdown(app, "```\nAccept: application/json\n```\n返回 `200`", agentGuide = true)
                    LifeMarkdown(app, "日记 `片段`", diary = true)
                }
            }
        }
        val example = layout("Accept: application/json").layoutInput.style
        assertEquals(13.sp, example.fontSize)
        assertEquals(FontFamily.Monospace, example.fontFamily)
        assertEquals(Tint, layout("返回 200").layoutInput.text.spanStyles.single().item.background)
        assertEquals(Wash, layout("日记 片段").layoutInput.text.spanStyles.single().item.background)
    }

    @Test fun releaseNotesIndentPlainAndUnorderedLinesOnlyOnce() {
        ui.setContent {
            FitTheme {
                Column { LifeMarkdown(app, "首次发布\n- 调整排版\n1. 第一步", changelog = true) }
            }
        }
        val points = ui.onAllNodesWithText("•", useUnmergedTree = true).assertCountEquals(2)
        listOf("首次发布", "调整排版").forEachIndexed { index, title ->
            val point = points[index].getUnclippedBoundsInRoot()
            val text = ui.onNodeWithText(title).getUnclippedBoundsInRoot()
            assertTrue(point.right < text.left)
            assertEquals(point.top, text.top)
        }
        ui.onNodeWithText("1. 第一步").assertIsDisplayed()
    }
}
