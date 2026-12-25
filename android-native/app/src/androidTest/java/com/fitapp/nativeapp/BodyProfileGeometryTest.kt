package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BodyProfileGeometryTest {
    @get:Rule val ui = createComposeRule()

    @Test fun incompleteProfileLeavesRoomBeforeWeight() = checkProfile(390, 1f)

    @Test fun narrowProfileKeepsWrappedHintClearOfEditButton() = checkProfile(320, 1.6f)

    private fun checkProfile(width: Int, scale: Float) {
        var edits = 0
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState()).padding(horizontal = PageGutter),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Glass {
                            Label("个人档案", bold = true)
                            EmptyBodyProfile { edits++ }
                        }
                        BodyCards(json(), jin = false) {}
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        val title = bounds("个人档案")
        val empty = bounds("还没填个人档案")
        val hint = bounds("填一下性别、生日、身高和活动量，就能算出每天消耗。")
        val button = bounds("去填写")
        val weight = bounds("当前体重")
        assertTrue(empty.top - title.bottom >= 21.dp)
        assertTrue(hint.top - empty.bottom >= 6.dp)
        assertTrue(button.top - hint.bottom >= 10.dp)
        assertTrue(weight.top - button.bottom >= 65.dp)
        assertTrue(weight.bottom < bounds("基础围度").top)
        ui.onNodeWithText("去填写").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, edits) }
    }
}
