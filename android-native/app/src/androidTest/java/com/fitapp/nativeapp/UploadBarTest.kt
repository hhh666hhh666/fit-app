package com.fitapp.nativeapp

import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class UploadBarTest {
    @get:Rule val ui = createComposeRule()

    // 只用合成任务。除弹层宿主用例外，队列和回调也由测试持有。
    private val tasks = mutableStateListOf<Upload>()
    private val retried = mutableListOf<Upload>()
    private val removed = mutableListOf<Upload>()
    private val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private val scan = SemanticsMatcher.expectValue(
        SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate
    )

    private fun task(
        path: String, label: String, group: String, percent: Int = 42, state: String = "上传中"
    ) = Upload(
        path, Uri.EMPTY, label, emptyMap(), group, path.startsWith("/food-recognition"), "test",
        { error("不应执行上传队列回调") }, { error("不应发送请求") }
    ).apply {
        this.state = state
        this.percent = percent
    }

    private fun breakfast() = task("/diet/photos?date=2026-12-29&meal=breakfast", "早餐照片", "meal")
    private fun diary() = task("/diary/photos", "日记图片", "diary")
    private fun recognition() = task("/food-recognition", "营养成分表", "scan")

    private fun show(vararg initial: Upload) {
        tasks.addAll(initial.toList())
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides false) {
                    UploadBar(tasks, onRetry = { item ->
                        retried.add(item)
                        item.state = "等待"
                        item.percent = 0
                        item.uncertain = false
                        item.failure = ""
                    }, onDiscard = { item ->
                        removed.add(item)
                        tasks.remove(item)
                    })
                }
            }
        }
    }

    private fun text(label: String) = ui.onNodeWithText(label, useUnmergedTree = true)
    private fun toggle(label: String) = ui.onNodeWithContentDescription(label)
        .assertIsDisplayed().assertHasClickAction()

    private fun assertHeaderAmount(label: String, fraction: Float) {
        val inHeader = hasAnyAncestor(hasContentDescription("最小化上传进度") or hasContentDescription("展开上传进度"))
        text(label).assert(inHeader).assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        val bar = ui.onNodeWithContentDescription("图片上传进度", useUnmergedTree = true)
            .assert(inHeader).assertIsDisplayed()
        bar.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(fraction, 0f..1f)
        ))
        assertEquals(5f, bar.getUnclippedBoundsInRoot().height.value, 1f)
    }

    private fun assertNoProgress() {
        ui.onNodeWithText("%", substring = true, useUnmergedTree = true).assertDoesNotExist()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun singleMealStartsExpandedWithOneProgressTrackThenCollapsesAndRestores() {
        val meal = breakfast()
        show(meal)
        val header = toggle("最小化上传进度").getUnclippedBoundsInRoot()
        assertTrue("展开应保留标题与进度的空间", header.height >= 65.dp)
        text("餐照上传").assertIsDisplayed()
        assertHeaderAmount("42.00%", .42f)
        text("1/1").assertDoesNotExist()
        val detail = text("早餐 · 1").assertIsDisplayed().getUnclippedBoundsInRoot()
        text("12-29").assertIsDisplayed()
        assertTrue("明细应位于进度标题下方", detail.top >= header.bottom)
        toggle("最小化上传进度").performClick()
        val mini = toggle("展开上传进度").getUnclippedBoundsInRoot()
        assertTrue("收起后应同时缩窄和降低标题区", mini.width < header.width && mini.height < header.height)
        text("早餐 · 1").assertDoesNotExist()
        text("42.00%").assertIsDisplayed()
        toggle("展开上传进度").performClick()
        text("早餐 · 1").assertIsDisplayed()
        ui.runOnIdle { meal.state = "保存中"; meal.percent = 99 }
        text("正在保存").assertIsDisplayed()
        text("99.00%").assertIsDisplayed()
        ui.onNodeWithContentDescription("移除任务").assertDoesNotExist()
        ui.runOnIdle { meal.state = "完成"; meal.percent = 100 }
        text("上传完成").assertIsDisplayed()
        text("100%").assertIsDisplayed()
        text("早餐 · 1").assertDoesNotExist()
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
        ui.runOnIdle { tasks.clear() }
        text("上传完成").assertDoesNotExist()
        assertTrue(retried.isEmpty() && removed.isEmpty())
    }

    // 餐次面板和悬浮窗各有独立的 Compose 根。用各自 View 的屏幕原点换算后才能比较。
    private fun SemanticsNodeInteraction.screenBounds(): Rect {
        val node = fetchSemanticsNode()
        val view = ui.runOnIdle { (node.root as ViewRootForTest).view }
        // 测试时钟只驱动 Compose 帧，窗口尺寸变化还要等 Android 完成布局。
        ui.waitUntil(2_000) { ui.runOnUiThread { !view.rootView.isLayoutRequested } }
        return ui.runOnUiThread {
            val origin = IntArray(2)
            view.getLocationOnScreen(origin)
            node.boundsInRoot.translate(origin[0].toFloat(), origin[1].toFloat())
        }
    }

    // 由 Android 选择接收触摸的窗口。直接向 Compose 根发事件会绕过弹层遮挡。
    private fun tapHeader(bounds: Rect) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.center.x, bounds.center.y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
    }

    @Test fun failedUploadWindowStaysMountedAndTouchableAcrossBreakfastSheet() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        assumeTrue(app.userId == 0L && app.uploads.isEmpty())
        val failed = List(2) { breakfast().apply { failure = "读取失败" } }
        val meal = mutableStateOf(false)
        try {
            // 直接放入两条失败记录，不启动上传。沿用 Root 的宿主条件，才能发现弹层接管和重建。
            ui.runOnUiThread { app.uploads.addAll(failed) }
            ui.setContent {
                FitTheme {
                    CompositionLocalProvider(LocalPanelApp provides app, LocalMotionEnabled provides true) {
                        Box(Modifier.fillMaxSize().testTag("page")) {
                            if (meal.value) MealPanel("2026-12-29", "breakfast", "08:00", false,
                                { meal.value = false }, {}) {}
                            if (app.sheetHosts.isEmpty()) UploadPanel(app)
                        }
                    }
                }
            }
            val collapse = "最小化上传进度"
            val expand = "展开上传进度"
            val header = ui.onNode(hasContentDescription(expand) or hasContentDescription(collapse))
            val page = ui.onNodeWithTag("page").screenBounds()
            toggle(collapse).performClick()
            val mini = toggle(expand).screenBounds()
            fun currentHost(): ViewRootForTest {
                val node = header.fetchSemanticsNode()
                return ui.runOnIdle { node.root as ViewRootForTest }
            }
            val host = currentHost()
            val tolerance = with(ui.density) { 2.dp.toPx() }
            fun checkCompact() {
                header.assertIsDisplayed().assert(hasContentDescription(expand))
                assertSame("打开或关闭早餐不能重建上传窗", host, currentHost())
                val frame = header.screenBounds()
                assertEquals("保持页面居中", page.center.x, frame.center.x, tolerance)
                assertEquals("顶边不能跟随餐次滑动", mini.top, frame.top, tolerance)
                assertEquals("不能重新播放入场缩放", mini.width, frame.width, tolerance)
                text("2 张失败").assertIsDisplayed()
            }
            fun transition(action: () -> Unit) {
                ui.mainClock.autoAdvance = false
                try {
                    action()
                    ui.mainClock.advanceTimeByFrame()
                    checkCompact()
                    ui.mainClock.advanceTimeBy(80)
                    checkCompact()
                } finally {
                    ui.mainClock.autoAdvance = true
                }
                checkCompact()
            }
            transition { ui.runOnUiThread { meal.value = true } }
            text("早餐").assertIsDisplayed()
            tapHeader(mini)
            val full = toggle(collapse).screenBounds()
            assertSame(host, currentHost())
            assertEquals(page.center.x, full.center.x, tolerance)
            assertEquals(mini.top, full.top, tolerance)
            ui.onAllNodesWithText("重试").assertCountEquals(2)
            tapHeader(full)
            checkCompact()
            transition { ui.onNodeWithContentDescription("关闭").performSemanticsAction(SemanticsActions.OnClick) }
            text("早餐").assertDoesNotExist()
        } finally {
            ui.runOnUiThread { app.uploads.removeAll(failed) }
        }
    }

    @Test fun mealPanelUploadStaysCenteredAndReversesFromTheCurrentWidth() {
        tasks.add(breakfast())
        ui.setContent {
            FitTheme {
                Box(Modifier.fillMaxSize().testTag("page")) {
                    MealPanel("2026-12-29", "breakfast", "08:00", false, {}, {}) {
                        CompositionLocalProvider(LocalMotionEnabled provides true) {
                            UploadBar(tasks, onRetry = {}, onDiscard = {})
                        }
                    }
                }
            }
        }
        val collapse = "最小化上传进度"
        val expand = "展开上传进度"
        val page = ui.onNodeWithTag("page").screenBounds()
        val full = toggle(collapse).screenBounds()
        // 标题宽度和整张卡片的可见高度都应从当前帧反向，明细不能整块消失或闪回。
        val card = ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "图片上传队列"),
            useUnmergedTree = true)
        val fullHeight = card.screenBounds().height
        val tolerance = with(ui.density) { 2.dp.toPx() }
        assertEquals("初次展开应在页面中央", page.center.x, full.center.x, tolerance)
        fun width(action: String): Float {
            val frame = toggle(action).screenBounds()
            assertEquals("收展过程中应保持水平居中", page.center.x, frame.center.x, tolerance)
            assertEquals("收展过程中顶边应保持不动", full.top, frame.top, tolerance)
            return frame.width
        }
        toggle(collapse).performClick()
        val compact = width(expand)
        val compactHeight = card.screenBounds().height
        assertTrue(compact < full.width)
        text("早餐 · 1").assertDoesNotExist()
        toggle(expand).performClick()
        assertEquals(full.width, width(collapse), tolerance)

        ui.mainClock.autoAdvance = false
        try {
            toggle(collapse).performSemanticsAction(SemanticsActions.OnClick)
            ui.mainClock.advanceTimeBy(64)
            val shrinking = width(expand)
            val shrinkingHeight = card.screenBounds().height
            ui.mainClock.advanceTimeBy(32)
            val narrower = width(expand)
            val lower = card.screenBounds().height
            assertTrue("宽度应逐步收窄", compact < narrower && narrower < shrinking && shrinking < full.width)
            assertTrue("明细应随宽度逐步收起", compactHeight < lower && lower < shrinkingHeight && shrinkingHeight < fullHeight)
            toggle(expand).performSemanticsAction(SemanticsActions.OnClick)
            ui.mainClock.advanceTimeByFrame()
            val turning = width(collapse)
            val turningHeight = card.screenBounds().height
            assertTrue("反向时不能跳到任一端点", compact < turning && turning < full.width)
            assertEquals("反向首帧不应超过前两帧的变化量", narrower, turning, shrinking - narrower + tolerance)
            assertEquals("明细反向首帧不能跳变", lower, turningHeight, shrinkingHeight - lower + tolerance)
            ui.mainClock.advanceTimeBy(80)
            val growing = width(collapse)
            assertTrue("反向后应逐步展开", turning < growing && growing < full.width)
            val growingHeight = card.screenBounds().height
            assertTrue("明细应随宽度逐步展开", turningHeight < growingHeight && growingHeight < fullHeight)
            ui.mainClock.advanceTimeBy(600)
            assertEquals(full.width, width(collapse), tolerance)
            assertEquals(fullHeight, card.screenBounds().height, tolerance)
            text("早餐 · 1").assertIsDisplayed()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun diaryAvatarAndFoodShowTheirDestinationForSingleUploads() {
        val item = diary()
        show(item)
        text("日记图片").assertIsDisplayed()
        text("完成后插入日记").assertIsDisplayed()
        ui.runOnIdle { tasks[0] = task("/account/avatars", "头像", "avatar") }
        text("头像上传").assertIsDisplayed()
        text("完成后更新头像").assertIsDisplayed()
        ui.runOnIdle { tasks[0] = task("/foods/7/image", "食物封面", "cover-7") }
        text("食物图片").assertIsDisplayed()
        text("完成后更新食物封面").assertIsDisplayed()
    }

    @Test fun progressFollowsTheRemainingWorkAndNeverDuplicatesCompletedRows() {
        val first = diary().apply { state = "完成"; percent = 100 }
        val second = diary().apply { percent = 50 }
        val meal = breakfast().apply { percent = 30 }
        show(first, second, meal)
        text("图片上传").assertIsDisplayed()
        text("1/3").assertIsDisplayed()
        text("60.00%").assertIsDisplayed()
        text("日记图片 · 1").assertDoesNotExist()
        text("日记图片 · 2").assertIsDisplayed()
        text("50.00%").assertIsDisplayed()
        text("30.00%").assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(3)
        ui.runOnIdle {
            second.state = "完成"
            second.percent = 100
        }
        text("餐照上传").assertIsDisplayed()
        text("2/3").assertIsDisplayed()
        text("日记图片 · 2").assertDoesNotExist()
        text("早餐 · 3").assertIsDisplayed()
    }

    @Test fun failedMealKeepsAnEmptyHeaderTrackAfterReportingProgress() {
        val meal = breakfast()
        show(meal)
        assertHeaderAmount("42.00%", .42f)
        ui.runOnIdle { meal.failure = "文件无法读取" }
        text("1 张失败").assertIsDisplayed()
        text("42.00%").assertDoesNotExist()
        assertHeaderAmount("0.00%", 0f)
        toggle("最小化上传进度").performClick()
        assertHeaderAmount("0.00%", 0f)
    }

    @Test fun failedBatchCountsOnlyFiveConfirmedUploadsOutOfSeven() {
        val batch = List(5) { breakfast().apply { state = "完成"; percent = 100 } } +
            breakfast().apply { failure = "读取失败" } +
            breakfast().apply { state = "保存中"; percent = 99; failure = "保存失败" }
        show(*batch.toTypedArray())
        text("2 张失败").assertIsDisplayed()
        text("5/7").assertIsDisplayed()
        assertHeaderAmount("71.42%", .7142f)
        toggle("最小化上传进度").performClick()
        text("5/7").assertIsDisplayed()
        assertHeaderAmount("71.42%", .7142f)
    }

    @Test fun singleRecognitionReplacesPercentageWithOneAccessibleScanAndAsksBeforeRetry() {
        val ai = recognition()
        show(ai)
        text("图片上传").assertIsDisplayed()
        text("42.00%").assertIsDisplayed()
        ui.runOnIdle { ai.percent = 99; ai.state = "识别中" }
        text("AI 正在识别").assertIsDisplayed()
        text("营养成分表").assertIsDisplayed()
        ui.onNodeWithText("%", substring = true).assertDoesNotExist()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        ui.onNodeWithContentDescription("AI 识别进度", useUnmergedTree = true).assert(scan).assertIsDisplayed()
        ui.runOnIdle { ai.failure = "无法识别照片" }
        text("识别失败").assertIsDisplayed()
        text("无法识别照片").assertIsDisplayed()
        assertNoProgress()
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("重新上传？").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertTrue(retried.isEmpty() && removed.isEmpty()) }
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("确认").performClick()
        ui.onNodeWithText("重新上传？").assertDoesNotExist()
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(ai), retried) }
    }

    @Test fun failedRecognitionBatchHasNeitherScanNorPercentage() {
        show(recognition().apply { failure = "上传失败" },
            recognition().apply { state = "识别中"; percent = 99; failure = "识别失败" })
        text("2 张失败").assertIsDisplayed()
        assertNoProgress()
        toggle("最小化上传进度").performClick()
        text("0/2").assertIsDisplayed()
        assertNoProgress()
    }

    @Test fun mixedRecognitionKeepsProgressInRowsUntilOnlyOneScanRemains() {
        val ai = recognition().apply { percent = 99; state = "识别中" }
        val meal = breakfast()
        show(ai, meal)
        text("图片上传").assertIsDisplayed()
        text("0/2").assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(2)
        ui.onNode(scan, useUnmergedTree = true).assertIsDisplayed()
        text("42.00%").assertIsDisplayed()
        toggle("最小化上传进度").performClick()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        ui.onNode(scan, useUnmergedTree = true).assertDoesNotExist()
        ui.runOnIdle { meal.state = "完成"; meal.percent = 100 }
        text("AI 正在识别").assertIsDisplayed()
        text("1/2").assertIsDisplayed()
        ui.onNode(scan, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("%", substring = true).assertDoesNotExist()
        toggle("展开上传进度").performClick()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        text("营养成分表").assertIsDisplayed()
    }

    @Test fun normalFailureRetriesOnceButUnknownWriteCanBeDismissedWithoutResending() {
        val meal = breakfast().apply { failure = "文件无法读取" }
        show(meal)
        text("1 张失败").assertIsDisplayed()
        text("文件无法读取").assertIsDisplayed()
        ui.onNodeWithText("重试").assertHasClickAction().performClick()
        ui.onNodeWithText("重新上传？").assertDoesNotExist()
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(meal), retried)
            meal.state = "保存中"
            meal.failure = "写入结果未确认"
            meal.uncertain = true
        }
        text("早餐照片 · 结果未确认").assertIsDisplayed()
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("重新上传？").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        val remove = ui.onNodeWithContentDescription("移除任务").assertHasClickAction()
        val bounds = remove.getUnclippedBoundsInRoot()
        with(ui.density) {
            assertTrue(bounds.width.roundToPx() >= 48.dp.roundToPx())
            assertTrue(bounds.height.roundToPx() >= 48.dp.roundToPx())
        }
        remove.performClick()
        text("早餐照片 · 结果未确认").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(meal), retried)
            assertEquals(listOf(meal), removed)
            assertTrue(tasks.isEmpty())
        }
    }
}
