package com.fitapp.nativeapp

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*

class ComponentTest {
    @get:Rule val ui=createComposeRule()

    @Test fun photoDetailsKeepMissingSectionsAndCompareExactBytes() {
        var data by mutableStateOf(json("mime" to "image/jpeg"))
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AlbumProperties(data, 1536L, 128, 96, "", emptyMap(), false) {}
                }
            }
        }
        for (label in listOf("文件", "原文件名", "1.5 KB（1,536 字节）", "128 × 96", "上传处理",
            "原始大小", "拍摄信息 · EXIF", "曝光参数")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        check(ui.onAllNodesWithText("未知").fetchSemanticsNodes().size >= 12)
        ui.runOnIdle {
            data = json("uploadInfo" to json("action" to "jpeg", "originalBytes" to 2048,
                "jpegQuality" to 85, "camera" to "测试设备"))
        }
        for (label in listOf("0.85", "JPEG 压缩", "512 B（25.00%）", "测试设备")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun exerciseDemoUsesSquareBeforeNameAndCreditsInstructions() {
        val exercise = json("name" to "合成示例", "preset" to true, "media" to true,
            "archived" to true, "metric" to "floors", "muscle" to "chest",
            "secondary" to listOf("肩部", "手臂"), "steps" to listOf("测试步骤"))
        ui.setContent {
            FitTheme {
                Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    ExerciseDetails(exercise) { frame -> Box(frame.testTag("demo")) }
                }
            }
        }
        val frame = ui.onNodeWithTag("demo").getUnclippedBoundsInRoot()
        val width = frame.right - frame.left
        Assert.assertEquals(230f, width.value, 1f)
        Assert.assertEquals(width.value, (frame.bottom - frame.top).value, .5f)
        var last = frame.bottom
        for (text in listOf("动图 © Gym visual", "合成示例", "按层数记录", "练到哪里",
            "肩部、手臂", "动作要领", "测试步骤", "要领译自开源动作数据集，仅供参考")) {
            val bounds = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
            check(bounds.top >= last) { text }
            last = bounds.bottom
        }
        ui.onNodeWithText("已下架").assertExists()
        ui.onNodeWithText("器械").assertDoesNotExist()
        ui.onNodeWithText("测试步骤").performScrollTo().assertIsDisplayed()
    }

    @Test fun weekCalendarAlignsDateWithFirstSessionAndOpensTheChosenWorkout() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        val day = java.time.LocalDate.of(2026, 12, 19)
        val workouts = listOf(
            json("id" to 31L, "createdAt" to "${day}T09:10", "title" to "晨训"),
            json("id" to 32L, "createdAt" to "${day}T20:30", "title" to "晚训")
        )
        ui.setContent {
            FitTheme {
                Overview(app, day, json("weekCount" to 2, "count" to 4), mapOf(day.toString() to workouts), null)
            }
        }
        ui.onNodeWithText("本周训练").performClick()
        ui.onNodeWithText("本周 2 次 · 本月 4 次").assertIsDisplayed()
        ui.onAllNodesWithText("无训练记录").assertCountEquals(5)
        ui.onNodeWithText("—").assertExists()
        val morning = ui.onNodeWithText("09:10 · 晨训", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val date = ui.onNodeWithText("12/19 今天")
        val offset = date.getUnclippedBoundsInRoot().top - morning.getUnclippedBoundsInRoot().top
        Assert.assertTrue("date offset $offset", offset in (-2).dp..2.dp)
        val before = app.stack.toList()
        try {
            ui.onNodeWithText("20:30 · 晚训").performScrollTo().performClick()
            ui.onNodeWithText("本周训练日历").assertDoesNotExist()
            ui.runOnIdle {
                Assert.assertEquals("detail", app.stack.last().route)
                Assert.assertEquals(32L, app.stack.last().id)
            }
        } finally {
            ui.runOnIdle { if (app.stack.size == before.size + 1) app.back() }
        }
    }

    @Test fun destructiveDialogKeepsCancelAndNamedActionSeparate() {
        var cancelled = 0
        var removed = 0
        ui.setContent {
            FitTheme {
                Confirm("删除训练记录", "可恢复的测试记录", { cancelled++ }, "删除", true) { removed++ }
            }
        }
        ui.onNodeWithText("取消").assertIsDisplayed().performClick()
        Assert.assertEquals(1, cancelled)
        Assert.assertEquals(0, removed)
        ui.onNodeWithText("删除").assertIsDisplayed().performClick()
        Assert.assertEquals(1, removed)
    }

    @Test fun loginAndRegistrationKeepTheNoticeReachable() {
        var state by mutableStateOf(LoginState())
        ui.setContent {
            FitTheme { LoginScreen(state, { state = state.copy(register = it, error = "请检查输入") }, {}, {}) }
        }
        ui.onNodeWithText(AccessNotice).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("密码").performScrollTo().performTextInput("sample")
        ui.onNodeWithText("注册").performScrollTo().performClick()
        ui.onNodeWithText("请检查输入").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("至少 6 位").assertExists()
        ui.onNodeWithText(AccessNotice).performScrollTo().assertIsDisplayed()
    }

    @Test fun cancellingMealChoiceDoesNotStartCounting() {
        var open by mutableStateOf(true)
        var selected = ""
        ui.setContent {
            FitTheme {
                Label("原页面")
                if (open) ChooseCountMeal({ open = false }) { selected = it }
            }
        }
        ui.onNodeWithText("（现在）", substring = true).assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("（现在）", substring = true).assertDoesNotExist()
        ui.onNodeWithText("取消").assertDoesNotExist()
        ui.onNodeWithText("原页面").assertIsDisplayed()
        Assert.assertEquals("", selected)
    }

    @Test fun pageActionFollowsFormValuesAndLeavesWithTheForm() {
        val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        var value by mutableStateOf("原值")
        var saved = ""
        var visible by mutableStateOf(true)
        ui.setContent {
            FitTheme {
                Page(app, "内容") {
                    if (visible) {
                        val current = value
                        PageAction("提交") { saved = current }
                    }
                }
            }
        }
        ui.onNodeWithText("提交").assertIsDisplayed()
        ui.runOnIdle { value = "现值" }
        ui.onNodeWithText("提交").performClick()
        ui.runOnIdle { Assert.assertEquals("现值", saved); visible = false }
        ui.onNodeWithText("提交").assertDoesNotExist()
    }

    @Test fun enlargedHeaderPutsLongMonthControlsBelowTheTitle() {
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                androidx.compose.foundation.layout.Box(Modifier.width(300.dp)) {
                    PageHeader("训练日志", false, {}) { Chip("‹  2026年12月  ›") {} }
                }
            }
        }
        val title = ui.onNodeWithText("训练日志").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val month = ui.onNodeWithText("‹  2026年12月  ›").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        Assert.assertTrue(title.bottom <= month.top)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun motionTimelineAcceptsBothDirectionsBelowViewerActions() {
        lateinit var view: PlayerView
        val actions = mutableListOf<String>()
        val starts = mutableListOf<Long>()
        val stops = mutableListOf<Long>()
        val moves = mutableListOf<Long>()
        ui.setContent {
            Box(Modifier.fillMaxSize().testTag("player")) {
                AlbumViewport(playback = true, controls = {
                    Line(Modifier.testTag("actions")) {
                        ViewerAction("详情") { actions.add("details") }
                        ViewerAction("删除") { actions.add("delete") }
                    }
                }) {
                    AndroidView(factory = {
                        PlayerView(it).apply {
                            view = this
                            useController = true
                            controllerShowTimeoutMs = 0
                            setControllerAnimationEnabled(false)
                        }
                    }, modifier = Modifier.fillMaxSize())
                }
            }
        }
        ui.runOnIdle { view.showController() }
        val bar = ui.runOnIdle { view.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress) }
        ui.waitUntil(5000) { bar.isShown && bar.height > 0 && view.isControllerFullyVisible }
        val rect = ui.runOnIdle {
            // A real Media3 control with a local timeline. No decoder, account or gallery access.
            bar.setDuration(10_000)
            bar.isEnabled = true
            bar.addListener(object : TimeBar.OnScrubListener {
                override fun onScrubStart(timeBar: TimeBar, position: Long) { starts.add(position) }
                override fun onScrubMove(timeBar: TimeBar, position: Long) { moves.add(position) }
                override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                    stops.add(if (canceled) -1 else position)
                }
            })
            val origin = IntArray(2).also(view::getLocationInWindow)
            val pos = IntArray(2).also(bar::getLocationInWindow)
            val x = pos[0] - origin[0]
            val y = pos[1] - origin[1]
            android.graphics.Rect(x, y, x + bar.width, y + bar.height)
        }
        val player = ui.onNodeWithTag("player")
        fun scrub(from: Float, to: Float) {
            val before = moves.size
            // Route through the parent so an overlapping Compose button can intercept the down event.
            player.performTouchInput {
                fun point(fraction: Float) = Offset(rect.left + rect.width() * fraction, rect.exactCenterY())
                swipe(point(from), point(to), 400)
            }
            ui.runOnIdle { Assert.assertTrue("no scrub moves", moves.size > before) }
        }
        scrub(.04f, .96f)
        scrub(.96f, .04f)
        ui.runOnIdle {
            Assert.assertEquals(2, starts.size)
            Assert.assertEquals(2, stops.size)
            Assert.assertTrue("forward $starts $stops", starts[0] in 0..500L && stops[0] in 9500L..10000L)
            Assert.assertTrue("reverse $starts $stops", starts[1] in 9500L..10000L && stops[1] in 0..500L)
            Assert.assertTrue(actions.isEmpty())
        }
        val bottom = ui.onNodeWithTag("actions").fetchSemanticsNode().boundsInRoot.bottom
        val top = player.fetchSemanticsNode().boundsInRoot.top + rect.top
        Assert.assertTrue("actions bottom $bottom, timeline top $top", bottom <= top)
        ui.onNodeWithText("详情").performTouchInput { click() }
        ui.onNodeWithText("删除").performTouchInput { click() }
        ui.runOnIdle { Assert.assertEquals(listOf("details", "delete"), actions) }
    }

    @Test fun zoomedPhotoStaysInsideViewportAndResetsBeforeDismissal() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        val file = java.io.File.createTempFile("viewport", ".png", app.context.cacheDir)
        var moved = 0
        var closed = 0
        try {
            // The center, right edge and upper edge become visible at different stages of the gesture.
            val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.Red.toArgb())
                val canvas = android.graphics.Canvas(bitmap)
                val paint = android.graphics.Paint()
                paint.color = Color.Cyan.toArgb()
                canvas.drawRect(100f, 100f, 200f, 200f, paint)
                paint.color = Color.Blue.toArgb()
                canvas.drawRect(200f, 100f, 300f, 200f, paint)
                paint.color = Color.Green.toArgb()
                canvas.drawRect(0f, 0f, 300f, 100f, paint)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            ui.setContent {
                Box(Modifier.testTag("guard").size(280.dp).background(Color.Magenta), contentAlignment = Alignment.Center) {
                    Box(Modifier.testTag("viewport").size(200.dp)) {
                        AlbumViewport(playback = false, controls = {}) {
                            Zoomable(app, file, move = { moved++ }, close = { closed++ })
                        }
                    }
                }
            }
            val viewport = ui.onNodeWithTag("viewport")
            fun frame() = ui.onNodeWithTag("guard").captureToImage().toPixelMap()
            fun PixelMap.at(x: Float, y: Float) = this[(width * x).toInt(), (height * y).toInt()]
            fun checkFrame(stage: String, center: Color, zoomed: Boolean? = null) {
                // Capture the parent. A screenshot limited to the image would hide overflow.
                val pixels = frame()
                for (edge in listOf(.07f, .93f)) {
                    Assert.assertEquals("$stage vertical overflow", Color.Magenta, pixels.at(.5f, edge))
                    Assert.assertEquals("$stage horizontal overflow", Color.Magenta, pixels.at(edge, .5f))
                }
                Assert.assertEquals("$stage center", center, pixels.at(.5f, .5f))
                if (zoomed != null) for (x in listOf(.25f, .75f)) {
                    Assert.assertEquals("$stage top", if (zoomed) Color.Cyan else Color.Green, pixels.at(x, .25f))
                    Assert.assertEquals("$stage bottom", if (zoomed) Color.Cyan else Color.Red, pixels.at(x, .75f))
                }
            }
            ui.waitUntil(5000) { frame().at(.5f, .5f) == Color.Cyan }
            checkFrame("original", Color.Cyan, false)
            viewport.performTouchInput { doubleClick(center) }
            checkFrame("zoom", Color.Cyan, true)
            viewport.performTouchInput { swipe(percentOffset(.8f, .5f), percentOffset(.2f, .5f), 300) }
            checkFrame("left", Color.Blue)
            viewport.performTouchInput { swipe(percentOffset(.5f, .2f), percentOffset(.5f, .8f), 300) }
            checkFrame("down", Color.Green)
            Assert.assertEquals(0, moved)
            Assert.assertEquals(0, closed)
            viewport.performTouchInput { doubleClick(center) }
            checkFrame("reset", Color.Cyan, false)
            ui.runOnIdle { Assert.assertEquals(0, closed) }
            viewport.performTouchInput { swipe(percentOffset(.5f, .2f), percentOffset(.5f, .8f), 300) }
            ui.runOnIdle {
                Assert.assertEquals(1, closed)
                Assert.assertEquals(0, moved)
            }
        } finally {
            file.delete()
        }
    }


    @Test fun viewerGesturesKeepTapAndShortDragsAndRespectDirectionThresholds() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        val file = java.io.File.createTempFile("viewer-gestures", ".png", app.context.cacheDir)
        val moves = mutableListOf<Int>()
        var closed = 0
        var doubleTapTimeoutMs = 300L
        try {
            val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.Red.toArgb())
                val canvas = android.graphics.Canvas(bitmap)
                val paint = android.graphics.Paint()
                paint.color = Color.Cyan.toArgb()
                canvas.drawRect(100f, 100f, 200f, 200f, paint)
                paint.color = Color.Green.toArgb()
                canvas.drawRect(0f, 0f, 300f, 100f, paint)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            ui.setContent {
                val timeout = androidx.compose.ui.platform.LocalViewConfiguration.current.doubleTapTimeoutMillis
                androidx.compose.runtime.SideEffect { doubleTapTimeoutMs = timeout }
                Box(Modifier.testTag("viewer").size(300.dp)) {
                    AlbumViewport(playback = false, controls = {}) {
                        Zoomable(app, file, move = { moves.add(it) }, close = { closed++ })
                    }
                }
            }
            val viewer = ui.onNodeWithTag("viewer")
            fun frame() = viewer.captureToImage().toPixelMap()
            fun PixelMap.at(x: Float, y: Float) = this[(width * x).toInt(), (height * y).toInt()]
            fun settle() {
                ui.mainClock.advanceTimeBy(maxOf(doubleTapTimeoutMs, 300L) + 100L)
                ui.waitForIdle()
            }
            fun assertUnzoomed(stage: String) {
                val pixels = frame()
                Assert.assertEquals("$stage center", Color.Cyan, pixels.at(.5f, .5f))
                Assert.assertEquals("$stage top", Color.Green, pixels.at(.5f, .15f))
                Assert.assertEquals("$stage bottom", Color.Red, pixels.at(.5f, .85f))
            }
            fun dragDp(fromX: Float, fromY: Float, toX: Float, toY: Float) {
                viewer.performTouchInput {
                    swipe(Offset(fromX.dp.toPx(), fromY.dp.toPx()), Offset(toX.dp.toPx(), toY.dp.toPx()), 300)
                }
                settle()
            }

            ui.waitUntil(5000) { frame().at(.5f, .5f) == Color.Cyan }
            assertUnzoomed("initial")

            // Single tap must not dismiss; advance past the double-tap window and move the next touch away.
            viewer.performTouchInput { click(Offset(75.dp.toPx(), 150.dp.toPx())) }
            settle()
            Assert.assertEquals("tap should not dismiss", 0, closed)
            Assert.assertEquals("tap should not navigate", emptyList<Int>(), moves)
            assertUnzoomed("after tap")

            // Vertical drags shorter than the 90dp threshold must not dismiss.
            dragDp(225f, 115f, 225f, 185f)
            Assert.assertEquals("short down swipe should not dismiss", 0, closed)
            Assert.assertEquals("short down swipe should not navigate", emptyList<Int>(), moves)
            assertUnzoomed("after short down swipe")

            dragDp(200f, 185f, 200f, 115f)
            Assert.assertEquals("short up swipe should not dismiss", 0, closed)
            Assert.assertEquals("short up swipe should not navigate", emptyList<Int>(), moves)
            assertUnzoomed("after short up swipe")

            // Horizontal drags above the 60dp threshold must navigate in matching directions.
            dragDp(80f, 150f, 220f, 150f)
            Assert.assertEquals("right swipe should not dismiss", 0, closed)
            Assert.assertEquals("right swipe direction", listOf(-1), moves)

            dragDp(220f, 180f, 80f, 180f)
            Assert.assertEquals("left swipe should not dismiss", 0, closed)
            Assert.assertEquals("left swipe direction", listOf(-1, 1), moves)

            // Horizontal-dominant drags with vertical travel beyond 90dp must only navigate.
            dragDp(60f, 90f, 240f, 210f)
            Assert.assertEquals("down-right diagonal swipe should not dismiss", 0, closed)
            Assert.assertEquals("down-right diagonal swipe direction", listOf(-1, 1, -1), moves)

            dragDp(240f, 210f, 60f, 90f)
            Assert.assertEquals("up-left diagonal swipe should not dismiss", 0, closed)
            Assert.assertEquals("up-left diagonal swipe direction", listOf(-1, 1, -1, 1), moves)

            // Vertical drags beyond the 90dp threshold must dismiss in both directions without navigating.
            dragDp(150f, 215f, 150f, 85f)
            Assert.assertEquals("up swipe should dismiss", 1, closed)
            Assert.assertEquals("up swipe should not navigate", listOf(-1, 1, -1, 1), moves)

            dragDp(150f, 85f, 150f, 215f)
            Assert.assertEquals("down swipe should dismiss", 2, closed)
            Assert.assertEquals("down swipe should not navigate", listOf(-1, 1, -1, 1), moves)
        } finally {
            file.delete()
        }
    }

    @Test fun viewerActionsAreReadableAndDisabledActionsStayInactive() {
        var selected = ""
        ui.setContent {
            FitTheme {
                androidx.compose.foundation.layout.Row {
                    ViewerAction("详情") { selected = "详情" }
                    ViewerAction("删除中…", enabled = false) { selected = "删除" }
                }
            }
        }
        ui.onNodeWithText("详情").assertIsDisplayed().performClick()
        ui.onNodeWithText("删除中…").assertIsNotEnabled()
        Assert.assertEquals("详情", selected)
        Assert.assertEquals(0xffffffff.toInt(), ViewerInk.toArgb())
        Assert.assertEquals(0xff111214.toInt(), ViewerControl.toArgb())
    }

    @Test fun trendCursorTracksGesturesAndDoesNotInventMissingMeasurements() {
        val days = (1..11).map { "日期$it" }
        val values = List(11) { if (it == 4) Float.NaN else 70f + it }
        ui.setContent {
            FitTheme {
                Trend(values, Modifier.width(300.dp).height(180.dp).testTag("trend"), labels = days, unit = " kg")
            }
        }
        val chart = ui.onNodeWithTag("trend")
        chart.performTouchInput { swipe(percentOffset(.92f, .5f), percentOffset(.24f, .5f), 500) }
        ui.onAllNodesWithText(days.last()).assertCountEquals(1)
        chart.performTouchInput { click(percentOffset(.5f, .5f)) }
        ui.onNodeWithText("日期5").assertIsDisplayed()
        ui.onNodeWithText("—").assertIsDisplayed()
        chart.performTouchInput { swipe(percentOffset(.24f, .5f), percentOffset(.98f, .5f), 600) }
        ui.onAllNodesWithText(days.last()).assertCountEquals(2)
        ui.onNodeWithText("—").assertDoesNotExist()
    }


    @Test fun trendInspectsWithOneFingerAndChangesTheWindowWithTwo() {
        val days = (1..400).map { "D$it" }
        val values = List(400) { it.toFloat() }
        ui.setContent {
            FitTheme {
                Trend(values, Modifier.width(300.dp).height(200.dp).testTag("history"),
                    labels = days, unit = " g", zeroBased = true)
            }
        }
        val chart = ui.onNodeWithTag("history")
        fun window(): IntRange {
            val labels = ui.onAllNodesWithText("D", substring = true).fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.Text].single().text.removePrefix("D").toInt() }
            Assert.assertEquals(3, labels.size)
            return labels.min()..labels.max()
        }
        fun transform(fromA: Float, fromB: Float, toA: Float, toB: Float) {
            chart.performTouchInput {
                down(0, percentOffset(fromA, .5f))
                down(1, percentOffset(fromB, .5f))
                for (step in 1..16) {
                    val fraction = step / 16f
                    updatePointerTo(0, percentOffset(fromA + (toA - fromA) * fraction, .5f))
                    updatePointerTo(1, percentOffset(fromB + (toB - fromB) * fraction, .5f))
                    move()
                }
                up(1)
                up(0)
            }
        }
        Assert.assertEquals(371..400, window())
        chart.performTouchInput { swipe(percentOffset(.32f, .5f), percentOffset(.78f, .5f), 450) }
        Assert.assertEquals(371..400, window())
        ui.onAllNodesWithText("D400").assertCountEquals(1)
        transform(.32f, .52f, .66f, .86f)
        val shifted = window()
        Assert.assertTrue(shifted.last < 400)
        Assert.assertEquals(30, shifted.count())
        repeat(3) { transform(.31f, .91f, .58f, .64f) }
        Assert.assertEquals(365, window().count())
        repeat(4) { transform(.58f, .64f, .31f, .91f) }
        Assert.assertEquals(3, window().count())
    }

    @Test fun repeatedTrendLookupsRetainPrecisionAndChangingTheUnitReplacesReadouts() {
        val values = listOf(-0f, Float.NaN, .0000125f, 12345678f, 78.125f)
        val readings = TrendReadouts(values, " kg")
        Assert.assertEquals(listOf("0 kg", "—", "0.0000125 kg", "12345678 kg", "78.125 kg"),
            values.indices.map { readings[it] })
        val first = readings[4]
        Assert.assertSame(first, readings[4])
        var unit by mutableStateOf(" kg")
        ui.setContent { FitTheme { Trend(values, Modifier.height(180.dp), unit = unit) } }
        ui.onNodeWithText("78.125 kg").assertIsDisplayed()
        ui.runOnIdle { unit = " g" }
        ui.onNodeWithText("78.125 kg").assertDoesNotExist()
        ui.onNodeWithText("78.125 g").assertIsDisplayed()
    }

    @Test fun trendLabelsFollowVisibleDataAndIgnoreMissingValues() {
        var values by mutableStateOf(listOf(999f,72.5f,68f)+List(28){Float.NaN})
        ui.setContent { FitTheme { Trend(values,Modifier.height(180.dp),unit=" kg") } }
        ui.onNodeWithText("72.5 kg").assertIsDisplayed()
        ui.onNodeWithText("68 kg").assertIsDisplayed()
        ui.onNodeWithText("999 kg").assertDoesNotExist()
        ui.runOnIdle { values=listOf(70f) }
        ui.onAllNodesWithText("70 kg").assertCountEquals(2)
        ui.runOnIdle { values=listOf(70f,70f,Float.NaN) }
        ui.onNodeWithText("70 kg").assertIsDisplayed()
        ui.runOnIdle { values=listOf(Float.NaN) }
        ui.onNodeWithText("暂无记录").assertIsDisplayed()
    }

    @Test fun trainingLogRetryReplacesOnlyTheFailedPage() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        var failed = false
        var version = 1
        ui.setContent {
            FitTheme {
                Column {
                    repeat(2) { page ->
                        TrainingLoad(app, page, {
                            if (failed && page == 1) throw java.io.IOException("读取中断")
                            "页$page 版本$version"
                        }, "训练记录", clearOnError = true) { Label(it) }
                    }
                }
            }
        }
        ui.onNodeWithText("页1 版本1").assertIsDisplayed()
        ui.runOnIdle { version++; failed = true; app.refresh() }
        ui.onNodeWithText("页0 版本2").assertIsDisplayed()
        ui.onNodeWithText("页1 版本1").assertDoesNotExist()
        ui.onNodeWithText("训练记录 · 读取中断").assertIsDisplayed()
        ui.runOnIdle { version++; failed = false }
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("页1 版本3").assertIsDisplayed()
        ui.onNodeWithText("页0 版本2").assertIsDisplayed()
    }

    @Test fun appendFailureKeepsRowsButFailedRefreshCannotOfferStaleEntries() {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        var failAt: Int? = 1
        var first = 1L
        val requests = mutableListOf<Int>()
        var invalidations = 0
        ui.setContent {
            FitTheme {
                Column {
                    PagedRecords(app, "fixture", 1, { offset ->
                        requests.add(offset)
                        if (failAt == offset) throw java.io.IOException()
                        if (offset == 0) listOf(json("id" to first), json("id" to 2L))
                        else listOf(json("id" to 2L))
                    }, onRefreshFailure = { invalidations++ }) { rows -> rows.forEach { Label("条目 ${it.getLong("id")}") } }
                }
            }
        }
        ui.onNodeWithText("加载更多").performClick()
        ui.onNodeWithText("加载失败，点此重试").assertIsDisplayed()
        ui.onNodeWithText("条目 1").assertIsDisplayed()
        ui.runOnIdle { failAt = null }
        ui.onNodeWithText("加载失败，点此重试").performClick()
        ui.onNodeWithText("条目 2").assertIsDisplayed()
        ui.runOnIdle {
            Assert.assertEquals(0, invalidations)
            Assert.assertEquals(listOf(0, 1, 1), requests)
            first = 3L
            failAt = 0
            app.refresh()
        }
        ui.onNodeWithText("加载失败，点此重试").assertIsDisplayed()
        ui.onNodeWithText("条目 1").assertDoesNotExist()
        ui.onNodeWithText("条目 2").assertDoesNotExist()
        ui.runOnIdle { failAt = null }
        ui.onNodeWithText("加载失败，点此重试").performClick()
        ui.onNodeWithText("条目 3").assertIsDisplayed()
        ui.onNodeWithText("条目 2").assertIsDisplayed()
        ui.runOnIdle {
            Assert.assertEquals(1, invalidations)
            Assert.assertEquals(listOf(0, 1, 1, 0, 0, 1), requests)
        }
    }

    @Test fun failedUploadsStopShowingProgressAndKeepRecoveryActions() {
        val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15000) { app.ready }
        Assume.assumeTrue(app.userId==0L && app.uploads.isEmpty())
        val task=Upload("/food-recognition",Uri.EMPTY,"营养表",emptyMap(),"test",true,"test",{},{}).apply {
            state="识别中"
            percent=99
        }
        try {
            ui.runOnUiThread { app.uploads.add(task) }
            ui.setContent { FitTheme { UploadPanel(app) } }
            ui.onNodeWithText("AI 正在识别").assertIsDisplayed()
            ui.runOnIdle { task.failure="图片无法识别" }
            ui.onNodeWithText("识别失败").assertIsDisplayed()
            ui.onNodeWithText("营养表 · 识别中 99%").assertDoesNotExist()
            ui.onNodeWithText("营养表 · 识别失败").assertIsDisplayed()
            ui.onNodeWithText("图片无法识别").assertIsDisplayed()
            ui.onNodeWithText("重试").assertHasClickAction()
            ui.onNodeWithContentDescription("移除任务").assertHasClickAction()
            ui.runOnIdle { task.state="上传中" }
            ui.onNodeWithText("营养表 · 上传失败").assertIsDisplayed()
            ui.runOnIdle {
                task.uncertain=true
                task.failure="网络异常，写入结果未确认，请先刷新核对"
            }
            ui.onNodeWithText("营养表 · 结果未确认").assertIsDisplayed()
            ui.onNodeWithText("%",substring=true).assertDoesNotExist()
            ui.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
        } finally { ui.runOnUiThread { app.uploads.remove(task) } }
    }

    @Test fun frostedCardUsesTheSkyAndBottomBarCastsAnOffsetShadow() {
        var visible by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                if (visible) Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Box(Modifier.fillMaxWidth().height(100.dp).glassFrame())
                    Box(Modifier.padding(top = 50.dp).fillMaxWidth().height(62.dp).glassFrame(TabShape, FloatFrost))
                }
            }
        }
        val plain = ui.onRoot().captureToImage().toPixelMap()
        ui.runOnIdle { visible = true }
        val glass = ui.onRoot().captureToImage().toPixelMap()
        val x = glass.width * 4 / 5
        val y = with(ui.density) { 64.dp.roundToPx() }
        val shadow = with(ui.density) { 238.dp.roundToPx() }
        val inner = glass[x, y]
        val base = plain[x, y]
        Assert.assertTrue("tinted card $inner over $base", inner.red > base.red && inner.blue > inner.red)
        Assert.assertTrue("filtered sky $inner over $base",
            inner.blue - inner.red > (base.blue - base.red) * (1f - Frost.alpha))
        Assert.assertTrue("shadow at +6dp", glass[x, shadow].red < plain[x, shadow].red)
    }

    @Test fun themeAndScanStayConsistentInSheets() {
        val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15000) { app.ready }
        Assume.assumeTrue(app.userId==0L && app.uploads.isEmpty())
        val task=Upload("/food-recognition",Uri.EMPTY,"营养表",emptyMap(),"test",true,"test",{},{}).apply {
            state="上传中"
            percent=42
        }
        var sheet by mutableStateOf(false)
        try {
            ui.runOnUiThread { app.uploads.add(task) }
            ui.setContent {
                FitTheme {
                    CompositionLocalProvider(LocalPanelApp provides app) {
                        if(app.sheetHosts.isEmpty()) UploadPanel(app)
                        if(sheet) Sheet("当前餐次",{sheet=false}) { Label("选择图片") }
                    }
                }
            }
            Assert.assertEquals(0xffd9521b.toInt(),Accent.toArgb())
            Assert.assertEquals(0xff1d1d1f.toInt(),Ink.toArgb())
            ui.onNodeWithText("图片上传").assertIsDisplayed()
            ui.onNodeWithText("42.00%").assertIsDisplayed()
            ui.runOnIdle { sheet=true }
            ui.onNodeWithText("当前餐次").assertIsDisplayed()
            ui.onNodeWithText("42.00%").assertIsDisplayed()
            ui.onNodeWithContentDescription("最小化上传进度").assertIsDisplayed()
            ui.runOnIdle { task.state="识别中" }
            ui.onNodeWithText("AI 正在识别").assertIsDisplayed()
            ui.onNodeWithText("营养表").assertIsDisplayed()
            ui.onNodeWithText("%",substring=true).assertDoesNotExist()
            ui.onNodeWithContentDescription("最小化上传进度").performClick()
            ui.runOnIdle { sheet=false }
            ui.onNodeWithText("AI 正在识别").assertIsDisplayed()
            ui.onNodeWithText("营养表").assertDoesNotExist()
            ui.onNodeWithContentDescription("展开上传进度").performClick()
            ui.onNodeWithText("营养表").assertIsDisplayed()
        } finally { ui.runOnUiThread { app.uploads.remove(task) } }
    }
}
