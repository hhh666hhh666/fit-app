package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HomeUiTest {
    @get:Rule val ui=createComposeRule()

    private fun textLayout(text: String): TextLayoutResult {
        val node = ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        val read = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(read?.invoke(layouts) == true)
        return layouts.single().also { node.assertTextFits(text, it) }
    }

    @Test fun secondShortcutPageKeepsFullSizeLabelsInANarrowCard() {
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        TodayDiet(app, LocalDate.of(2026, 12, 28), null, 8.dp, tight = true)
                    }
                }
            }
        }
        ui.onNodeWithText("早餐").assertHasClickAction()
        ui.onNodeWithContentDescription("第 2 页入口").performScrollTo().performClick()
        for (text in listOf("边吃边数", "排便")) {
            val layout = textLayout(text)
            assertEquals(1, layout.lineCount)
            assertEquals(12.5.sp, layout.layoutInput.style.fontSize)
            ui.onNodeWithText(text).assertHasClickAction()
        }
        ui.onNodeWithContentDescription("第 1 页入口").performClick()
        ui.onNodeWithText("记体重").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun countCardKeepsTheActionSeparateFromLongSummariesAndFlagsPendingRecords() {
        val food = CountFood(json("name" to "原味豆乳"), unit = "瓶", piece = 250.0)
        var draft by mutableStateOf(Eating("2026-12-29", "08:00", "breakfast"))
        var opened = 0
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
                    Column(Modifier.width(280.dp)) {
                        CountResumeCard(draft) { opened++ }
                    }
                }
            }
        }
        ui.onNodeWithText("继续数").assertDoesNotExist()
        ui.runOnIdle { draft = draft.copy(foods = listOf(food)) }
        textLayout("还没开始数")
        ui.onNodeWithText("边吃边数 · 早餐").assertHasClickAction().performClick()
        val second = CountFood(json("name" to "糙米燕麦香蕉酸奶杯"), count = 2, unit = "杯")
        ui.runOnIdle {
            assertEquals(1, opened)
            draft = draft.copy(foods = listOf(food.copy(count = 3), second))
        }
        val summary = "原味豆乳 3 瓶 · 糙米燕麦香蕉酸奶杯 2 杯"
        val node = ui.onNodeWithText(summary, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(0))
        assertEquals(1, textLayout("继续数").lineCount)
        ui.onNodeWithText("继续数").performClick()
        ui.runOnIdle {
            assertEquals(2, opened)
            draft = draft.copy(pending = true)
        }
        ui.onNodeWithText("继续数").assertDoesNotExist()
        ui.onNodeWithText("记录待核对").assertIsDisplayed()
        ui.onNodeWithText("去核对").assertHasClickAction()
    }

    @Test fun startPlanListSeparatesDetailsAndKeepsLastChoiceReachable() {
        val plans = (1..6).map { json("name" to "力量训练 $it", "exerciseCount" to it) }
        val today = plans[2]
        var busy by mutableStateOf(true)
        val picked = mutableListOf<Obj>()
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
                    Column(Modifier.width(280.dp).heightIn(max = 200.dp)) {
                        StartPlanList(plans, today, busy) { picked.add(it) }
                    }
                }
            }
        }
        ui.onNodeWithText("力量训练 3").assertIsNotEnabled()
        textLayout("今天 · 建议")
        textLayout("力量训练 3")
        val title = ui.onNodeWithText("力量训练 3", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val subtitle = ui.onNodeWithText("3 个动作", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(subtitle.top - title.bottom >= 4.dp)
        ui.runOnIdle { busy = false }
        ui.onNodeWithText("力量训练 6").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        ui.runOnIdle { assertSame(plans.last(), picked.single()) }
    }

    @Test fun smallWindowExpandsLastSetAndClassicHidesRecords() {
        val blocks=listOf("卧推","深蹲","引体向上","爬楼").mapIndexed { i,name ->
            json("name" to name,"metric" to if(i==3)"floors" else "weight",
                "sets" to listOf(
                    json("weight" to 55,"reps" to 8,"pr" to (i==0),"floors" to 8),
                    json("weight" to 40,"reps" to 10,"floors" to 7)
                ))
        }
        val last=json("id" to 1,"title" to "测试","createdAt" to "2026-01-02T11:00:00","calories" to 0)
        val detail=json("blocks" to blocks)
        var overview by mutableStateOf(true)
        var available by mutableIntStateOf(0)
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LastSession(last,detail,available,overview,true,8.dp)
                }
            }
        }
        ui.onNodeWithContentDescription("本次刷新个人纪录").assertIsDisplayed()
        ui.onNodeWithText("深蹲",useUnmergedTree=true).assertIsDisplayed()
        ui.onNodeWithText("消耗 0 大卡 · 1 分钟").assertIsDisplayed()
        ui.onNodeWithContentDescription("展开").performClick()
        ui.onNodeWithText("15 层",useUnmergedTree=true).assertIsDisplayed()
        ui.onNodeWithContentDescription("收起").performClick()
        ui.runOnIdle { overview=false; available=10000 }
        ui.onNodeWithContentDescription("本次刷新个人纪录").assertDoesNotExist()
        ui.onNodeWithText("15 层",useUnmergedTree=true).assertIsDisplayed()
    }

    @Test fun calendarGroupsMultipleSessionsAndRetainsServerTotal() {
        val day=LocalDate.of(2026,1,2)
        val stats=json("weekCount" to 3,"count" to 2)
        val weeks=mapOf(
            "2025-12-29" to listOf(json("id" to 3,"createdAt" to "2025-12-29T16:00","title" to "爬楼")),
            "2026-01-02" to listOf(json("id" to 2,"createdAt" to "2026-01-02T14:00","title" to "上肢"),
                json("id" to 1,"createdAt" to "2026-01-02T09:00","title" to "跑步"))
        )
        ui.setContent {
            val app=(LocalContext.current.applicationContext as FitApplication).app
            FitTheme { Overview(app,day,stats,weeks,json()) }
        }
        ui.onNodeWithText("＋ 记录体重").assertIsDisplayed()
        ui.onNodeWithText("本周训练").performClick()
        // The totals belong to the fixed sheet header. Only the dated rows scroll.
        val totals = ui.onNodeWithText("本周 3 次 · 本月 2 次").assertIsDisplayed()
        val top = totals.getUnclippedBoundsInRoot().top
        for(name in listOf("16:00 · 爬楼","14:00 · 上肢","09:00 · 跑步")) {
            ui.onNodeWithText(name).performScrollTo().assertIsDisplayed()
            assertEquals(FontWeight.Bold, textLayout(name).layoutInput.style.fontWeight)
        }
        ui.onNodeWithText("01/04 周日").performScrollTo().assertIsDisplayed()
        org.junit.Assert.assertEquals(top, totals.assertIsDisplayed().getUnclippedBoundsInRoot().top)
    }
}
