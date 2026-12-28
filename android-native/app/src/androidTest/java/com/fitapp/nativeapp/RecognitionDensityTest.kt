package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class RecognitionDensityTest {
    @get:Rule val ui = createComposeRule()

    // Reference spacing is defined at font scale 1. The long-value cases use 1.4.
    @androidx.compose.runtime.Composable
    private fun ReferenceTheme(content: @androidx.compose.runtime.Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
            FitTheme { content() }
        }
    }

    private fun DpRect.centerY(): Float = (top.value + bottom.value) / 2f

    private fun assertCenterStep(pair: String, prev: DpRect, next: DpRect) {
        val step = next.centerY() - prev.centerY()
        Assert.assertTrue("$pair center spacing ${step}dp should be in 38.5..41.5dp", step in 38.5f..41.5f)
    }

    private fun assertInsideWidth(name: String, bounds: DpRect, width: Dp) {
        Assert.assertTrue("$name left=${bounds.left} must be >= 0.dp", bounds.left >= 0.dp)
        Assert.assertTrue("$name right=${bounds.right} must be <= $width", bounds.right <= width)
        Assert.assertTrue("$name height=${bounds.bottom - bounds.top} must be > 0.dp", bounds.bottom > bounds.top)
    }

    private fun assertNoOverlap(aName: String, a: DpRect, bName: String, b: DpRect) {
        val separated = a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top
        Assert.assertTrue("$aName ($a) overlaps $bName ($b)", separated)
    }

    private fun assertWeight(label: String, weight: FontWeight) {
        val result = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
        Assert.assertEquals(label, weight, result.single().layoutInput.style.fontWeight)
    }

    @Test fun failureCardsHaveUniformGapsWithoutStretchingTokenRows() {
        val reason = "模拟样本，无法辨识份量"
        val log = json(
            "success" to false, "kind" to "meal", "round" to 2, "errorMessage" to reason,
            "model" to "local-demo", "tokensIn" to 650, "tokensOut" to 180, "cachedTokens" to 50
        )
        ui.setContent {
            ReferenceTheme {
                Column(Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    RecognitionDetailContent(log)
                }
            }
        }
        val cards = ui.onAllNodesWithTag("recognition_detail_card").assertCountEquals(9)
        val bounds = (0 until 9).map { cards[it].getUnclippedBoundsInRoot() }
        bounds.zipWithNext().forEachIndexed { index, (previous, next) ->
            Assert.assertEquals("card gap after $index", 12f, (next.top - previous.bottom).value, .5f)
        }
        assertWeight(reason, FontWeight.ExtraBold)
        assertWeight("模型与参数", FontWeight.ExtraBold)
        val labels = listOf("输入", "其中命中缓存", "其中未命中", "输出", "其中思考", "合计")
        labels.map { ui.onNodeWithText(it).getUnclippedBoundsInRoot() }.zipWithNext().forEach { (before, after) ->
            val step = after.centerY() - before.centerY()
            Assert.assertTrue("compact token step $step", step in 31f..35f)
        }
    }

    @Test fun detailTokenRowsKeepReferenceCenterSpacing() {
        val log = json(
            "id" to 42L,
            "kind" to "meal",
            "success" to true,
            "round" to 1,
            "createdAt" to "2026-11-09T20:10:37",
            "resultName" to "番茄炒蛋",
            "model" to "fixture-model",
            "endpoint" to "https://recognition.example.test/v1/chat/completions",
            "thinkingMode" to "disabled",
            "reasoningEffort" to "",
            "tokensIn" to 2400,
            "cachedTokens" to 1800,
            "tokensOut" to 312,
            "reasoningTokens" to 48,
            "durationMs" to 1250,
            "imageBytes" to 1536,
            "imageMime" to "image/jpeg",
            "finishReason" to "stop",
            "price" to json("supported" to false, "note" to "暂不计价")
        )
        ui.setContent {
            ReferenceTheme {
                Column(
                    Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionDetailContent(log, 42L)
                }
            }
        }
        val labels = listOf("输入", "其中命中缓存", "其中未命中", "输出", "其中思考", "合计")
        val values = listOf("2,400", "1,800", "600", "312", "48", "2,712")
        val labelBounds = labels.map { ui.onNodeWithText(it).assertExists().getUnclippedBoundsInRoot() }
        val valueBounds = values.map { ui.onNodeWithText(it).assertExists().getUnclippedBoundsInRoot() }

        for (i in 0 until labels.lastIndex) {
            assertCenterStep("${labels[i]}->${labels[i + 1]}", labelBounds[i], labelBounds[i + 1])
            assertCenterStep("${values[i]}->${values[i + 1]}", valueBounds[i], valueBounds[i + 1])
            Assert.assertTrue(
                "right aligned ${values[i]} (${valueBounds[i].right}) vs ${values[i + 1]} (${valueBounds[i + 1].right})",
                abs((valueBounds[i].right - valueBounds[i + 1].right).value) <= 2f
            )
        }
    }

    @Test fun statsTotalsSpacingAndRowDensityMatchReference() {
        val stats = json(
            "from" to "2026-11-09",
            "to" to "2026-11-10",
            "requests" to 678,
            "successes" to 600,
            "failures" to 78,
            "pricedRequests" to 500,
            "unpricedRequests" to 178,
            "unpricedTokens" to 2345,
            "totalTokens" to 12345,
            "tokensIn" to 10889,
            "cachedTokens" to 6766,
            "tokensOut" to 1456,
            "reasoningTokens" to 321,
            "cacheHitRate" to 0.621,
            "cost" to 0.0156,
            "peakCost" to 0.01,
            "offPeakCost" to 0.0056,
            "avgTokens" to 2045.0,
            "avgCost" to 0.0052,
            "avgDurationMs" to 1350.0,
            "daily" to listOf(
                json("date" to "2026-11-09", "requests" to 300, "tokens" to 5000, "cost" to 0.007),
                json("date" to "2026-11-10", "requests" to 378, "tokens" to 7345, "cost" to 0.0086)
            ),
            "byModel" to emptyList<Any>(),
            "byKind" to emptyList<Any>()
        )
        ui.setContent {
            ReferenceTheme {
                Column(
                    Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionStatsContent(stats, "all", "cost") {}
                }
            }
        }
        val peakLine = ui.onNodeWithText("高峰 ¥0.0100 · 空闲 ¥0.0056").assertExists().getUnclippedBoundsInRoot()
        val totalTokens = ui.onNodeWithText("12,345").assertExists().getUnclippedBoundsInRoot()
        val requests = ui.onNodeWithText("678").assertExists().getUnclippedBoundsInRoot()
        Assert.assertTrue(
            "totals top gap (${totalTokens.top - peakLine.bottom}) should provide clear breathing room",
            totalTokens.top - peakLine.bottom >= 10.dp
        )
        assertNoOverlap("totalTokens", totalTokens, "requests", requests)

        assertWeight("次 · 成功 600 · 失败 78", FontWeight.Bold)
        assertWeight("另有 178 次（2,345 token）无法按 DeepSeek 价目表估算，未计价。", FontWeight.Bold)
        val breakdownLabels = listOf("输入 · 未命中缓存", "输入 · 缓存命中", "输出", "其中思考", "缓存命中率")
        val breakdownValues = listOf("4,123", "6,766", "1,456", "321", "62.1%")
        val breakdownLabelBounds = breakdownLabels.map { ui.onNodeWithText(it).assertExists().getUnclippedBoundsInRoot() }
        val breakdownValueBounds = breakdownValues.map { ui.onNodeWithText(it).assertExists().getUnclippedBoundsInRoot() }
        for (i in 0 until breakdownLabels.lastIndex) {
            assertCenterStep("${breakdownLabels[i]}->${breakdownLabels[i + 1]}", breakdownLabelBounds[i], breakdownLabelBounds[i + 1])
            assertCenterStep("${breakdownValues[i]}->${breakdownValues[i + 1]}", breakdownValueBounds[i], breakdownValueBounds[i + 1])
            Assert.assertTrue(
                "right aligned ${breakdownValues[i]} vs ${breakdownValues[i + 1]}",
                abs((breakdownValueBounds[i].right - breakdownValueBounds[i + 1].right).value) <= 2f
            )
        }

        val avgValues = listOf("2,045", "¥0.0052", "1.4 秒")
        val avgValueBounds = avgValues.map { ui.onNodeWithText(it).assertExists().getUnclippedBoundsInRoot() }
        for (i in 0 until avgValues.lastIndex) {
            assertCenterStep("${avgValues[i]}->${avgValues[i + 1]}", avgValueBounds[i], avgValueBounds[i + 1])
            Assert.assertTrue(
                "right aligned ${avgValues[i]} vs ${avgValues[i + 1]}",
                abs((avgValueBounds[i].right - avgValueBounds[i + 1].right).value) <= 2f
            )
        }
    }

    @Test fun detailNarrowLargeFontLongValuesDoNotClip() {
        val detail = json(
            "id" to 99L,
            "kind" to "meal",
            "success" to true,
            "round" to 1,
            "createdAt" to "2026-11-30T23:59:59",
            "resultName" to "非常长的合成食物识别结果名称用于检查窄屏大字换行",
            "model" to "very-long-multimodal-recognition-model-name-2026-preview-v3",
            "endpoint" to "https://api.example.com/very/long/recognition/endpoint/path",
            "thinkingMode" to "auto",
            "tokensIn" to 12345678,
            "cachedTokens" to 2345678,
            "tokensOut" to 3456789,
            "reasoningTokens" to 456789,
            "durationMs" to 12345,
            "imageBytes" to 2048000,
            "imageMime" to "image/jpeg",
            "finishReason" to "length",
            "upstreamId" to "req-very-long-identifier-0123456789-abcdef",
            "price" to json("supported" to false, "note" to "暂不支持该模型计价")
        )
        val containerWidth = 300.dp
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                FitTheme {
                    Column(
                        Modifier.width(containerWidth).verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RecognitionDetailContent(detail, 99L)
                    }
                }
            }
        }

        val detailPairs = listOf(
            "输入" to "12,345,678",
            "其中命中缓存" to "2,345,678",
            "其中未命中" to "10,000,000",
            "输出" to "3,456,789",
            "其中思考" to "456,789",
            "合计" to "15,802,467"
        )
        detailPairs.forEach { (key, value) ->
            val keyBounds = ui.onNodeWithText(key).assertExists().getUnclippedBoundsInRoot()
            val valueBounds = ui.onNodeWithText(value).assertExists().getUnclippedBoundsInRoot()
            assertInsideWidth(key, keyBounds, containerWidth)
            assertInsideWidth(value, valueBounds, containerWidth)
            assertNoOverlap(key, keyBounds, value, valueBounds)
        }
        assertInsideWidth("unpricedNote", ui.onNodeWithText("暂不支持该模型计价").assertExists().getUnclippedBoundsInRoot(), containerWidth)
    }

    @Test fun statsNarrowLargeFontLongValuesDoNotClip() {
        val stats = json(
            "from" to "2026-11-01",
            "to" to "2026-11-30",
            "requests" to 12345,
            "successes" to 12000,
            "failures" to 345,
            "pricedRequests" to 12000,
            "unpricedRequests" to 345,
            "unpricedTokens" to 987654,
            "totalTokens" to 987654321,
            "tokensIn" to 800000000,
            "cachedTokens" to 300000000,
            "tokensOut" to 187654321,
            "reasoningTokens" to 12345678,
            "cacheHitRate" to 0.375,
            "cost" to 123456.78,
            "peakCost" to 100000.0,
            "offPeakCost" to 23456.78,
            "avgTokens" to 80004.0,
            "avgCost" to 10.1234,
            "avgDurationMs" to 12345.0,
            "daily" to emptyList<Any>(),
            "byModel" to emptyList<Any>(),
            "byKind" to emptyList<Any>()
        )
        val containerWidth = 300.dp
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                FitTheme {
                    Column(
                        Modifier.width(containerWidth).verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RecognitionStatsContent(stats, "month", "cost") {}
                    }
                }
            }
        }

        val totalTokens = ui.onNodeWithText("987,654,321").assertExists().getUnclippedBoundsInRoot()
        val requests = ui.onNodeWithText("12,345").assertExists().getUnclippedBoundsInRoot()
        val cost = ui.onNodeWithText("¥123,456.78").assertExists().getUnclippedBoundsInRoot()
        assertInsideWidth("totalTokens", totalTokens, containerWidth)
        assertInsideWidth("requests", requests, containerWidth)
        assertInsideWidth("cost", cost, containerWidth)
        assertNoOverlap("totalTokens", totalTokens, "requests", requests)

        val statsPairs = listOf(
            "输入 · 未命中缓存" to "500,000,000",
            "输入 · 缓存命中" to "300,000,000",
            "输出" to "187,654,321",
            "其中思考" to "12,345,678",
            "缓存命中率" to "37.5%",
            "耗时" to "12.3 秒"
        )
        statsPairs.forEach { (key, value) ->
            val keyBounds = ui.onNodeWithText(key).assertExists().getUnclippedBoundsInRoot()
            val valueBounds = ui.onNodeWithText(value).assertExists().getUnclippedBoundsInRoot()
            assertInsideWidth(key, keyBounds, containerWidth)
            assertInsideWidth(value, valueBounds, containerWidth)
            assertNoOverlap(key, keyBounds, value, valueBounds)
        }
        listOf("80,004", "¥10.12").forEach { value ->
            assertInsideWidth(value, ui.onNodeWithText(value).assertExists().getUnclippedBoundsInRoot(), containerWidth)
        }
    }
}
