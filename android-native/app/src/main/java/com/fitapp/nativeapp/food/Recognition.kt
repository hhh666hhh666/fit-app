package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer

private fun kindLabel(kind: String) = when (kind) {
    "label" -> "营养成分表"
    "meal" -> "记一餐"
    else -> "其他"
}

private fun Obj.costLabel(field: String) = if (isNull(field)) "未计价" else "¥" + amount(field, 6)

@Composable
internal fun RecognitionHistory(app: FitApp) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Page(app, "识别记录", restoreList = true, actions = { Chip("用量统计") { app.go("recognition-log/stats") } }) {
        NutritionLoad(app, "usage", request = { app.get("/food-recognition/usage") as Obj }) { u ->
            Glass {
                Label("累计用量 · 含调用失败", color = Muted)
                Num("${u.str("totalTokens")} token")
                Label("共 ${u.str("totalRequests")} 次请求", size = 13)
            }
        }
        NutritionLoad(app, page, request = {
            (app.get("/food-recognition/logs?offset=${page * 30}&limit=30") as Arr).objects()
        }) { rows ->
            if (rows.isEmpty()) Glass { Label("暂无更多记录") }
            else Glass {
                rows.forEachIndexed { i, row ->
                    if (i > 0) FoodRule()
                    val success = row.optBoolean("success")
                    Column(Modifier.fillMaxWidth().clickable {
                        app.go("recognition-log/detail", row.getLong("id"))
                    }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Line {
                            Label(row.str("resultName").ifBlank { kindLabel(row.str("kind")) },
                                Modifier.weight(1f), bold = true)
                            Label(if (success) "成功" else "失败", color = if (success) Teal else Danger)
                        }
                        Label("${row.str("createdAt").replace('T',' ')} · 第 ${row.optInt("round", 1)} 轮", size = 13, color = Muted)
                        Label("${row.str("model")} · ${row.optLong("tokensIn") + row.optLong("tokensOut")} token · ${row.optLong("durationMs")} ms", size = 13)
                        if (!success) Label(row.str("errorMessage", "打开查看详情"), size = 13, color = Danger)
                    }
                }
            }
            if (page > 0 || rows.size == 30) Line {
                if (page > 0) Chip("上一页") { page-- }
                Label("第 ${page + 1} 页", Modifier.weight(1f))
                if (rows.size == 30) Chip("下一页") { page++ }
            }
        }
    }
}

@Composable
internal fun RecognitionDetail(app: FitApp, id: Long) {
    Page(app, "识别详情") {
        NutritionLoad(app, id, request = { app.get("/food-recognition/logs/$id") as Obj }) { log ->
            Glass {
                Label(log.str("resultName").ifBlank { kindLabel(log.str("kind")) }, size = 20, bold = true)
                Label(if (log.optBoolean("success")) "识别成功" else log.str("errorMessage", "识别失败"),
                    color = if (log.optBoolean("success")) Teal else Danger)
                val fields = mapOf(
                    "createdAt" to "调用时间", "round" to "轮次", "note" to "提示词或回复",
                    "model" to "模型", "endpoint" to "入口", "thinkingMode" to "思考模式",
                    "reasoningEffort" to "思考强度", "durationMs" to "耗时（ms）",
                    "imageBytes" to "图片（字节）", "imageMime" to "图片格式",
                    "tokensIn" to "输入", "cachedTokens" to "缓存命中",
                    "tokensOut" to "输出", "reasoningTokens" to "思考",
                    "finishReason" to "结束原因", "upstreamId" to "请求编号"
                )
                fields.forEach { (field, label) ->
                    if (log.str(field).isNotBlank()) Line {
                        Label(label, Modifier.width(100.dp), color = Muted, size = 13)
                        Label(if (field == "createdAt") log.str(field).replace('T', ' ') else log.str(field), Modifier.weight(1f), size = 14)
                    }
                }
            }
            Glass {
                val price = log.obj("price")
                Label("费用估算", bold = true)
                if (price.optBoolean("supported")) {
                    Num(price.costLabel("total"))
                    Label(price.str("callTime") + if (price.optBoolean("peak")) "  高峰" else "  空闲")
                    price.arr("items").objects().forEach { item ->
                        Label("${item.str("label")} · ${item.str("tokens")} token × ${item.str("unitPrice")} 元/百万 = ${item.costLabel("cost")}", size = 13)
                    }
                    Label(listOf("modelLabel","periodReason","source").map { price.str(it) }
                        .filter(String::isNotBlank).joinToString(" · "), size = 12, color = Muted)
                    if (!price.optBoolean("holidayCovered", true)) Label("假日表未覆盖，当年只按周末判断", color = Muted)
                } else Label(price.str("note", "仅支持部分 DeepSeek 模型"))
            }
            mapOf("rawOutput" to "模型原文", "requestJson" to "请求内容", "responseJson" to "完整响应")
                .forEach { (key, title) ->
                    val raw = log.str(key)
                    if (raw.isNotBlank()) {
                        var shown by rememberSaveable(key) { mutableStateOf(false) }
                        Glass {
                            Chip(title, shown) { shown = !shown }
                            if (shown) SelectionContainer { Label(raw, size = 13) }
                        }
                    }
                }
        }
    }
}

