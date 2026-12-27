package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OverviewSpacingTest {
    @get:Rule val ui = createComposeRule()

    @Test fun reclaimSpacingWhenEvenTwoRowsWouldNotFit() {
        val last = json("id" to 7, "title" to "上肢", "createdAt" to "2026-01-02T11:00:00")
        val detail = json("blocks" to listOf("卧推", "划船", "推举").map { name ->
            json("name" to name, "metric" to "weight", "sets" to listOf(json("weight" to 20, "reps" to 8)))
        })
        var available by mutableIntStateOf(10000)
        var reclaimed by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LastSession(last, detail, available, true, false, 12.dp) { reclaimed = true }
                }
            }
        }
        ui.onNodeWithText("推举", useUnmergedTree = true).assertExists()
        ui.runOnIdle {
            assertFalse(reclaimed)
            available = 0
        }
        ui.onNodeWithContentDescription("展开").assertIsDisplayed()
        ui.onNodeWithText("划船", useUnmergedTree = true).assertIsDisplayed()
        ui.runOnIdle { assertTrue(reclaimed) }
        ui.onNodeWithContentDescription("展开").performClick()
        ui.onNodeWithText("推举", useUnmergedTree = true).assertIsDisplayed()
    }
}
