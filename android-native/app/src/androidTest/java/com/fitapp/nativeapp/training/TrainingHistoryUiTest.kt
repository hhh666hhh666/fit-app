package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TrainingHistoryUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun emptyHistoryNoteCanReceiveFocusAndSaveAlongWithOtherChanges() {
        val data = json("title" to "原训练")
        val move = Move(7L, "卧推", "chest", sets = listOf(Lift("60", "8")))
        var saved: Obj? = null
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                Page(app, "训练详情") {
                    DetailForm(app, data, listOf(move), focusNote = true) { saved = it }
                }
            }
        }
        ui.onNode(hasSetTextAction() and isFocused()).performTextInput("最后一组留力")
        ui.onNodeWithText("保存修改").assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals("最后一组留力", saved?.getString("note"))
            assertEquals("原训练", saved?.getString("title"))
        }
    }

    @Test fun longNoteDoesNotHideErrorsAndOnlyCorrectedDataIsSaved() {
        val note = "备注".repeat(250)
        val data = json("title" to "力量训练", "note" to note, "calories" to 320)
        val move = Move(7L, "卧推", "chest", sets = listOf(Lift("60", "8", seconds = 45)))
        val saved = mutableListOf<Obj>()
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                    Box(Modifier.size(300.dp, 520.dp).testTag("page")) {
                        Page(app, "训练详情") {
                            DetailForm(app, data, listOf(move)) { saved.add(it) }
                        }
                    }
                }
            }
        }
        val page = ui.onNodeWithTag("page").getUnclippedBoundsInRoot()
        val save = ui.onNodeWithText("保存修改")
        fun reject(message: String) {
            save.assertIsDisplayed().performClick()
            val error = ui.onNodeWithText(message).assertIsDisplayed()
            val bounds = error.getUnclippedBoundsInRoot()
            val button = save.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.top >= page.top && bounds.bottom <= button.top && button.bottom <= page.bottom)
            assertEquals(LiveRegionMode.Polite, error.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
            ui.runOnIdle { assertTrue(saved.isEmpty()) }
        }

        ui.onNodeWithContentDescription("未填").performScrollTo().performTextClearance()
        val reps = ui.onNodeWithContentDescription("次数")
        reps.performScrollTo().performTextReplacement("0")
        assertTrue(ui.onNodeWithText(note).getUnclippedBoundsInRoot().bottom > page.bottom)
        reject("请填写有效次数")
        ui.onNodeWithContentDescription("重量").performScrollTo().performTextReplacement("65")
        ui.onNodeWithText("请填写有效次数").assertIsDisplayed()
        reps.performScrollTo().performTextReplacement("9")
        ui.onNodeWithText("请填写有效次数").assertDoesNotExist()

        ui.onNodeWithText(note).performScrollTo().performTextReplacement(note + "Z")
        ui.onNodeWithText("备注超过 500 字，请减少 1 字").assertIsDisplayed()
        save.assertIsNotEnabled()
        ui.onNodeWithText(note + "Z").performTextReplacement(note)
        save.assertIsEnabled()
        val duration = ui.onNodeWithContentDescription("01:42")
        duration.performScrollTo().performTextReplacement("1:99")
        reject("组用时请按 01:42 填写")
        duration.performScrollTo().performTextReplacement("01:30")
        ui.onNodeWithText("组用时请按 01:42 填写").assertDoesNotExist()
        save.assertIsDisplayed().performClick()
        ui.runOnIdle {
            val body = saved.single()
            assertTrue(body.has("calories") && body.isNull("calories"))
            assertEquals(note, body.getString("note"))
            val set = body.arr("blocks").objects().single().arr("sets").objects().single()
            assertEquals(65.0, set.getDouble("weight"), 0.0)
            assertEquals(9, set.getInt("reps"))
            assertEquals(90, set.getInt("durationSec"))
        }
    }

    @Test fun readOnlyDetailKeepsSectionSpacingWhenMoreSetsAreAdded() {
        val date = "12月25日 09:30"
        val note = "动作稳定\n下次加重量"
        val data = json("durationSec" to 2700, "calories" to 320, "totalVolume" to 700, "note" to note)
        val squat = Move(1L, "深蹲", "leg", sets = listOf(Lift("60", "5")))
        val bench = Move(2L, "卧推", "chest", sets = listOf(Lift("50", "8")))
        val moves = mutableStateOf(listOf(squat, bench))
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = 393 }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                FitTheme {
                    Column(Modifier.requiredWidth(393.dp).testTag("detail").verticalScroll(rememberScrollState())) {
                        WorkoutDetailHeading(date, "力量训练", summary = false, edit = false, onBack = {}) {
                            Chip("编辑") {}
                        }
                        Column(Modifier.padding(horizontal = PageGutter).padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            WorkoutDetailCards(data, moves.value, summary = false) {}
                        }
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        val top = ui.onNodeWithTag("detail").getUnclippedBoundsInRoot().top
        val first = bounds("深蹲").top
        val second = bounds("卧推").top
        val remarks = bounds("备注").top
        assertEquals(22f, (bounds(date).top - top).value, 1f)
        assertEquals(2f, (bounds("力量训练").top - bounds(date).bottom).value, 1f)
        assertEquals(34f, (bounds("时长").top - bounds("力量训练").bottom).value, 1f)
        assertEquals(bounds("45:00").top.value, bounds("2").top.value, 1f)
        assertEquals(29f, (bounds("消耗").top - bounds("45:00").bottom).value, 2f)
        assertEquals(52f, (first - bounds("消耗").bottom).value, 2f)
        // 旧端 587 dpi，两动作各一组时标题相距 325 px，末组到备注标题相距 280 px。
        assertEquals(88.6f, (second - first).value, 2f)
        assertEquals(76.3f, (remarks - bounds("50 kg × 8").top).value, 3f)
        assertEquals(8f, (bounds(note).top - bounds("备注").bottom).value, 1f)
        assertEquals(50f, (bounds(note).bottom - bounds(note).top).value, 1f)

        ui.runOnIdle { moves.value = listOf(squat.copy(sets = List(5) { Lift("60", "5") }), bench) }
        assertEquals("每多一组只增加一行和组间距", 4 * 36f, (bounds("卧推").top - second).value, 2f)
        assertEquals("备注应随末个动作同步移动", 4 * 36f, (bounds("备注").top - remarks).value, 2f)
    }

    @Test fun narrowLargeFontAlignsScoresWithMissingZeroAndCrossHourTimes() {
        val move = Move(7L, "卧推", "chest", sets = listOf(
            Lift("80", "8", seconds = 0), Lift("85", "6"), Lift("100.5", "12", seconds = 45296, pr = true)
        ))
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Glass(Modifier.width(320.dp).padding(horizontal = PageGutter)) {
                        HistoryCalories("0")
                        HistoryReadSets(move)
                        HistoryReadSets(move.copy(sets = listOf(Lift("60", "5"))))
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
        bounds("0")
        bounds("大卡")
        val zero = bounds("00:00")
        val longest = bounds("12:34:56")
        val first = bounds("80 kg × 8")
        val last = bounds("100.5 kg × 12")
        assertEquals(first.right.value, bounds("85 kg × 6").right.value, 0.5f)
        assertEquals(first.right.value, last.right.value, 0.5f)
        assertEquals(zero.right.value, longest.right.value, 0.5f)
        assertEquals((zero.bottom - zero.top).value, (longest.bottom - longest.top).value, 0.5f)
        assertEquals(longest.right.value, bounds("60 kg × 5").right.value, 0.5f)
        assertTrue(last.right + 7.dp <= longest.left)
        assertTrue(bounds("PR").bottom <= last.top)
    }

    @Test fun blankCaloriesHasNoUnit() {
        ui.setContent { FitTheme { Glass { HistoryCalories("") } } }
        ui.onNodeWithText("消耗").assertIsDisplayed()
        ui.onNodeWithText("—").assertIsDisplayed()
        ui.onNodeWithText("大卡").assertDoesNotExist()
    }
}
