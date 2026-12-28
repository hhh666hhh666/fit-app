package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class RecognitionLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun historySummaryNoteSingleRowsAndFooterCount() {
        var openedStats = 0
        var openedLog = -1L
        val stats = json(
            "requests" to 12,
            "totalTokens" to 24500,
            "pricedRequests" to 10,
            "unpricedRequests" to 2,
            "cost" to 0.0123
        )
        val rows = listOf(
            json(
                "id" to 101L,
                "success" to true,
                "round" to 1,
                "createdAt" to "2026-11-09T20:10:37",
                "durationMs" to 1520,
                "tokensIn" to 2400,
                "tokensOut" to 312,
                "cachedTokens" to 1800,
                "model" to "qwen3-vl-8b-instruct",
                "resultName" to "牛奶面包",
                "errorMessage" to ""
            ),
            json(
                "id" to 202L,
                "success" to false,
                "round" to 2,
                "createdAt" to "2026-11-10T08:05:12",
                "durationMs" to 420,
                "tokensIn" to 800,
                "tokensOut" to 0,
                "cachedTokens" to 0,
                "model" to "deepseek-chat",
                "errorMessage" to "请求超时"
            )
        )
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionSummaryCard(stats) { openedStats++ }
                    RecognitionLogList(rows, finished = true) { openedLog = it }
                }
            }
        }
        ui.onNodeWithText("用量统计 · 全部").assertIsDisplayed().performClick()
        ui.onNodeWithText("估算 ¥0.0123 · 24,500 token · 12 次").assertIsDisplayed()
        ui.onNodeWithText("仅含已计价请求，另有 2 次未计价").assertIsDisplayed()
        ui.onNodeWithText("11月9日 20:10").assertIsDisplayed()
        ui.onNodeWithText("1.5s").assertIsDisplayed()
        ui.onNodeWithText("入 2,400 · 出 312 · 缓存 1,800").assertIsDisplayed()
        ui.onNodeWithText("vl-8b-instruct").assertIsDisplayed()
        ui.onNodeWithText("牛奶面包").assertDoesNotExist()
        ui.onNodeWithText("请求超时").assertDoesNotExist()
        ui.onNodeWithText("失败").assertIsDisplayed()
        ui.onNodeWithText("第 2 轮").assertIsDisplayed()
        ui.onNodeWithText("420ms").assertIsDisplayed()
        ui.onNodeWithText("入 800 · 出 0").assertIsDisplayed()
        ui.onNodeWithText("deepseek-chat").assertIsDisplayed().performClick()
        ui.onNodeWithText("共 2 条").assertIsDisplayed()
        ui.runOnIdle {
            Assert.assertEquals(1, openedStats)
            Assert.assertEquals(202L, openedLog)
        }
    }

    @Test fun historyUnpricedSummaryEmptyStateAndPagedFooter() {
        val unpricedStats = json(
            "requests" to 5,
            "totalTokens" to 9000,
            "pricedRequests" to 0,
            "unpricedRequests" to 5,
            "cost" to 0.0
        )
        var rows by mutableStateOf(emptyList<Obj>())
        var finished by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    RecognitionSummaryCard(unpricedStats) {}
                    RecognitionLogList(rows, finished) {}
                }
            }
        }
        ui.onNodeWithText("估算 未计价 · 9,000 token · 5 次").assertIsDisplayed()
        ui.onNodeWithText("还没有识别记录").assertIsDisplayed()
        ui.onNodeWithText("去食物库点「拍照识别」，识别一次这里就有一条。").assertIsDisplayed()
        ui.runOnIdle {
            rows = List(30) { i ->
                json("id" to (i + 1L), "success" to true, "createdAt" to "2026-11-09T10:00:00",
                    "durationMs" to 300, "tokensIn" to 100, "tokensOut" to 20, "model" to "m$i")
            }
        }
        ui.onNodeWithText("m29").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("共 30 条").assertDoesNotExist()
        ui.onNodeWithText("第 1 页 · 本页 30 条").assertDoesNotExist()
        ui.runOnIdle {
            rows += List(3) { i -> json("id" to (i + 31L), "success" to true, "model" to "m${i + 30}") }
            finished = true
        }
        ui.onNodeWithText("共 33 条").performScrollTo().assertIsDisplayed()
    }

    @Test fun detailSuccessOrdersFirstCardAndRightAlignsValues() {
        val copied = mutableListOf<Pair<String, String>>()
        val log = json(
            "id" to 42L,
            "kind" to "meal",
            "success" to true,
            "round" to 2,
            "note" to "多加一勺油",
            "createdAt" to "2026-11-09T20:10:37",
            "resultName" to "番茄炒蛋",
            "model" to "deepseek-chat",
            "endpoint" to "https://api.deepseek.com/v1/chat/completions?secret=omit#frag",
            "thinkingMode" to "disabled",
            "reasoningEffort" to "",
            "tokensIn" to 2400,
            "cachedTokens" to 1800,
            "tokensOut" to 312,
            "reasoningTokens" to null,
            "durationMs" to 1250,
            "imageBytes" to 1536,
            "imageMime" to "image/jpeg",
            "finishReason" to "stop",
            "upstreamId" to "req-abc-123",
            "rawOutput" to "```json\n{\"ok\":true}\n```",
            "requestJson" to "{\"messages\":[]}",
            "responseJson" to "HTTP 200\n{\"id\":\"req-abc-123\"}",
            "price" to json(
                "supported" to true,
                "peak" to false,
                "total" to 0.0064,
                "callTime" to "2026-11-09T20:10:37",
                "periodReason" to "非工作日空闲时段",
                "modelLabel" to "DeepSeek V3",
                "source" to "官方价目",
                "holidayCovered" to false,
                "items" to listOf(
                    json("label" to "输入命中缓存", "tokens" to 1800, "unitPrice" to "0.5", "cost" to 0.00004)
                )
            )
        )
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionDetailContent(log, 42L) { text, what -> copied.add(what to text) }
                }
            }
        }
        val badge = ui.onNodeWithText("成功").assertIsDisplayed().getUnclippedBoundsInRoot()
        val time = ui.onNodeWithText("2026-11-09 20:10:37").assertIsDisplayed().getUnclippedBoundsInRoot()
        val name = ui.onNodeWithText("番茄炒蛋").assertIsDisplayed().getUnclippedBoundsInRoot()
        val entry = ui.onNodeWithText("记一餐 AI 识别").assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("badge above name", badge.bottom <= name.top)
        Assert.assertTrue("time above name", time.bottom <= name.top)
        Assert.assertTrue("name above entry", name.bottom <= entry.top)

        ui.onNodeWithText("https://api.deepseek.com/v1/chat/completions").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("secret=omit", substring = true).assertDoesNotExist()
        ui.onNodeWithText("关").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("没传").performScrollTo().assertIsDisplayed()

        val rightModel = ui.onNodeWithText("api.deepseek.com").performScrollTo().getUnclippedBoundsInRoot().right
        val rightTokens = ui.onNodeWithText("2,400").performScrollTo().getUnclippedBoundsInRoot().right
        val rightHit = ui.onNodeWithText("1,800").performScrollTo().getUnclippedBoundsInRoot().right
        Assert.assertTrue("right aligned $rightModel vs $rightTokens", abs((rightModel - rightTokens).value) <= 2f)
        Assert.assertTrue("right aligned $rightTokens vs $rightHit", abs((rightTokens - rightHit).value) <= 2f)

        ui.onNodeWithText("¥0.0064").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("<¥0.0001").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("空闲价（半价）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("这一年的放假安排还没录入", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("1.25 秒（1,250 ms）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("1.5 KB（1,536 字节）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("正常结束（stop）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("req-abc-123").performScrollTo().performClick()

        // Raw output expanded and pretty-printed; request/response collapsed until toggled
        ui.onNodeWithText("\"ok\": true", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("\"messages\"", substring = true).assertDoesNotExist()
        ui.onAllNodesWithText("展开")[0].performScrollTo().performClick()
        ui.onNodeWithText("\"messages\"", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("记录编号 #42").performScrollTo().assertIsDisplayed()
        ui.runOnIdle {
            Assert.assertEquals(listOf("请求 ID" to "req-abc-123"), copied)
        }
    }

    @Test fun detailFailureLegacyKeepsDefaultsAndTokenContract() {
        val log = json(
            "id" to 7L,
            "success" to false,
            "createdAt" to "2026-11-01T09:00:00",
            "model" to "legacy-model",
            "tokensIn" to 100,
            "tokensOut" to 20,
            "price" to json("supported" to false, "note" to "非 DeepSeek 模型暂不估算")
        )
        Assert.assertEquals(
            listOf(
                "输入" to "100",
                "其中命中缓存" to "未记录",
                "其中未命中" to "未记录",
                "输出" to "20",
                "其中思考" to "未记录",
                "合计" to "120"
            ),
            log.recognitionTokens()
        )
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(360.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionDetailContent(log, 7L)
                }
            }
        }
        val fail = ui.onNodeWithText("失败").assertIsDisplayed().getUnclippedBoundsInRoot()
        val reason = ui.onNodeWithText("（旧记录没存失败原因）").assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue(fail.bottom <= reason.top)
        ui.onNodeWithText("这是 11 月 9 日更新前的记录", substring = true).assertIsDisplayed()
        ui.onNodeWithText("非 DeepSeek 模型暂不估算").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("旧记录没存原文。").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("这条记录没存请求", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("这条记录没存响应", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun statsHeroBreakdownGroupsAndMixedDailyCostContract() {
        val mixedDay = json("date" to "2026-11-09", "requests" to 2, "tokens" to 3000, "cost" to 0.0)
        val pricedDay = json("date" to "2026-11-10", "requests" to 3, "tokens" to 9000, "cost" to 0.0156)
        val stats = json(
            "from" to "2026-11-09",
            "to" to "2026-11-10",
            "requests" to 5,
            "successes" to 4,
            "failures" to 1,
            "pricedRequests" to 3,
            "unpricedRequests" to 2,
            "unpricedTokens" to 4000,
            "totalTokens" to 12000,
            "tokensIn" to 10000,
            "cachedTokens" to 6000,
            "tokensOut" to 2000,
            "reasoningTokens" to 500,
            "cacheHitRate" to 0.6,
            "cost" to 0.0156,
            "peakCost" to 0.01,
            "offPeakCost" to 0.0056,
            "avgTokens" to 2400.0,
            "avgCost" to 0.0052,
            "avgDurationMs" to 1350.0,
            "uncoveredHolidayYears" to listOf(2027),
            "daily" to listOf(mixedDay, pricedDay),
            "byModel" to listOf(
                json("key" to "deepseek-chat", "requests" to 4, "tokens" to 12000, "cost" to 0.0156, "unpricedRequests" to 1),
                json("key" to "other-vl", "requests" to 1, "tokens" to 800, "cost" to 0.0, "unpricedRequests" to 1)
            ),
            "byKind" to listOf(
                json("key" to "label", "requests" to 4, "tokens" to 10000, "cost" to 0.0156, "unpricedRequests" to 1),
                json("key" to null, "requests" to 1, "tokens" to 2000, "cost" to 0.0, "unpricedRequests" to 1)
            )
        )
        Assert.assertTrue(stats.dailyRecognitionCost(mixedDay).isNaN())
        Assert.assertEquals(0.0156f, stats.dailyRecognitionCost(pricedDay), 0.00001f)

        var metric by mutableStateOf("cost")
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(390.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionStatsContent(stats, "all", metric) { metric = it }
                }
            }
        }
        ui.onNodeWithText("估算金额 · 仅含已计价请求").assertIsDisplayed()
        ui.onAllNodesWithText("¥0.0156").assertCountEquals(3).onFirst().assertIsDisplayed()
        ui.onNodeWithText("高峰 ¥0.0100 · 空闲 ¥0.0056").assertIsDisplayed()
        ui.onNodeWithText("12,000").assertIsDisplayed()
        ui.onNodeWithText("总 token").assertIsDisplayed()
        ui.onNodeWithText("次 · 成功 4 · 失败 1").assertIsDisplayed()
        ui.onNodeWithText("另有 2 次（4,000 token）无法按 DeepSeek 价目表估算，未计价。").assertIsDisplayed()

        val r1 = ui.onNodeWithText("4,000").performScrollTo().getUnclippedBoundsInRoot().right
        val r2 = ui.onNodeWithText("60.0%").performScrollTo().getUnclippedBoundsInRoot().right
        // token 按全部 5 次求平均，金额只按已计价的 3 次求平均。
        ui.onNodeWithText("2,400").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("¥0.0052").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("¥0.0031").assertDoesNotExist()
        val r3 = ui.onNodeWithText("1.4 秒").performScrollTo().getUnclippedBoundsInRoot().right
        Assert.assertTrue("aligned $r1 vs $r2", abs((r1 - r2).value) <= 2f)
        Assert.assertTrue("aligned $r2 vs $r3", abs((r2 - r3).value) <= 2f)

        ui.onNodeWithText("仅统计已计价金额，无法确定的日期显示为 —").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("4 次 · 1.2 万 token · 其中 1 次未计价").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("营养成分表入库").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("未记录入口（老记录）").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("2027 年的放假安排还没录入", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun statsAllUnpricedAndSingleDayAvoidZeroYuanChart() {
        val stats = json(
            "from" to "2026-11-10",
            "to" to "2026-11-10",
            "requests" to 2,
            "successes" to 2,
            "failures" to 0,
            "pricedRequests" to 0,
            "unpricedRequests" to 2,
            "unpricedTokens" to 1500,
            "totalTokens" to 1500,
            "tokensIn" to 1000,
            "cachedTokens" to 0,
            "tokensOut" to 500,
            "reasoningTokens" to 0,
            "cost" to 0.0,
            "avgTokens" to 750.0,
            "avgCost" to null,
            "avgDurationMs" to 800.0,
            "daily" to listOf(json("date" to "2026-11-10", "requests" to 2, "tokens" to 1500, "cost" to 0.0)),
            "byModel" to emptyList<Any>(),
            "byKind" to emptyList<Any>()
        )
        var metric by mutableStateOf("cost")
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(360.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RecognitionStatsContent(stats, "all", metric) { metric = it }
                }
            }
        }
        ui.onNodeWithText("¥0.00").assertDoesNotExist()
        ui.onNodeWithText("0 元").assertDoesNotExist()
        ui.onNodeWithText("另有 2 次（1,500 token）无法按 DeepSeek 价目表估算，未计价。").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("750").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("未计价").assertCountEquals(2).onLast().performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("800 ms").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("这段时间的请求均未计价").performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("token") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("只有一天的数据，画不出趋势。").performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowScreenLargeFontHandlesLongValuesWithoutClipping() {
        val longModel = "very-long-multimodal-recognition-model-name-2026-preview-v3"
        val stats = json(
            "from" to "2026-11-01",
            "to" to "2026-11-30",
            "requests" to 1234,
            "successes" to 1200,
            "failures" to 34,
            "pricedRequests" to 1000,
            "unpricedRequests" to 234,
            "unpricedTokens" to 123456,
            "totalTokens" to 12345678,
            "tokensIn" to 10000000,
            "cachedTokens" to 5000000,
            "tokensOut" to 2345678,
            "reasoningTokens" to 123456,
            "cacheHitRate" to 0.5,
            "cost" to 1234.56,
            "peakCost" to 1000.0,
            "offPeakCost" to 234.56,
            "avgTokens" to 10005.0,
            "avgCost" to 1.2345,
            "avgDurationMs" to 2345.0,
            "daily" to listOf(
                json("date" to "2026-11-01", "requests" to 1, "tokens" to 100, "cost" to 0.1),
                json("date" to "2026-11-02", "requests" to 2, "tokens" to 200, "cost" to 0.2)
            ),
            "byModel" to listOf(
                json("key" to longModel, "requests" to 1234, "tokens" to 12345678, "cost" to 1234.56, "unpricedRequests" to 0)
            ),
            "byKind" to listOf(
                json("key" to "meal", "requests" to 1234, "tokens" to 12345678, "cost" to 1234.56, "unpricedRequests" to 0)
            )
        )
        val rows = listOf(
            json(
                "id" to 1L,
                "success" to false,
                "round" to 3,
                "createdAt" to "2026-11-30T23:59:59",
                "durationMs" to 12345,
                "tokensIn" to 999999,
                "tokensOut" to 123456,
                "cachedTokens" to 654321,
                "model" to longModel
            )
        )
        val detail = json(
            "id" to 99L,
            "kind" to "meal",
            "success" to true,
            "createdAt" to "2026-11-30T23:59:59",
            "resultName" to "非常长的合成食物识别结果名称用于检查窄屏大字换行",
            "model" to longModel,
            "endpoint" to "https://api.example.com/very/long/recognition/endpoint/path",
            "thinkingMode" to "auto",
            "tokensIn" to 1234567,
            "cachedTokens" to 234567,
            "tokensOut" to 345678,
            "durationMs" to 12345,
            "imageBytes" to 2048000,
            "imageMime" to "image/jpeg",
            "finishReason" to "length",
            "upstreamId" to "req-very-long-identifier-0123456789-abcdef",
            "price" to json("supported" to false, "note" to "暂不支持该模型计价")
        )
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                FitTheme {
                    Column(
                        Modifier.width(300.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RecognitionSummaryCard(stats) {}
                        RecognitionLogList(rows, finished = true) {}
                        RecognitionDetailContent(detail, 99L)
                        RecognitionStatsContent(stats, "month", "cost") {}
                    }
                }
            }
        }
        val time = ui.onNodeWithText("11月30日 23:59", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        val dur = ui.onNodeWithText("12.3s", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("time and duration must not overlap", time.right <= dur.left)
        ui.onNodeWithText("失败").assertIsDisplayed()
        ui.onNodeWithText("第 3 轮").assertIsDisplayed()
        val detailName = ui.onNodeWithText("非常长的合成食物识别结果名称用于检查窄屏大字换行").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("detail name stays inside 300dp container", detailName.right <= 300.dp)
        ui.onNodeWithText("不传，按服务商默认").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("¥1,234.56").onFirst().performScrollTo().assertIsDisplayed()
        val groupName = ui.onAllNodesWithText(longModel).onLast().performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("group name stays inside 300dp container", groupName.right <= 300.dp)
    }
}
