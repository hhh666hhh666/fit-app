package com.fitapp.nativeapp

import android.graphics.Bitmap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DiaryPreviewTest {
    @get:Rule val ui = createComposeRule()
    private val app get() =
        (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app

    private fun layout(text: String): TextLayoutResult {
        val node = ui.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        return results.first()
    }

    @Test fun diaryKeepsTitleHierarchyWithoutRestylingOtherDocuments() {
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DiaryPreview(app, "周末", "# 晨练\n## 热身\n沿河慢跑")
                    LifeMarkdown(app, "## 更新说明")
                }
            }
        }
        fun size(text: String) = layout(text).layoutInput.style.fontSize.value
        assertTrue(size("周末") > size("晨练"))
        assertTrue(size("晨练") > size("热身"))
        assertEquals(size("沿河慢跑"), size("热身"), 0f)
        assertEquals(22f, size("更新说明"), 0f)
        assertEquals(FontWeight.Black, layout("周末").layoutInput.style.fontWeight)
        assertEquals(FontWeight.Black, layout("热身").layoutInput.style.fontWeight)
        assertEquals(FontWeight.Bold, layout("更新说明").layoutInput.style.fontWeight)
    }

    @Test fun diaryBulletsAreSpacedApartFromTheirTextButGroupedTogether() {
        val body = "## 下次安排\n- 热身 10 分钟\n* 记录组间时间"
        assertEquals("下次安排 热身 10 分钟 记录组间时间", plainTitle(body))
        assertEquals("• 原文", plainTitle("• 原文"))
        assertEquals("• 热身 10 分钟", parseDiary(body, rich = false)[1].body)
        ui.setContent {
            FitTheme {
                Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                    DiaryPreview(app, "", body)
                }
            }
        }
        val dots = ui.onAllNodesWithText("•", useUnmergedTree = true).assertCountEquals(2)
        val first = ui.onNodeWithText("热身 10 分钟").getUnclippedBoundsInRoot()
        val second = ui.onNodeWithText("记录组间时间").getUnclippedBoundsInRoot()
        assertTrue(first.left - dots[0].getUnclippedBoundsInRoot().right >= 7.dp)
        assertEquals(first.left, second.left)
        assertTrue(second.top - first.bottom in 3.dp..5.dp)
    }

    @Test fun writeActionFollowsRealScrollAndLeavesSpaceForTheLastRecord() {
        val selecting = mutableStateOf(false)
        val draft = mutableStateOf(false)
        var clicks = 0
        lateinit var scroll: ScrollState
        lateinit var scope: CoroutineScope
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
                    Box(Modifier.size(280.dp, 360.dp)) {
                        DiaryListBody(app, selecting.value, draft.value, onWrite = { clicks++ }) {
                            val position = requireNotNull(currentListScroll())
                            val jobs = rememberCoroutineScope()
                            SideEffect { scroll = position; scope = jobs }
                            repeat(10) { Label("日记 $it", Modifier.fillMaxWidth().height(56.dp)) }
                        }
                    }
                }
            }
        }
        fun moveTo(target: (ScrollState) -> Int) {
            ui.runOnIdle { scope.launch { scroll.scrollTo(target(scroll)) } }
            ui.waitForIdle()
        }
        fun compact() = ui.onNodeWithContentDescription("写一篇").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("写一篇").assertIsDisplayed().assertHasClickAction()
        moveTo { it.maxValue }
        val last = ui.onNodeWithText("日记 9").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(last.bottom < compact().getUnclippedBoundsInRoot().top)
        ui.onNodeWithText("写一篇").assertDoesNotExist()
        moveTo { it.value - 2 }
        compact().performClick()
        moveTo { it.maxValue / 2 }
        ui.onNodeWithText("写一篇").assertIsDisplayed()
        moveTo { it.maxValue }
        compact()
        moveTo { 0 }
        ui.onNodeWithText("写一篇").assertIsDisplayed()
        ui.runOnIdle { assertEquals(1, clicks); selecting.value = true }
        ui.onNodeWithText("写一篇").assertDoesNotExist()
        ui.onNodeWithContentDescription("写一篇").assertDoesNotExist()
        ui.runOnIdle { selecting.value = false; draft.value = true }
        ui.onNodeWithText("继续写").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun previewLeavesRoomForImageLabelAndClampsLongEntries() {
        val short = "今天沿着河堤散步拍下日落和晚霞"
        val long = "沿河慢跑".repeat(20)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Glass(Modifier.requiredWidth(390.dp).padding(horizontal = PageGutter)) {
                        listOf("$short\n![图片](diary-photo:7)", long).forEach { preview ->
                            val row = json("writtenAt" to "2026-12-20T08:30", "title" to "运动", "preview" to preview)
                            DiaryListRow(row, false, false, {}, {})
                        }
                    }
                }
            }
        }
        val summary = layout("$short [图片]")
        assertEquals(1, summary.lineCount)
        assertFalse(summary.isLineEllipsized(0))
        assertEquals(2, layout(long).lineCount)
        ui.onNodeWithText("›", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun lunchSummaryKeepsTheNextHeadingTogetherWithoutListMarkers() {
        val note = "## 午餐记录\n糙米饭配鸡胸肉，提前分好份量。\n\n**下次安排**\n- 热身 10 分钟\n- 记录组间时间"
        val summary = "午餐记录 糙米饭配鸡胸肉，提前分好份量。 下次安排 热身 10 分钟 记录组间时间"
        val row = json("writtenAt" to "2026-12-24T11:18", "title" to "午餐记录", "preview" to note)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Glass(Modifier.requiredWidth(393.dp).padding(horizontal = PageGutter), verticalInset = 10.dp) {
                        DiaryListRow(row, false, false, {}, {})
                    }
                }
            }
        }
        val lines = layout(summary)
        assertEquals(2, lines.lineCount)
        assertEquals(summary.indexOf("下次安排"), lines.getLineStart(1))
        assertFalse(lines.isLineEllipsized(1))
    }

    @Test fun retryRendersUncroppedRoundedPhotoAndOpensViewer() {
        val file = File.createTempFile("diary-preview", ".png", app.context.cacheDir)
        var loads = 0
        var opens = 0
        try {
            val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.RED)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            ui.setContent {
                FitTheme {
                    Column(Modifier.width(270.dp).verticalScroll(rememberScrollState()).background(Color.White)) {
                        DiaryPhoto(app, load = {
                            if (++loads == 1) throw IOException()
                            file
                        }) { opens++ }
                    }
                }
            }
            ui.onNodeWithText("重试").performClick()
            ui.waitUntil(5000) {
                ui.onAllNodesWithContentDescription("照片").fetchSemanticsNodes().singleOrNull()?.let {
                    abs(it.size.width * 2 - it.size.height * 3) <= 2
                } == true
            }
            val photo = ui.onNodeWithContentDescription("照片").assertIsDisplayed()
            val pixels = photo.captureToImage().toPixelMap()
            assertTrue(pixels[0, 0].green > .9f)
            assertTrue(pixels[pixels.width / 2, pixels.height / 2].green < .1f)
            photo.performClick()
            ui.runOnIdle {
                assertEquals(2, loads)
                assertEquals(1, opens)
            }
        } finally { file.delete() }
    }

    @Test fun veryTallPhotoKeepsBoundedPreviewWithAnOpenAction() {
        val file = File.createTempFile("long-preview", ".png", app.context.cacheDir)
        var opened = false
        val validation = CompletableDeferred<Unit>()
        lateinit var scope: CoroutineScope
        try {
            val bitmap = Bitmap.createBitmap(20, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.BLUE)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            ui.setContent {
                FitTheme {
                    val currentScope = rememberCoroutineScope()
                    SideEffect { scope = currentScope }
                    Column(Modifier.width(270.dp).verticalScroll(rememberScrollState())) {
                        DiaryPhoto(app, load = {
                            if (opened) {
                                validation.await()
                                throw ApiError(404, "不存在")
                            }
                            file
                        }) { opened = true }
                        Label("图片后面的内容")
                    }
                }
            }
            val photo = ui.onNodeWithContentDescription("照片")
            ui.waitUntil(5000) {
                ui.onAllNodesWithContentDescription("照片").fetchSemanticsNodes().singleOrNull()?.let {
                    it.size.height > 4 * it.size.width
                } == true
            }
            photo.assertHeightIsEqualTo(1200.dp).assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
            ui.runOnIdle { assertTrue(opened) }
            val after = ui.onNodeWithText("图片后面的内容")
            val before = after.getUnclippedBoundsInRoot()
            ui.runOnIdle { scope.launch { app.refreshFromPull() } }
            photo.assertDoesNotExist()
            assertEquals(before, after.getUnclippedBoundsInRoot())
            validation.complete(Unit)
            ui.onNodeWithText("图片已删除").assertIsDisplayed()
            photo.assertDoesNotExist()
        } finally { file.delete() }
    }
}
