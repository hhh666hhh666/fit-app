package com.fitapp.nativeapp

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationMotionTest {
    @get:Rule val ui = createComposeRule()
    private val home = Destination("home")
    private val log = Destination("log")
    private val stats = Destination("stats")
    private val detail = Destination("diet", instance = 1)
    private val photo = Destination("photo", instance = 2)
    private val colors = mapOf(home to Color.Red, log to Color.Green, stats to Color.Blue, detail to Color.Cyan,
        photo to Color.Magenta)
    private var page by mutableStateOf(home)
    private var motion by mutableStateOf(true)
    private var covered by mutableStateOf(false)
    private val clicks = mutableListOf<Destination>()
    private val backs = mutableListOf<Destination>()
    private lateinit var dispatcher: OnBackPressedDispatcher

    @Test fun onlyVisitedHomeSurvivesTabChangesAndReadsAgainOnReturn() {
        var mounts = 0
        var exits = 0
        var reads = 0
        page = stats
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalMotionEnabled provides motion) {
                Box(Modifier.size(240.dp, 250.dp).background(Color.Black).testTag("frame")) {
                    NavigationPages(page, covered, retainHome = true, bar = { _, _ -> }) { item ->
                        if (item == home) {
                            DisposableEffect(Unit) {
                                mounts++
                                onDispose { exits++ }
                            }
                            dashboard(app).read(app, "probe") { ++reads }
                        }
                        BackHandler { backs.add(item) }
                        Box(Modifier.fillMaxSize().background(colors.getValue(item)).testTag(item.route)
                            .clickable { clicks.add(item) })
                    }
                }
            }
        }
        fun navigate(to: Destination) {
            ui.runOnIdle { page = to }
            ui.waitForIdle()
        }
        ui.runOnIdle { assertEquals(0, mounts) }
        navigate(home)
        navigate(stats)
        ui.onNodeWithTag("home").assertDoesNotExist()
        assertTrue(scan().all { it == Color.Blue })
        ui.onNodeWithTag("frame").performTouchInput { click() }
        ui.runOnIdle { dispatcher.onBackPressed() }
        assertEquals(listOf(stats), clicks)
        assertEquals(listOf(stats), backs)
        navigate(log)
        assertEquals(1, reads)
        assertEquals(0, exits)
        navigate(home)
        assertTrue(scan().all { it == Color.Red })
        assertEquals(1, mounts)
        assertEquals(2, reads)
        ui.runOnIdle { motion = false }
        navigate(stats)
        navigate(detail)
        assertEquals(1, exits)
        navigate(home)
        assertEquals(2, mounts)
        assertEquals(3, reads)
    }

    @Test fun returningFromDiaryAndBodyShowsTheSameHomeWhileItRefreshes() {
        var active = false
        var reads = 0
        var shown = Color.Red
        var refresh = CompletableDeferred(shown)
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalMotionEnabled provides true) {
                Box(Modifier.size(240.dp, 250.dp).background(Color.Black).testTag("frame")) {
                    NavigationPages(page, covered, retainHome = true, parent = home.takeIf { page != home },
                        bar = { _, _ -> }) { item ->
                        val color = if (item == home) {
                            val live = LocalHomeActive.current
                            SideEffect { active = live }
                            dashboard(app).read(app, "home-return") {
                                reads++
                                refresh.await()
                            } ?: Color.Black
                        } else Color.Cyan
                        BackHandler {
                            backs.add(item)
                            if (item != home) page = home
                        }
                        Box(Modifier.fillMaxSize().background(color).testTag(item.route)
                            .clickable(remember { MutableInteractionSource() }, indication = null) { clicks.add(item) })
                    }
                }
            }
        }
        val expected = mutableListOf<Destination>()
        fun checkInput(target: Destination) {
            ui.onNodeWithTag("frame").performTouchInput { click() }
            ui.mainClock.advanceTimeByFrame()
            ui.runOnUiThread { dispatcher.onBackPressed() }
            expected.add(target)
            assertEquals(expected, clicks)
            assertEquals(expected, backs)
        }

        val original = ui.onNodeWithTag("home").assertIsDisplayed().fetchSemanticsNode().id
        val children = listOf(Destination("diary", instance = 1), Destination("body", instance = 2),
            Destination("body", arg = "new", instance = 3))
        ui.mainClock.autoAdvance = false
        try {
            for ((index, child) in children.withIndex()) {
                move(child, 400)
                ui.onNodeWithTag("home").assertDoesNotExist()
                assertTrue(scan().all { it == Color.Cyan })
                assertFalse(active)
                assertEquals(index + 1, reads)
                // 回来时故意延后刷新。左侧刚露出时就应有原内容，不能闪出空态。
                ui.runOnUiThread { refresh = CompletableDeferred() }
                checkInput(child)
                ui.mainClock.advanceTimeBy(64)
                val returning = scan()
                assertEquals(shown, returning.first())
                assertEquals(Color.Cyan, returning.last())
                assertTrue(returning.all { it == shown || it == Color.Cyan })
                assertTrue(active)
                assertEquals(index + 2, reads)
                val early = returning.count { it == shown } / returning.size.toFloat()
                assertTrue("$child 返回 64 ms 首页露出比例 $early", early in 0.05f..0.45f)
                ui.mainClock.advanceTimeBy(64)
                val middle = scan().count { it == shown } / returning.size.toFloat()
                assertTrue("$child 返回中段应继续移动，$early → $middle", middle > early + .2f && middle < .9f)
                shown = if (shown == Color.Red) Color.Green else Color.Red
                refresh.complete(shown)
                ui.mainClock.advanceTimeBy(320)
                assertEquals(original, ui.onNodeWithTag("home").assertIsDisplayed().fetchSemanticsNode().id)
                assertTrue(scan().all { it == shown })
                checkInput(home)
            }
        } finally { ui.mainClock.autoAdvance = true }
    }

    private fun exercise(block: () -> Unit) {
        ui.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalMotionEnabled provides motion) {
                Box(Modifier.size(240.dp, 250.dp).background(Color.Black).testTag("frame")) {
                    NavigationPages(page, covered, bar = { _, _ ->
                        Box(Modifier.fillMaxSize().background(Color.White))
                    }) { item ->
                        BackHandler { backs.add(item) }
                        Box(Modifier.fillMaxSize().background(colors.getValue(item)).testTag(item.route)
                            .clickable { clicks.add(item) })
                    }
                }
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        try {
            block()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    private fun move(target: Destination, ms: Long) {
        ui.runOnUiThread { page = target }
        ui.mainClock.advanceTimeBy(ms)
    }

    // 检查整条扫描线，避免只取一个点漏掉空隙、重影和错位的出场页。
    private fun scan(): List<Color> {
        val pixels = ui.onNodeWithTag("frame").captureToImage().toPixelMap()
        return (0 until pixels.width).map { pixels[it, pixels.height / 4] }
    }

    @Test fun reverseAndRetargetWithoutBlankFramesOrStalePages() = exercise {
        move(log, 80)
        val forward = scan()
        assertTrue(forward.first() == Color.Red && forward.last() == Color.Green)
        assertTrue(forward.all { it == Color.Red || it == Color.Green })
        val visible = forward.count { it == Color.Red }
        move(home, 16)
        val reverse = scan()
        assertTrue(kotlin.math.abs(reverse.count { it == Color.Red } - visible) < visible * .5f)
        ui.mainClock.advanceTimeBy(48)
        assertTrue(scan().count { it == Color.Red } > visible)
        move(stats, 64)
        assertTrue(scan().all { it in colors.values })
        ui.mainClock.advanceTimeBy(300)
        assertTrue(scan().all { it == Color.Blue })
        ui.onNodeWithTag("home", useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithTag("log", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun leavingPageCannotHandleTapOrBackAndReturnReversesThePush() = exercise {
        move(detail, 64)
        val push = scan()
        assertEquals(Color.Red, push.first())
        assertEquals(Color.Cyan, push.last())
        ui.onNodeWithTag("home").assertDoesNotExist()
        ui.onNodeWithTag("frame").performTouchInput { click(Offset(width * .04f, height * .2f)) }
        ui.runOnUiThread { dispatcher.onBackPressed() }
        assertTrue(clicks.isEmpty())
        assertEquals(listOf(detail), backs)
        ui.mainClock.advanceTimeBy(320)
        move(home, 64)
        val pop = scan()
        assertEquals(Color.Red, pop.first())
        assertEquals(Color.Cyan, pop.last())
        ui.mainClock.advanceTimeBy(260)
        ui.onNodeWithTag("home").performClick()
        assertEquals(listOf(home), clicks)
    }

    @Test fun departingBarDoesNotCoverDetailActions() = exercise {
        move(detail, 128)
        ui.onNodeWithTag("frame").performTouchInput { click(Offset(width * .88f, height * .86f)) }
        ui.mainClock.advanceTimeBy(32)
        assertEquals(listOf(detail), clicks)
    }

    @Test fun returningFromMediaNeverSlidesAnEmptyViewer() = exercise {
        move(photo, 16)
        assertTrue(scan().all { it == Color.Magenta })
        move(home, 16)
        ui.onNodeWithTag("photo", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(scan().all { it == Color.Red })
    }

    @Test fun disablingMotionFinishesTheActiveMoveAndKeepsTheCoveredPageMounted() = exercise {
        move(log, 64)
        assertEquals(Color.Red, scan().first())
        ui.runOnUiThread { motion = false }
        ui.mainClock.advanceTimeByFrame()
        assertTrue(scan().all { it == Color.Green })
        move(home, 16)
        assertTrue(scan().all { it == Color.Red })
        val original = ui.onNodeWithTag("home", true).fetchSemanticsNode().id
        ui.runOnUiThread { covered = true }
        ui.mainClock.advanceTimeByFrame()
        ui.onNodeWithTag("home").assertDoesNotExist()
        assertEquals(original, ui.onNodeWithTag("home", true).fetchSemanticsNode().id)
        ui.onNodeWithTag("frame").performTouchInput { click() }
        assertTrue(clicks.isEmpty())
    }
}
