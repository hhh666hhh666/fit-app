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
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BodyEntryTest {
    @get:Rule val ui = createComposeRule()

    private val girths = linkedMapOf("chest" to "胸围", "waist" to "腰围", "hip" to "臀围", "arm" to "臂围")
    private val source = json("id" to 12, "date" to "2026-12-25T07:45:00", "note" to "旧备注",
        "weight" to "69.03", "bodyFat" to "18.4", "chest" to "97", "waist" to "77.5",
        "hip" to "93", "arm" to "34")

    private fun field(label: String) = ui.onNode(hasSetTextAction() and hasContentDescription(label))

    @Test fun switchingUnitsAndClearingOnePrefillKeepsTheOtherMeasurements() {
        val editor = BodyRecordEditor(adding = true)
        editor.prefill(checkNotNull(editor.pending), source)
        val draft = BodyEntryDraft(checkNotNull(editor.record), true, girths)
        draft.at = LocalDateTime.of(2026, 12, 26, 8, 30)
        val units = mutableListOf<Boolean>()
        var saved: Obj? = null
        ui.setContent {
            FitTheme {
                BodyFormSheet("记录身体数据", {}, draft.hint, footer = {
                    Action("保存", Modifier.fillMaxWidth()) { saved = draft.payload() }
                }) {
                    BodyEntryFields(draft) { units.add(it) }
                }
            }
        }
        ui.onNodeWithContentDescription("关闭").assertHasClickAction()
        ui.onNodeWithText("上次 12月25日的数据已预填，没量的项清空即可").assertIsDisplayed()
        ui.onNodeWithText("日期").assertHasClickAction()
        ui.onNodeWithText("时刻").assertHasClickAction()
        ui.onNodeWithText("只做记录，不参与计算").assertExists()
        ui.onNodeWithText("晨起空腹 / 练后称重…").assertExists()
        field("体重 斤").assertTextContains("138.1")
        field("胸围 cm").assertTextContains("97")
        field("腰围 cm").assertTextContains("77.5")
        ui.onNodeWithText("千克").performScrollTo().performClick()
        field("体重 千克").assertTextContains("69.03")
        field("体脂率（%）").assertTextContains("18.4")
        field("胸围 cm").assertTextContains("97")
        ui.onNodeWithText("斤").performScrollTo().performClick()
        field("腰围 cm").performScrollTo().performTextClearance()
        ui.runOnIdle {
            assertEquals(listOf(false, true), units)
            assertEquals("已预填 2026-12-25 的体重、体脂率、胸围、臀围、臂围，没量的项目请清空", draft.hint)
        }
        field("备注").performScrollTo().performTextReplacement("练后称重")
        ui.onNodeWithText("保存").assertIsDisplayed().performClick()
        ui.runOnIdle {
            val payload = checkNotNull(saved)
            assertEquals("2026-12-26T08:30:00", payload.str("measuredAt"))
            assertEquals("练后称重", payload.str("note"))
            assertEquals(69.03, payload.getDouble("weight"), 0.0)
            assertEquals(18.4, payload.getDouble("bodyFat"), 0.0)
            assertTrue(payload.isNull("waist"))
            assertEquals(97, payload.getInt("chest"))
            assertEquals(93, payload.getInt("hip"))
            assertEquals(34, payload.getInt("arm"))
        }
    }

    @Test fun editingKeepsTimeAndRejectsBadInputBeforeChangingUnitsOrSaving() {
        val draft = BodyEntryDraft(source, false, girths)
        assertNull(draft.hint)
        assertEquals("旧备注", draft.value("note"))
        draft.change("weight", "69.031")
        draft.switchUnit(true) { fail("体重精度错误时不能切换偏好") }
        assertFalse(draft.weight.jin)
        assertEquals("69.031", draft.weight.text)
        assertTrue(draft.error.isNotBlank())
        draft.change("weight", "")
        draft.change("bodyFat", "18.45")
        assertNull(draft.payload())
        assertEquals("体脂率 3–75，最多一位小数", draft.error)
        draft.change("bodyFat", "18.5")
        draft.change("note", "量".repeat(65))
        val payload = checkNotNull(draft.payload())
        assertTrue(draft.error.isEmpty())
        assertEquals(source.str("date"), payload.str("measuredAt"))
        assertTrue(payload.isNull("weight"))
        assertEquals(64, payload.str("note").length)
        girths.keys.forEach { draft.change(it, "") }
        draft.change("bodyFat", "")
        assertNull(draft.payload())
        assertEquals("至少填写一项测量值", draft.error)
    }

    @Test fun regularGridKeepsLabelsAndInputsSideBySide() = checkLayout(390, 1f)
    @Test fun narrowLargeTypeKeepsInputsReachable() = checkLayout(320, 1.6f)

    private fun checkLayout(width: Int, scale: Float) {
        val draft = BodyEntryDraft(source, false, girths)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BodyEntryFields(draft) {}
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        val unit = bounds("千克")
        val weight = field("体重 千克").getUnclippedBoundsInRoot()
        assertTrue(unit.right <= weight.left || unit.bottom <= weight.top)
        assertTrue(weight.right - weight.left >= 90.dp)
        val cells = girths.values.map { label ->
            val title = bounds(label)
            val input = field("$label cm").getUnclippedBoundsInRoot()
            assertTrue(title.right <= input.left && title.bottom > input.top && title.top < input.bottom)
            assertTrue(input.right - input.left >= 45.dp)
            input
        }
        if (scale == 1f) {
            assertEquals(cells[0].top.value, cells[1].top.value, 1f)
            assertEquals(cells[2].top.value, cells[3].top.value, 1f)
            assertTrue(cells[0].right < cells[1].left && cells[0].bottom < cells[2].top)
        }
        field("臂围 cm").performScrollTo().assertIsDisplayed().performTextReplacement("35.5")
        ui.runOnIdle { assertEquals(35.5, checkNotNull(draft.payload()).getDouble("arm"), 0.0) }
    }
}
