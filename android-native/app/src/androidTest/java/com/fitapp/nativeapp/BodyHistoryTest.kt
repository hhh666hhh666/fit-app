package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BodyHistoryTest {
    @get:Rule val ui = createComposeRule()

    @Test fun compactDetailsKeepSignedChangeSeparateAndNoteBesideTime() {
        val row = json("date" to "2026-12-05T07:25:00", "weight" to 70.1, "bodyFat" to 17,
            "chest" to 97.0, "waist" to 77, "hip" to 93, "arm" to 34, "diff" to 0.2, "note" to "晨起测量")
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Box(Modifier.requiredWidth(321.dp)) { BodyHistoryRow(row, true, null, true, {}, {}) }
                }
            }
        }
        fun rect(text: String) = ui.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val time = rect("12月5日 07:25")
        val note = rect("晨起测量")
        val weight = rect("140.2 斤")
        val summary = rect("体脂 17.0% · 胸 97 · 腰 77 · 臀 93 · 臂 34")
        val diff = rect("+0.4")
        assertTrue(time.right < note.left && note.right < weight.left && note.top < time.bottom)
        assertTrue(time.bottom < summary.top && summary.right < diff.left && diff.top < summary.bottom)
        assertEquals(weight.right.value, diff.right.value, 1f)
    }

    @Test fun recordWithoutWeightKeepsOnlyReportedFieldsAndSelection() {
        val row = json("date" to "2026-01-02T19:08:00", "arm" to 34.5)
        var toggled = false
        ui.setContent { FitTheme { BodyHistoryRow(row, false, true, true, {}, { toggled = true }) } }
        ui.onNodeWithText("1月2日 19:08").assertIsSelected().assertTextContains("臂 34.5").performClick()
        ui.onNodeWithText("kg", substring = true).assertDoesNotExist()
        ui.runOnIdle { assertTrue(toggled) }
    }
}
