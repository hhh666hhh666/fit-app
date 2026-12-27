package com.fitapp.nativeapp

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** 真实的弹层窗口和软键盘。仅挂载合成表单，不发起识别、读取账号或写业务数据。 */
class SheetInsetsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun mealHeightUsesWebViewportAndIncludesBottomBarOnce() {
        // 同机实测 1440 × 3200，顶栏 144、底栏 173。顶栏不应被扣进 vh 的基准。
        assertEquals(540, 3200 - mealPanelHeight(1440, 3200, 173))
        assertEquals(540, 3027 - mealPanelHeight(1440, 3027, 0))
        // 横屏的面板会触及 88vh 上限。
        assertEquals(120, 1100 - mealPanelHeight(2000, 1100, 100))
    }

    @Test fun mealSurfaceIncludesHandleAndContentEndsAtSafeBottom() {
        var safeTop = 0
        var safeBottom = 0
        ui.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
        ui.setContent {
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val top = bars.getTop(LocalDensity.current)
            val bottom = bars.getBottom(LocalDensity.current)
            SideEffect { safeTop = top; safeBottom = bottom }
            FitTheme {
                Box(Modifier.fillMaxSize().testTag("host")) {
                    MealPanel("2026-12-26", "breakfast", "08:00", false, {}, {}) { Label("这一餐") }
                }
            }
        }
        val host = ui.onNodeWithTag("host").fetchSemanticsNode().boundsInRoot
        val handle = ui.onNodeWithTag("meal-handle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val content = ui.onNodeWithTag("meal-content").fetchSemanticsNode().boundsInRoot
        ui.runOnIdle {
            val expected = host.height - mealPanelHeight(content.width.toInt(), host.height.toInt(), safeBottom)
            assertEquals(maxOf(expected, safeTop.toFloat()), handle.top, 2f)
            assertEquals(host.height - safeBottom, content.bottom, 2f)
        }
    }

    @Test fun capIncludesHandleAndDoesNotShiftShortContent() {
        ui.setContent {
            val top = WindowInsets(top = 40.dp)
            Box(Modifier.size(220.dp).testTag("viewport"), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.limitSheetHeight(top).size(120.dp, 410.dp).testTag("tall"))
                Box(Modifier.limitSheetHeight(top).size(80.dp, 96.dp).testTag("short"))
            }
        }
        val area = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val tall = ui.onNodeWithTag("tall").getUnclippedBoundsInRoot()
        val short = ui.onNodeWithTag("short").getUnclippedBoundsInRoot()
        assertEquals(40f, (tall.top - area.top).value, 1f)
        assertEquals(96f, (short.bottom - short.top).value, 1f)
        assertEquals(area.bottom.value, tall.bottom.value, 1f)
        assertEquals(area.bottom.value, short.bottom.value, 1f)
    }

    @Test fun mealSearchAndCloseStayReachableAboveIme() = checkPanel("搜索")
    @Test fun mealPromptAndActionsStayReachableAboveIme() = checkPanel("提示")
    @Test fun commonSheetKeepsHeaderBodyAndFooterAboveIme() = checkPanel("普通")

    @Volatile private var ime = 0
    @Volatile private var status = 0

    @Composable
    private fun TrackKeyboard() {
        val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
        SideEffect { ime = keyboard }
    }

    private fun checkPanel(mode: String) {
        val common = mode == "普通"
        val title = if (common) "目标组数" else "早餐"
        var acted = false
        var closed = false
        ui.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        ui.setContent {
            val top = WindowInsets.safeDrawing.getTop(LocalDensity.current)
            SideEffect { status = top }
            FitTheme {
                var text by remember { mutableStateOf("") }
                if (common) {
                    Sheet(title, { closed = true }, footer = {
                        Action("应用组数", Modifier.fillMaxWidth()) { acted = true }
                    }) {
                        TrackKeyboard()
                        Field(text, { text = it }, "输入内容", Modifier.fillMaxWidth())
                        Spacer(Modifier.height(500.dp))
                        Label("末尾")
                    }
                } else {
                    MealPanel("2026-12-26", "breakfast", "08:00", false, { closed = true }, {}) {
                        TrackKeyboard()
                        if (mode == "提示") {
                            MealPrompt(text, { text = it }, emptyList(), true, true, {}, { acted = true }, {})
                        } else {
                            MealSearch(text) { text = it }
                            Spacer(Modifier.height(500.dp))
                            Action("记一份", Modifier.fillMaxWidth()) { acted = true }
                        }
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5000) { ime > 0 && status > 0 }
        field.performTextInput("abc")
        field.assertIsFocused().assertTextContains("abc").assertIsDisplayed()
        val close = ui.onNodeWithContentDescription("关闭")
        // 面板顶端之外要给系统栏留空间，手柄本身还在标题行上方。
        val minimum = status + with(ui.density) { (if (common) 22.dp else 18.dp).roundToPx() } - 2
        if (!common) {
            val handle = ui.onNodeWithTag("meal-handle", useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(handle.boundsInRoot.top >= status - 1)
        }
        for (node in listOf(close, ui.onNodeWithText(title))) {
            val top = node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            assertTrue("顶部 $top 侵入系统栏或手柄区域 $minimum", top >= minimum)
        }
        val action = when (mode) {
            "搜索" -> ui.onNodeWithText("记一份")
            "提示" -> ui.onNodeWithText("拍照或选图识别")
            else -> {
                ui.onNodeWithText("末尾").performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("应用组数")
            }
        }
        if (!common) action.performScrollTo()
        action.assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertTrue(acted) }
        close.assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertTrue(closed) }
    }
}
