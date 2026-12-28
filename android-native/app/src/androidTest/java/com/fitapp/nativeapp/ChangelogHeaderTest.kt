package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ChangelogHeaderTest {
    @get:Rule val ui = createComposeRule()
    private var admin by mutableStateOf(false)
    private var dev by mutableStateOf(true)
    private var backs = 0

    private fun render(width: Dp, fontScale: Float) {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.width(width).testTag("header")) {
                        ChangelogHeader(admin, dev, { backs++ }) { dev = !dev }
                    }
                }
            }
        }
    }

    private fun checkHeader() {
        val viewport = ui.onNodeWithTag("header").getUnclippedBoundsInRoot()
        val back = ui.onNodeWithContentDescription("返回").assertIsDisplayed().getUnclippedBoundsInRoot()
        fun bounds(text: String) = ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().let { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(action?.invoke(layouts) == true)
            node.assertTextFits(text, layouts.single())
            node.getUnclippedBoundsInRoot().also {
                assertTrue(text, it.left >= back.right && it.right <= viewport.right)
                assertTrue(text, it.top >= viewport.top && it.bottom <= viewport.bottom)
            }
        }
        val version = bounds("当前 v${BuildConfig.VERSION_NAME.substringBefore('-')}")
        val title = bounds("更新日志")
        assertTrue(version.bottom <= title.top)
        assertEquals(version.left, title.left)
        assertEquals((title.top.value + title.bottom.value) / 2f, (back.top.value + back.bottom.value) / 2f, .6f)
        if (admin) {
            bounds("开发细节")
            val chip = ui.onNodeWithText("开发细节").assertHasClickAction().getUnclippedBoundsInRoot()
            assertTrue(chip.right <= viewport.right && chip.left >= back.right)
            assertTrue(chip.left >= maxOf(version.right, title.right) || chip.top >= title.bottom)
        } else ui.onNodeWithText("开发细节").assertDoesNotExist()
    }

    @Test fun regularHeaderKeepsVersionAndBackWhenAdminIsNotConfirmed() {
        render(390.dp, 1f)
        checkHeader()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.runOnIdle { assertEquals(1, backs) }
        ui.runOnIdle { admin = true }
        checkHeader()
        ui.onNodeWithText("开发细节").assertIsSelected()
    }

    @Test fun narrowLargeFontKeepsAdminToggleUsableAndHidesItAfterAccessChanges() {
        admin = true
        render(320.dp, 1.5f)
        checkHeader()
        ui.onNodeWithText("开发细节").assertIsSelected().performClick().assertIsNotSelected()
        ui.onNodeWithText("开发细节").performClick().assertIsSelected()
        ui.runOnIdle { admin = false }
        checkHeader()
    }
}
