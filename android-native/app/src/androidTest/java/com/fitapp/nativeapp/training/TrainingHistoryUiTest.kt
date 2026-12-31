package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.YearMonth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TrainingHistoryUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun pendingSaveLocksTheDraftAndFailureAllowsEditingAndRetry() {
        val data = json("title" to "原训练", "note" to "原备注", "calories" to 320)
        val moves = listOf(
            Move(7L, "卧推", "chest", sets = listOf(Lift("60", "8"), Lift("65", "6"))),
            Move(8L, "爬楼", "cardio", metric = "floors", sets = listOf(Lift(floors = "10")))
        )
        val attempts = mutableListOf<Obj>()
        val responses = List(2) { CompletableDeferred<Boolean>() }
        val saving = mutableStateOf(false)
        val saved = mutableStateOf<Obj?>(null)
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            val scope = rememberCoroutineScope()
            FitTheme {
                Page(app, "训练详情", back = false) {
                    val result = saved.value
                    if (result != null) Label(result.getString("title"))
                    else DetailForm(app, data, moves, saving = { saving.value }) { body ->
                        val response = responses[attempts.size]
                        attempts.add(body)
                        saving.value = true
                        scope.launch {
                            if (response.await()) saved.value = body
                            saving.value = false
                        }
                    }
                }
            }
        }
        ui.onNodeWithText("原训练").performTextReplacement("晚间训练")
        ui.onNodeWithContentDescription("层数").performScrollTo().performTextReplacement("12")
        ui.onNodeWithText("原备注").performScrollTo().performTextReplacement("最后一组留力")
        val save = ui.onNodeWithText("保存修改")
        val inputs = ui.onAllNodes(hasSetTextAction())
        val controls = ui.onAllNodes(hasText("移除") or hasText("＋ 加一组") or hasText("＋ 添加动作") or
            hasContentDescription("删除第 2 组") or hasText("保存修改"))
        inputs.assertCountEquals(13).assertAll(isEnabled())
        controls.assertCountEquals(7).assertAll(isEnabled())

        // 在禁用控件的重组前，送达已经排队的输入、加组和第二次保存。
        val submit = requireNotNull(save.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val title = ui.onNodeWithText("晚间训练")
        val rename = requireNotNull(title.fetchSemanticsNode().config[SemanticsActions.SetText].action)
        val firstAdd = ui.onAllNodesWithText("＋ 加一组")[0]
        val addSet = requireNotNull(firstAdd.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            submit()
            rename(AnnotatedString("迟到的输入"))
            addSet()
            submit()
        }
        inputs.assertCountEquals(13).assertAll(isNotEnabled())
        controls.assertCountEquals(7).assertAll(isNotEnabled())
        title.assertIsNotEnabled()
        ui.onNodeWithText("迟到的输入").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals("晚间训练", attempts.single().getString("title"))
            responses.first().complete(false)
        }

        inputs.assertAll(isEnabled())
        controls.assertAll(isEnabled())
        ui.onNodeWithText("最后一组留力").assertIsEnabled()
        ui.onNodeWithContentDescription("层数").assertTextEquals("12")
        title.performScrollTo().performTextReplacement("晚间加练")
        save.performClick()
        ui.onNodeWithText("晚间加练").assertIsNotEnabled()
        save.assertIsNotEnabled().performClick()
        ui.runOnIdle {
            assertEquals(2, attempts.size)
            val retry = attempts.last()
            assertEquals("晚间加练", retry.getString("title"))
            assertEquals("最后一组留力", retry.getString("note"))
            assertEquals(12, retry.arr("blocks").getJSONObject(1).arr("sets").getJSONObject(0).getInt("floors"))
            responses.last().complete(true)
        }
        save.assertDoesNotExist()
        ui.onNodeWithText("晚间加练").assertIsDisplayed()
    }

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
        // 数字和单位按基线对齐，各系统字体的下沿不同。用整行最外侧的文字测卡片间距。
        val metricsBottom = listOf("45:00", "2", "组", "700", "kg").maxOf { bounds(it).bottom }
        val calories = listOf("消耗", "320", "大卡").map { bounds(it) }
        assertEquals(28f, (calories.minOf { it.top } - metricsBottom).value, 1f)
        assertEquals(51f, (first - calories.maxOf { it.bottom }).value, 1f)
        // 旧端 587 dpi 下两个标题相距 325 px。扣掉实测标题行高，应余一组、分隔线和三处行距。
        assertEquals(28f + 16f + 3 * 8f, (second - bounds("深蹲").bottom).value, 1f)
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

    @Test fun monthPickerAndTotalsOnlyShowComparisonsWithABaseline() {
        val now = YearMonth.of(2026, 1)
        val selected = mutableStateOf(now)
        val stats = mutableStateOf(json("count" to 9, "totalVolume" to 12220, "prevCount" to 0))
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(Modifier.width(320.dp)) {
                        LogMonthPicker(selected.value, now) { selected.value = it }
                        LogMonthSummary(stats.value)
                    }
                }
            }
        }
        fun bounds(label: String) = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.onNodeWithContentDescription("下个月").assertIsNotEnabled()
        ui.onNodeWithContentDescription("上个月").performClick()
        ui.onNodeWithText("2025年12月").assertIsDisplayed()
        ui.onNodeWithContentDescription("下个月").assertIsEnabled().performClick()
        ui.onNodeWithText("2026年1月").assertIsDisplayed()
        ui.onAllNodesWithText("上月", substring = true).assertCountEquals(0)
        for ((value, unit) in listOf("9" to "次", "12,220" to "kg")) {
            assertEquals(3f, (bounds(unit).left - bounds(value).right).value, 1f)
            assertTrue(bounds(unit).top > bounds(value).top)
        }
        ui.runOnIdle { stats.value = json("count" to 2, "totalVolume" to 250, "prevCount" to 1, "prevTotalVolume" to 200) }
        ui.onNodeWithText("训练次数比上月 +1 次").assertIsDisplayed()
        ui.onNodeWithText("容量比上月 +25%（+50 kg）").assertIsDisplayed()
        ui.runOnIdle { stats.value = json("count" to 0, "totalVolume" to 0, "prevCount" to 1, "prevTotalVolume" to 0) }
        ui.onNodeWithText("训练次数比上月 -1 次").assertIsDisplayed()
        ui.onNodeWithText("—").assertIsDisplayed()
        ui.onNodeWithText("kg").assertDoesNotExist()
        ui.onNodeWithText("容量比上月", substring = true).assertDoesNotExist()
    }

    @Test fun completedWorkoutCentersEachMetricAndSeparatesTheFirstMove() {
        val data = json("durationSec" to 69, "totalVolume" to 715)
        val move = Move(1L, "深蹲", "leg", sets = listOf(Lift("32.5", "12"), Lift("32.5", "10")))
        val summary = mutableStateOf(true)
        var closed = false
        var edited = false
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(Modifier.width(393.dp).verticalScroll(rememberScrollState())) {
                        WorkoutDetailHeading("12月28日 00:57", "下肢力量 C", summary.value, false, {}) {
                            if (summary.value) SummaryClose(true) { closed = true }
                            else HistoryEditButton { edited = true }
                        }
                        Column(Modifier.padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            WorkoutDetailCards(data, listOf(move), summary.value) {}
                        }
                    }
                }
            }
        }
        fun bounds(label: String) = ui.onNodeWithText(label).getUnclippedBoundsInRoot()
        fun center(first: String, last: String = first) = (bounds(first).left + bounds(last).right).value / 2
        fun verifyMetrics() {
            assertEquals(center("组数") - center("时长"), center("总容量") - center("组数"), 1f)
            assertEquals(center("时长"), center("01:09"), 1f)
            assertEquals(center("组数"), center("2", "组"), 1f)
            assertEquals(center("总容量"), center("715", "kg"), 1f)
        }
        verifyMetrics()
        assertTrue(bounds("深蹲").top - bounds("本次动作").bottom >= 19.dp)
        ui.onNodeWithContentDescription("关闭").assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(closed); summary.value = false }
        verifyMetrics()
        val title = bounds("下肢力量 C")
        val back = ui.onNodeWithContentDescription("返回").getUnclippedBoundsInRoot()
        val edit = bounds("编辑")
        val middle = (title.top + title.bottom).value / 2
        assertEquals(middle, (back.top + back.bottom).value / 2, 1f)
        assertEquals(middle, (edit.top + edit.bottom).value / 2, 1f)
        ui.onNodeWithText("编辑").performClick()
        ui.runOnIdle { assertTrue(edited) }
    }

    @Test fun stairsSummaryShowsTotalAndUnitSeparatelyFromIndividualSets() {
        val climb = Move(1L, "台阶", "cardio", metric = "floors",
            sets = listOf(Lift(floors = "4"), Lift(floors = "6")))
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    WorkoutDetailCards(json("durationSec" to 70), listOf(climb), summary = true) {}
                }
            }
        }
        ui.onNodeWithText("总层数").assertIsDisplayed()
        val total = ui.onNodeWithText("10").getUnclippedBoundsInRoot()
        val unit = ui.onNodeWithText("层").getUnclippedBoundsInRoot()
        assertTrue(total.right <= unit.left && unit.top < total.bottom)
        ui.onNodeWithText("4 层").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("6 层").performScrollTo().assertIsDisplayed()
    }

    @Test fun largeFontShowsLongDurationAndVolumeWithTheirLabelsOnSeparateRows() {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Box(Modifier.width(280.dp)) {
                        HistoryMetrics(listOf(
                            HistoryMetric("时长", "12:34:56"),
                            HistoryMetric("组数", "130", "组"),
                            HistoryMetric("总容量", "1,234,567", "kg")
                        ), centered = true)
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(bounds("时长").right < bounds("12:34:56").left)
        assertTrue(bounds("12:34:56").bottom < bounds("130").top)
        assertTrue(bounds("130").right < bounds("组").left)
        assertTrue(bounds("组").bottom < bounds("1,234,567").top)
        assertTrue(bounds("总容量").right < bounds("1,234,567").left)
        assertTrue(bounds("1,234,567").right < bounds("kg").left)
        assertEquals(bounds("12:34:56").right.value, bounds("kg").right.value, 1f)
    }
}
