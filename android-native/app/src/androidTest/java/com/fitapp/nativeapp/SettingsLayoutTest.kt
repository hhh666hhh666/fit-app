package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsLayoutTest {
    @get:Rule val ui = createComposeRule()

    private val pending = CompletableDeferred<Unit>()
    private var submissions = 0

    private fun render(width: Dp, scale: Float) {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            var checked by remember { mutableStateOf(true) }
            var value by remember { mutableStateOf("12.34") }
            var saved by remember { mutableStateOf(false) }
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width)) {
                        PageHeader("设置", true, {}) {
                            SaveAction(app, if (saved) "已保存" else "保存", enabled = !saved, inHeader = true) {
                                submissions++
                                pending.await()
                                saved = true
                            }
                        }
                        Column(Modifier.padding(horizontal = PageGutter + CardInset)) {
                            OriginalUploadSwitch(checked) { checked = it }
                            if (checked) OriginalThreshold(value) { value = it }
                        }
                    }
                }
            }
        }
    }

    private fun checkLayout() {
        val title = ui.onNodeWithText("设置").getUnclippedBoundsInRoot()
        val save = ui.onNodeWithText("保存").assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        assertTrue(save.left > title.right && save.top < title.bottom && save.bottom > title.top)
        assertTrue(save.bottom - save.top >= 47.5.dp)
        val field = ui.onNodeWithContentDescription("原图上限，单位 MB").assertIsDisplayed()
        val input = field.getUnclippedBoundsInRoot()
        val unit = ui.onNodeWithText("MB").assertIsDisplayed().getUnclippedBoundsInRoot()
        val reset = ui.onNodeWithText("恢复默认").assertIsDisplayed()
        val action = reset.getUnclippedBoundsInRoot()
        assertTrue(input.right <= unit.left && unit.right <= action.left)
        assertTrue(input.top < unit.bottom && unit.top < input.bottom && action.top < unit.bottom && unit.top < action.bottom)
        reset.performClick()
        field.assertTextContains("2")
    }

    @Test fun headerActionPreventsDuplicatesWhileSaving() {
        render(390.dp, 1f)
        checkLayout()
        try {
            ui.onNodeWithText("保存").performClick()
            ui.onNodeWithText("处理中…").assertIsNotEnabled().performTouchInput { click() }
            ui.runOnIdle { assertEquals(1, submissions) }
        } finally {
            pending.complete(Unit)
        }
        ui.waitUntil(4000) { ui.onAllNodesWithText("已保存").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("已保存").assertIsNotEnabled()
    }

    @Test fun largeTextKeepsThresholdResetAndSwitchReachable() {
        render(320.dp, 1.3f)
        checkLayout()
        val toggle = ui.onNodeWithText("小图片原图上传")
        toggle.assertIsOn().performClick().assertIsOff()
        ui.onNodeWithContentDescription("原图上限，单位 MB").assertDoesNotExist()
        toggle.performClick().assertIsOn()
        ui.onNodeWithContentDescription("原图上限，单位 MB").assertTextContains("2")
    }
}
