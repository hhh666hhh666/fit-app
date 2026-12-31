package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PressBehaviorTest {
    @get:Rule val ui = createComposeRule()

    @Test fun diaryLongPressSelectsOnceWithoutOpeningAndNextTapToggles() {
        val row = json("title" to "晨练", "writtenAt" to "2026-12-25T09:00")
        val events = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                var selecting by remember { mutableStateOf(false) }
                var selected by remember { mutableStateOf(false) }
                DiaryListRow(row, selecting, selected, toggle = {
                    selecting = true
                    selected = !selected
                    events += "选择"
                }, open = { events += "打开" })
            }
        }
        val entry = ui.onNodeWithText("晨练")
        entry.performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("打开"), events) }
        entry.performTouchInput { longClick() }
        ui.runOnIdle { assertEquals(listOf("打开", "选择"), events) }
        entry.performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("打开", "选择", "选择"), events) }
    }

    @Test fun leavingEitherTargetCancelsPressAndNextTapStillWorks() {
        val events = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                Column(Modifier.padding(24.dp)) {
                    val target = Modifier.size(64.dp)
                    Box(target.testTag("tap").fitClick(role = Role.Button, onClickLabel = "返回") {
                        events += "返回"
                    })
                    Box(target.testTag("hold").fitCombinedClick(
                        onLongClickLabel = "选择", onLongClick = { events += "选择" }
                    ) { events += "打开" })
                }
            }
        }
        val tap = ui.onNodeWithTag("tap")
        val hold = ui.onNodeWithTag("hold")
        assertEquals("返回", tap.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        assertEquals("选择", hold.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        for (target in listOf(tap, hold)) {
            target.performTouchInput {
                down(center)
                moveTo(center + Offset(84.dp.toPx(), 0f))
                up()
            }
        }
        ui.runOnIdle { assertEquals(emptyList<String>(), events) }
        tap.performTouchInput { click() }
        hold.performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("返回", "打开"), events) }
    }

    @Test fun originalUploadLabelAndKnobToggleTheSameSwitchOnceEach() {
        val changes = mutableListOf<Boolean>()
        ui.setContent {
            FitTheme {
                var checked by remember { mutableStateOf(false) }
                OriginalUploadSwitch(checked) { checked = it; changes += it }
            }
        }
        val row = ui.onNode(isToggleable())
        row.assertIsOff().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        ui.onNodeWithText("小图片原图上传", useUnmergedTree = true).performTouchInput { click() }
        row.assertIsOn().performTouchInput { click(centerRight - Offset(22.dp.toPx(), 0f)) }
        row.assertIsOff()
        ui.runOnIdle { assertEquals(listOf(true, false), changes) }
    }

    @Test fun radioRowsOnlyChangeOnEnabledTaps() {
        var enabled by mutableStateOf(true)
        val changes = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                var active by remember { mutableStateOf("高") }
                Column {
                    for (quality in listOf("高", "中")) {
                        Box(Modifier.size(80.dp, 52.dp).testTag(quality)
                            .fitSelectable(quality == active, enabled, Role.RadioButton) {
                                active = quality
                                changes += quality
                            })
                    }
                }
            }
        }
        val high = ui.onNodeWithTag("高")
        val medium = ui.onNodeWithTag("中")
        high.assertIsSelected()
        medium.assertIsNotSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performTouchInput { click() }
        medium.assertIsSelected()
        high.assertIsNotSelected()
        ui.runOnIdle { enabled = false }
        high.assertIsNotEnabled().performTouchInput { click() }
        medium.assertIsNotEnabled().assertIsSelected()
        ui.runOnIdle { assertEquals(listOf("中"), changes) }
    }

    @Test fun disabledPressHandlersIgnoreRealTapsAndLongPresses() {
        var calls = 0
        ui.setContent {
            FitTheme {
                Column(Modifier.padding(24.dp)) {
                    val target = Modifier.size(56.dp)
                    Box(target.testTag("tap").fitClick(enabled = false) { calls++ })
                    Box(target.testTag("hold").fitCombinedClick(enabled = false, onLongClick = { calls++ }) { calls++ })
                    Box(target.testTag("switch").fitToggleable(value = true, enabled = false) { calls++ })
                    Box(target.testTag("option").fitSelectable(selected = true, enabled = false) { calls++ })
                }
            }
        }
        for (tag in listOf("tap", "hold", "switch", "option")) {
            ui.onNodeWithTag(tag).assertIsNotEnabled().performTouchInput { click() }
        }
        ui.onNodeWithTag("hold").performTouchInput { longClick() }
        ui.onNodeWithTag("switch").assertIsOn()
        ui.onNodeWithTag("option").assertIsSelected()
        ui.runOnIdle { assertEquals(0, calls) }
    }
}
