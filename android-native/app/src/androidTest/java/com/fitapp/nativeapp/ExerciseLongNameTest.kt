package com.fitapp.nativeapp

import androidx.activity.ComponentActivity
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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExerciseLongNameTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun archivedRowKeepsBadgeBesideNameAndMuscleBelowAtLargeFont() {
        val short = "杠铃卧推"
        val long = "单臂俯身哑铃划船接转体核心稳定控制练习"
        var name by mutableStateOf(short)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(280.dp)) {
                        ArchivedExerciseRow(json("id" to 1, "name" to name, "muscle" to "chest"),
                            enabled = true, onSelect = {}, onCopy = {}, onDelete = {}, onDetails = {})
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        ui.onNodeWithText("复制").assertDoesNotExist()
        ui.onNodeWithText("已下架", useUnmergedTree = true).assertHasNoClickAction()
        val gap = bounds("已下架").left - bounds(short).right
        assertTrue(gap in 0.dp..14.dp)
        ui.runOnIdle { name = long }
        val title = ui.onNodeWithText(long, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        title.assertTextFits(long, results.single())
        assertTrue(results.single().lineCount > 1)
        val badge = bounds("已下架")
        assertTrue(bounds(long).right <= badge.left)
        assertTrue(badge.right <= bounds("›").left)
        assertTrue(maxOf(bounds(long).bottom, badge.bottom) <= bounds("胸").top)
    }

    @Test fun archivedMenuRoutesActionsAndRequiresConfirmationToHide() {
        val name = "下架示例·杠铃卧推"
        val exercise = json("id" to 2, "name" to name, "muscle" to "chest")
        val actions = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                ArchivedExerciseRow(exercise, enabled = true, onSelect = { actions.add("select") },
                    onCopy = { actions.add("copy") }, onDelete = { actions.add("delete") },
                    onDetails = { actions.add("details") })
            }
        }
        fun tap(label: String) = ui.onNodeWithText(label).assertIsDisplayed().performClick()
        val copy = "复制一份为自定义动作"
        val hide = "删除（只对自己隐藏）"
        val details = "查看动作详情"
        tap(name)
        val positions = listOf(copy, hide, details, "取消").map {
            ui.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot().top
        }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
        captureWorkoutSample("archived-menu")
        tap("取消")
        ui.onNodeWithText(copy).assertDoesNotExist()
        tap(name)
        tap(hide)
        ui.onNodeWithText("删除动作").assertIsDisplayed()
        ui.onNodeWithText("过去的训练和计划都不受影响", substring = true).assertIsDisplayed()
        tap("取消")
        assertTrue(actions.isEmpty())
        tap(name)
        tap(copy)
        tap(name)
        tap(details)
        tap(name)
        tap(hide)
        assertEquals(listOf("copy", "details"), actions)
        tap("删除")
        ui.waitUntil(5000) { ui.activity.hasWindowFocus() }
        ui.onNodeWithText(name).performTouchInput { longClick(durationMillis = 900L) }
        ui.onNodeWithText(copy).assertDoesNotExist()
        assertEquals(listOf("copy", "details", "delete", "select"), actions)
    }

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
            node.assertTextFits(text, layout)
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
