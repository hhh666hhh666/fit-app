package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkoutSummaryMetricsTest {
    @get:Rule val ui = createComposeRule()

    private fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()

    private fun layout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    @Test fun climbSummaryCentersCaloriesBelowTheThreeMetricsAndOmitsMissingCalories() {
        val climb = Move(1L, "台阶", "cardio", metric = "floors", sets = List(4) { Lift(floors = "10") })
        val data = mutableStateOf(json("durationSec" to 3, "calories" to 100))
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(Modifier.width(335.dp).verticalScroll(rememberScrollState())) {
                        WorkoutDetailCards(data.value, listOf(climb), summary = true) {}
                    }
                }
            }
        }
        ui.waitForIdle()
        captureWorkoutSample("stairs-summary")
        val calories = "本次消耗  100 大卡"
        assertEquals(12.sp, layout("总层数").layoutInput.style.fontSize)
        assertEquals(22.sp, layout("00:03").layoutInput.style.fontSize)
        assertEquals(bounds("00:03").top.value, bounds("40").top.value, 1f)
        assertEquals(26f, (bounds(calories).top - bounds("4").bottom).value, 2f)
        val line = layout(calories)
        assertEquals(1, line.lineCount)
        assertEquals(line.getLineLeft(0), line.size.width - line.getLineRight(0), 2f)
        assertTrue(line.layoutInput.text.spanStyles.any { it.item.color == Ink && it.item.fontSize == 16.sp })

        ui.runOnIdle { data.value = json("durationSec" to 3) }
        ui.onNodeWithText("本次消耗", substring = true).assertDoesNotExist()
    }

    @Test fun narrowMixedSummaryShowsVolumeWithLongTimeAndExplicitZeroCalories() {
        val moves = listOf(Move(1L, "深蹲", "leg", sets = listOf(Lift("80", "5"))),
            Move(2L, "台阶", "cardio", metric = "floors", sets = listOf(Lift(floors = "10"))))
        val data = json("durationSec" to 45296, "totalVolume" to 400, "calories" to 0)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        WorkoutDetailCards(data, moves, summary = true) {}
                    }
                }
            }
        }
        assertTrue(bounds("时长").right < bounds("12:34:56").left)
        assertTrue(bounds("12:34:56").bottom < bounds("2").top)
        assertTrue(bounds("总容量").right < bounds("400").left)
        assertTrue(bounds("400").right < bounds("kg").left)
        assertTrue(bounds("400").bottom < bounds("本次消耗  0 大卡").top)
        ui.onNodeWithText("总层数").assertDoesNotExist()
    }
}
