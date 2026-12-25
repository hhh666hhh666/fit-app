package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExerciseLongNameTest {
    @get:Rule val ui = createComposeRule()

    @Test fun narrowLargeFontKeepsLongNamesAndSourceBadgesReadable() {
        val name = "单臂俯身哑铃划船接转体核心稳定控制练习"
        val english = "Single-Arm Bent-Over Dumbbell Row with Anti-Rotation Core Stabilization"
        fun preset(nameEn: String?) = json("name" to name, "preset" to true,
            "archived" to true, "nameEn" to nameEn, "muscle" to "back")
        var exercise by mutableStateOf(json("name" to name, "preset" to false, "muscle" to "back"))
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter).testTag("content"),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        ExerciseDetails(exercise) {}
                    }
                }
            }
        }
        val area = ui.onNodeWithTag("content").getUnclippedBoundsInRoot()
        fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().let { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(action?.invoke(layouts) == true)
            val layout = layouts.single()
            assertFalse(text, layout.hasVisualOverflow)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            if (text == name || text == english) assertTrue(text, layout.lineCount > 1)
            node.getUnclippedBoundsInRoot().also {
                assertTrue(text, it.left >= area.left && it.right <= area.right)
            }
        }
        fun gap() = ui.onNodeWithText("练到哪里").getUnclippedBoundsInRoot().top - bounds(name).bottom

        assertTrue(bounds(name).right <= bounds("自定义").left)
        ui.onNodeWithText("已下架").assertDoesNotExist()
        ui.runOnIdle { exercise = preset(null) }
        val noSubtitle = gap()
        ui.runOnIdle { exercise = preset("  ") }
        assertEquals(noSubtitle, gap())

        ui.runOnIdle { exercise = preset(english) }
        ui.onNodeWithText("自定义").assertDoesNotExist()
        val title = bounds(name)
        val badge = bounds("已下架")
        val subtitle = bounds(english)
        assertTrue(title.right <= badge.left)
        assertTrue(maxOf(title.bottom, badge.bottom) <= subtitle.top)
        assertTrue(subtitle.bottom <= ui.onNodeWithText("练到哪里").getUnclippedBoundsInRoot().top)
        assertTrue(gap() > noSubtitle)
    }
}
