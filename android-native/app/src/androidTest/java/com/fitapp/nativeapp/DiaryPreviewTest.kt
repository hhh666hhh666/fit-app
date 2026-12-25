package com.fitapp.nativeapp

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.math.abs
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
        try {
            val bitmap = Bitmap.createBitmap(20, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.BLUE)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            ui.setContent {
                FitTheme {
                    Column(Modifier.width(270.dp).verticalScroll(rememberScrollState())) {
                        DiaryPhoto(app, load = { file }) { opened = true }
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
        } finally { file.delete() }
    }
}
