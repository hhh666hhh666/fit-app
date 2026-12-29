package com.fitapp.nativeapp

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class HomeMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun shortcutDotsTrackGestureDistanceAcrossTheMiddleAndOnReversal() {
        lateinit var scope: CoroutineScope
        lateinit var pager: PagerState
        var enabled by mutableStateOf(true)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides enabled) {
                    scope = rememberCoroutineScope()
                    pager = rememberPagerState { 2 }
                    Column {
                        HorizontalPager(pager, Modifier.size(180.dp, 54.dp)) {
                            Spacer(Modifier.fillMaxSize())
                        }
                        Box(Modifier.width(72.dp).background(Color.White).testTag("dots")) {
                            ShortcutIndicator(pager, roomyOverview = false)
                        }
                    }
                }
            }
        }
        val first = ui.onNodeWithContentDescription("第 1 页入口")
        val second = ui.onNodeWithContentDescription("第 2 页入口")
        val hitBox = first.getUnclippedBoundsInRoot()
        fun checkAt(page: Int, offset: Float, firstWidth: Float) {
            ui.runOnIdle { scope.launch { pager.scrollToPage(page, offset) } }
            val pixels = ui.onNodeWithTag("dots").captureToImage().toPixelMap()
            val density = pixels.width / 72f
            fun ink(x: Int) = pixels[x, pixels.height / 2].red < .97f
            assertEquals(firstWidth * density, (0 until pixels.width / 2).count(::ink).toFloat(), 2f)
            assertEquals((20f - firstWidth) * density,
                (pixels.width / 2 until pixels.width).count(::ink).toFloat(), 2f)
            assertEquals(hitBox, first.getUnclippedBoundsInRoot())
        }
        checkAt(0, 0f, 14f)
        checkAt(0, .25f, 12f)
        checkAt(0, .49f, 10.08f)
        checkAt(1, -.49f, 9.92f)
        checkAt(1, 0f, 6f)
        checkAt(1, -.25f, 8f)
        checkAt(0, 0f, 14f)
        ui.runOnIdle { enabled = false }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            second.performClick()
            ui.mainClock.advanceTimeBy(64)
            second.assertIsSelected()
            ui.runOnUiThread { assertEquals(0f, pager.currentPageOffsetFraction, .001f) }
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun loadingRealNutritionValuesKeepsShortcutsInPlace() {
        var diet by mutableStateOf<Obj?>(null)
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TodayDiet(app, LocalDate.of(2026, 12, 29), diet, 12.dp, tight = false)
                }
            }
        }
        val morning = ui.onNodeWithText("早餐")
        val start = morning.getUnclippedBoundsInRoot()
        ui.runOnIdle {
            diet = json("totals" to json("kcal" to 318, "protein" to 32),
                "targets" to json("kcal" to 2200, "protein" to 130),
                "water" to json("ml" to 250, "target" to 2400))
        }
        ui.onNodeWithText("318", useUnmergedTree = true).assertExists()
        assertEquals(start, morning.getUnclippedBoundsInRoot())
    }

    @Test fun lastSessionFooterMovesWithTheRevealAndReversesWithoutSnapping() {
        val last = json("id" to 4, "title" to "训练", "createdAt" to "2026-12-29T11:00:00", "calories" to 0)
        val detail = json("blocks" to listOf("卧推", "划船", "深蹲", "引体").map { name ->
            json("name" to name, "metric" to "weight", "sets" to listOf(json("weight" to 20, "reps" to 8)))
        })
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides true) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LastSession(last, detail, 0, true, false, 12.dp)
                    }
                }
            }
        }
        fun footer() = ui.onNodeWithText(sessionFooter(last), useUnmergedTree = true)
            .getUnclippedBoundsInRoot().top
        val closed = footer()
        val expand = ui.onNodeWithContentDescription("展开")
        val collapse = ui.onNodeWithContentDescription("收起")
        expand.performClick()
        val open = footer()
        assertTrue(open > closed)
        collapse.performClick()
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            expand.performClick()
            ui.mainClock.advanceTimeBy(80)
            val moving = footer()
            assertTrue(moving > closed && moving < open)
            collapse.performClick()
            ui.mainClock.advanceTimeBy(16)
            val turning = footer()
            assertTrue(turning > closed && turning < open)
            ui.mainClock.advanceTimeBy(96)
            val returning = footer()
            assertTrue(returning > closed && returning < turning)
            ui.mainClock.advanceTimeBy(320)
            assertEquals(closed, footer())
        } finally { ui.mainClock.autoAdvance = true }
    }
}
