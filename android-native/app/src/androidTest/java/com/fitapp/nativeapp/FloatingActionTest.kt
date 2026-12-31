package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FloatingActionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun foldedButtonKeepsItsPositionNameAndAction() {
        var open by mutableStateOf(true)
        var hits = 0
        ui.setContent {
            FitTheme {
                Box(Modifier.fillMaxSize().padding(18.dp)) {
                    FitFloatingAction("写一篇", Icons.Outlined.Edit, { hits++ },
                        Modifier.align(Alignment.BottomEnd), expanded = open)
                }
            }
        }
        val expanded = ui.onNodeWithText("写一篇").assertHasClickAction().getUnclippedBoundsInRoot()
        ui.runOnIdle { open = false }
        val folded = ui.onNodeWithContentDescription("写一篇").assertIsDisplayed().assertHasClickAction()
        folded.assertWidthIsEqualTo(52.dp).assertHeightIsEqualTo(52.dp)
        ui.onNodeWithText("写一篇").assertDoesNotExist()
        val circle = folded.getUnclippedBoundsInRoot()
        assertEquals(expanded.right, circle.right)
        assertEquals(expanded.bottom, circle.bottom)
        assertTrue(expanded.left < circle.left)
        folded.performClick()
        ui.runOnIdle { open = true }
        ui.onNodeWithText("写一篇").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(2, hits) }
    }
}
