package com.fitapp.nativeapp

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test

class AlbumMetadataTest {
    @get:Rule val ui = createComposeRule()

    private val longSyntheticName =
        "合成餐照_20261224_081530_very_long_unbroken_filename_0123456789_abcdefghijklmnopqrstuvwxyz.jpg"

    private val syntheticExif = mapOf(
        "takenAt" to "2026:12:20 01:02:03",
        "camera" to "合成EXIF相机",
        "lens" to "合成EXIF镜头",
        "exposure" to "f/1.8 · 1/125s · ISO 400"
    )

    private fun syntheticMetadata(fileName: String): Obj = json(
        "mime" to "image/jpeg",
        "createdAt" to "2026-12-24T08:15:30Z",
        "uploadInfo" to json(
            "fileName" to fileName,
            "quality" to "high",
            "action" to "jpeg",
            "jpegQuality" to 82,
            "thresholdMb" to 1.5,
            "originalWidth" to 2400,
            "originalHeight" to 1800,
            "originalBytes" to 2_621_440L,
            "takenAt" to "2026:12:24 08:15:30",
            "camera" to "合成上传相机",
            "lens" to "   "
        )
    )

    private fun expectedEntries(fileName: String): List<Pair<String, String?>> = listOf(
        "文件" to null,
        "原文件名" to fileName,
        "保存格式" to "JPEG",
        "保存大小" to "1.50 MB（1,572,864 字节）",
        "保存分辨率" to "1200 × 900",
        "像素数" to "1,080,000",
        "上传时间" to "2026-12-24 08:15:30",
        "实况照片" to null,
        "视频大小" to "512000 字节",
        "视频编码" to "video/avc",
        "视频分辨率" to "1080 × 1440",
        "视频时长" to "1500 毫秒",
        "音轨" to "有",
        "上传处理" to null,
        "画质档位" to "高",
        "实际处理" to "仅压缩封面",
        "跳过压缩原因" to "未跳过",
        "JPEG 参数" to "0.82",
        "直传阈值" to "1.5 MB",
        "原始分辨率" to "2400 × 1800",
        "原始大小" to "2.50 MB（2,621,440 字节）",
        "节省空间" to "1.00 MB（40.00%）",
        "拍摄信息 · EXIF" to null,
        "拍摄时间" to "2026:12:24 08:15:30",
        "设备" to "合成上传相机",
        "镜头" to "合成EXIF镜头",
        "曝光参数" to "f/1.8 · 1/125s · ISO 400"
    )

    @Composable
    private fun SyntheticLiveSection() {
        Label("实况照片", bold = true)
        listOf(
            "视频大小" to "512000 字节",
            "视频编码" to "video/avc",
            "视频分辨率" to "1080 × 1440",
            "视频时长" to "1500 毫秒",
            "音轨" to "有"
        ).forEach { (name, value) ->
            Line {
                Label(name, Modifier.width(96.dp), 13, Muted)
                Label(value, Modifier.weight(1f), 14)
            }
        }
    }

    private fun checkOrderAndBounds(
        entries: List<Pair<String, String?>>,
        container: DpRect? = null
    ) {
        var previousBottom: Dp? = null
        for ((label, value) in entries) {
            val labelBounds = ui.onNodeWithText(label).getUnclippedBoundsInRoot()
            val rowTop: Dp
            val rowBottom: Dp
            if (value == null) {
                if (container != null) {
                    Assert.assertTrue(
                        "$label overflows: $labelBounds vs $container",
                        labelBounds.left >= container.left && labelBounds.right <= container.right
                    )
                }
                rowTop = labelBounds.top
                rowBottom = labelBounds.bottom
            } else {
                val valueBounds = ui.onNodeWithText(value).getUnclippedBoundsInRoot()
                Assert.assertTrue(
                    "$label overlaps $value horizontally: $labelBounds vs $valueBounds",
                    labelBounds.right <= valueBounds.left
                )
                if (container != null) {
                    Assert.assertTrue(
                        "$label overflows: $labelBounds vs $container",
                        labelBounds.left >= container.left && labelBounds.right <= container.right
                    )
                    Assert.assertTrue(
                        "$value overflows: $valueBounds vs $container",
                        valueBounds.left >= container.left && valueBounds.right <= container.right
                    )
                }
                rowTop = minOf(labelBounds.top, valueBounds.top)
                rowBottom = maxOf(labelBounds.bottom, valueBounds.bottom)
            }
            if (previousBottom != null) {
                Assert.assertTrue(
                    "$label overlaps previous row: prev=$previousBottom top=$rowTop",
                    previousBottom <= rowTop
                )
            }
            previousBottom = rowBottom
        }
    }

    @Test fun motionCoverMetadataFollowsSectionOrderAndPrefersUploadExif() {
        val fileName = "synthetic_live.jpg"
        val metadata = syntheticMetadata(fileName)
        ui.setContent {
            FitTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    AlbumProperties(
                        metadata, 1_572_864L, 1200, 900, "image/png", syntheticExif, motion = true
                    ) { SyntheticLiveSection() }
                }
            }
        }
        checkOrderAndBounds(expectedEntries(fileName))
        ui.onNodeWithText("2026:12:20 01:02:03").assertDoesNotExist()
        ui.onNodeWithText("合成EXIF相机").assertDoesNotExist()
        ui.onAllNodesWithText("未知").assertCountEquals(0)
        ui.onNodeWithText("仅压缩封面").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("f/1.8 · 1/125s · ISO 400").performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowLargeFontLongFilenameAndLastRowScrollWithoutOverlap() {
        val metadata = syntheticMetadata(longSyntheticName)
        lateinit var scroll: ScrollState
        ui.setContent {
            FitTheme {
                val density = LocalDensity.current
                scroll = rememberScrollState()
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    Column(
                        Modifier.width(280.dp).height(320.dp).testTag("album-details")
                            .verticalScroll(scroll)
                    ) {
                        AlbumProperties(
                            metadata, 1_572_864L, 1200, 900, "image/png", syntheticExif, motion = true
                        ) { SyntheticLiveSection() }
                    }
                }
            }
        }
        ui.runOnIdle { Assert.assertTrue("expected scrollable details", scroll.maxValue in 1 until Int.MAX_VALUE) }
        val container = ui.onNodeWithTag("album-details").getUnclippedBoundsInRoot()
        checkOrderAndBounds(expectedEntries(longSyntheticName), container)

        ui.onNodeWithText(longSyntheticName).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("原文件名").assertIsDisplayed()

        ui.onNodeWithText("f/1.8 · 1/125s · ISO 400").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("曝光参数").assertIsDisplayed()
        val viewport = ui.onNodeWithTag("album-details").fetchSemanticsNode().boundsInRoot
        val lastLabel = ui.onNodeWithText("曝光参数").fetchSemanticsNode().boundsInRoot
        val lastValue = ui.onNodeWithText("f/1.8 · 1/125s · ISO 400").fetchSemanticsNode().boundsInRoot
        Assert.assertTrue(
            "last label clipped: $lastLabel in $viewport",
            lastLabel.top >= viewport.top && lastLabel.bottom <= viewport.bottom
        )
        Assert.assertTrue(
            "last value clipped: $lastValue in $viewport",
            lastValue.top >= viewport.top && lastValue.bottom <= viewport.bottom
        )
    }
}
