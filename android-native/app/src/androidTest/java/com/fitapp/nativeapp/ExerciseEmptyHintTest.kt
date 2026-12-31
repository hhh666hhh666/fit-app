package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExerciseEmptyHintTest {
    @get:Rule val ui = createComposeRule()
    private val presetHint = "这个动作还没有动图和要领。"
    private val customHint = "自定义动作没有动图和要领。"
    private var exercise by mutableStateOf(json())

    private fun render(width: Dp, scale: Float) {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width).verticalScroll(rememberScrollState()).testTag("content")) {
                        ExerciseDetails(exercise) { frame -> Box(frame.testTag("demo")) }
                    }
                }
            }
        }
    }

    private fun checkHint(text: String, wrapped: Boolean) {
        val hint = ui.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        val area = ui.onNodeWithTag("content").getUnclippedBoundsInRoot()
        val bounds = hint.getUnclippedBoundsInRoot()
        assertEquals(area.left, bounds.left)
        assertEquals(area.right, bounds.right)
        assertTrue(ui.onNodeWithText("练到哪里").getUnclippedBoundsInRoot().bottom <= bounds.top)
        val results = mutableListOf<TextLayoutResult>()
        val action = hint.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(action?.invoke(results) == true)
        val layout = results.single()
        assertEquals(TextAlign.Center, layout.layoutInput.style.textAlign)
        assertEquals(wrapped, layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)
        repeat(layout.lineCount) { i ->
            assertEquals(layout.size.width / 2f, (layout.getLineLeft(i) + layout.getLineRight(i)) / 2f, 2f)
        }
    }

    @Test fun blankTargetKeepsPresetHintButAnyDemoDataHidesIt() {
        fun preset(target: String = "", media: Boolean = false, steps: List<String> = emptyList()) =
            json("name" to "预设", "preset" to true, "target" to target, "media" to media, "steps" to steps)
        exercise = preset(target = "   ")
        render(280.dp, 1f)
        checkHint(presetHint, wrapped = false)
        ui.onNodeWithText(customHint).assertDoesNotExist()
        ui.onNodeWithText("主要目标肌").assertDoesNotExist()

        ui.runOnIdle { exercise = preset(target = "背阔肌") }
        ui.onNodeWithText("背阔肌").assertIsDisplayed()
        ui.onNodeWithText(presetHint).assertDoesNotExist()
        ui.runOnIdle { exercise = preset(steps = listOf("保持稳定")) }
        ui.onNodeWithText("保持稳定").assertIsDisplayed()
        ui.onNodeWithText(presetHint).assertDoesNotExist()
        ui.runOnIdle { exercise = preset(media = true) }
        ui.onNodeWithTag("demo").assertIsDisplayed()
        ui.onNodeWithText(presetHint).assertDoesNotExist()
    }

    @Test fun customHintCentersEachLineAtLargeFont() {
        exercise = json("name" to "自建动作", "preset" to false, "muscle" to "chest")
        render(200.dp, 1.6f)
        checkHint(customHint, wrapped = true)
        ui.onNodeWithText(presetHint).assertDoesNotExist()
    }
}