// Daily totals include priced calls only. A mixed range has no per-day pricing counts.
internal fun Obj.dailyRecognitionCost(day: Obj): Float {
    val priced = optLong("pricedRequests")
    val calls = day.optLong("requests", -1)
    val cost = day.optDouble("cost", Double.NaN)
    if (priced <= 0 || calls < 0 || !cost.isFinite() || cost < 0) return Float.NaN
    if (cost == 0.0 && calls > 0 && priced != optLong("requests")) return Float.NaN
    return cost.toFloat()
}

@Composable
internal fun RecognitionStats(app: FitApp) {
    var range by rememberSaveable { mutableStateOf("all") }
    var metric by rememberSaveable { mutableStateOf("tokens") }
    Page(app,"用量统计") {
        Line {
            mapOf("all" to "全部","month" to "本月","week" to "近 7 天").forEach { (value, label) ->
                Chip(label, value == range, Modifier.weight(1f)) { range = value }
            }
        }
        NutritionLoad(app,range,request = { app.get("/food-recognition/stats?range=$range") as Obj }) { stats ->
            if (stats.optInt("requests") == 0) {
                Glass { Label("这段时间暂无识别记录") }
                return@NutritionLoad
            }
            val priced = stats.optInt("pricedRequests") > 0
            Glass {
                Label("${stats.str("from")} 至 ${stats.str("to")} · 北京时间", size = 13, color = Muted)
                Label(if (priced && stats.optLong("unpricedRequests") > 0) "费用估算 · 仅含已计价请求"
                    else "费用估算 · 仅 DeepSeek", bold = true)
                Num(if (priced) stats.costLabel("cost") else "未计价", size = 32)
                if (priced) Label("高峰 ${stats.costLabel("peakCost")} · 空闲 ${stats.costLabel("offPeakCost")}")
                if (stats.optInt("unpricedRequests") > 0)
                    Label("${stats.str("unpricedRequests")} 次（${stats.str("unpricedTokens")} token）未计价", color = Muted)
                if (stats.arr("uncoveredHolidayYears").length() > 0)
                    Label("以下年份只按周末判断假日：${stats.arr("uncoveredHolidayYears").texts().joinToString()}", size = 13)
            }
            Glass {
                Label("Token 用量", bold = true)
                Num("${stats.str("totalTokens")} token")
                Label("请求 ${stats.str("requests")} 次 · 成功 ${stats.str("successes")} · 失败 ${stats.str("failures")}")
            }
            Glass {
                Label("用量构成", bold = true)
                Label("输入 ${stats.str("tokensIn")} · 命中缓存 ${stats.str("cachedTokens")}")
                if (!stats.isNull("cacheHitRate")) Label("命中率 ${(stats.getDouble("cacheHitRate") * 100).foodNumber(1)}%")
                Label("输出 ${stats.str("tokensOut")} · 思考 ${stats.str("reasoningTokens")}")
                Label("平均 ${stats.amount("avgTokens")} token · ${stats.amount("avgDurationMs")} ms · ${stats.costLabel("avgCost")}", size = 13)
            }
            val days = stats.arr("daily").objects()
            if (days.isNotEmpty()) Glass {
                Line {
                    mapOf("tokens" to "Token","requests" to "次数","cost" to "费用").forEach { (key,title) ->
                        Chip(title, metric == key) { metric = key }
                    }
                }
                val costs = metric == "cost"
                if (costs && !priced) {
                    Label("这段时间的请求均未计价", color = Muted)
                } else {
                    if (costs && stats.optLong("unpricedRequests") > 0) {
                        Label("仅统计已计价金额，无法确定的日期显示为 —", size = 13, color = Muted)
                    }
                    val values = days.map {
                        if (costs) stats.dailyRecognitionCost(it) else it.optDouble(metric, Double.NaN).toFloat()
                    }
                    key(range, metric) {
                        Trend(values, Modifier.fillMaxWidth().height(170.dp),
                            labels = days.map { it.str("date") }, unit = when (metric) {
                                "tokens" -> " token"
                                "cost" -> " 元"
                                else -> " 次"
                            })
                    }
                }
            }
            mapOf("byModel" to "按模型", "byKind" to "按入口").forEach { (key,title) ->
                Glass {
                    Label(title, bold = true)
                    stats.arr(key).objects().forEach { group ->
                        Line {
                            Label(if (key == "byKind") kindLabel(group.str("key")) else group.str("key", "其他"),
                                Modifier.weight(1f))
                            Num(if (group.optInt("requests") > group.optInt("unpricedRequests")) group.costLabel("cost") else "未计价", size = 16)
                        }
                        Label("${group.str("requests")} 次 · ${group.str("tokens")} token · ${group.str("unpricedRequests")} 次未计价", color = Muted, size = 13)
                    }
                }
            }
        }
    }
}
