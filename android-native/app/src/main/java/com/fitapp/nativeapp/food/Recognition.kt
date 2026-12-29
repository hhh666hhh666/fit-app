package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.SocketTimeoutException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private const val LogPageSize = 30

private fun formatThousands(n: Long): String = "%,d".format(Locale.US, n)

private fun Obj.optWholeLong(key: String): Long? {
    if (isNull(key)) return null
    return when (val v = opt(key)) {
        is Long -> v
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Byte -> v.toLong()
        is java.math.BigInteger -> runCatching { v.toString().toLong() }.getOrNull()
        is Number -> {
            val d = v.toDouble()
            if (d.isFinite() && d % 1.0 == 0.0 && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) d.toLong() else null
        }
        is String -> v.trim().toLongOrNull()
        else -> null
    }
}

private fun Obj.recognitionCount(key: String, fallback: String = "未记录"): String =
    optWholeLong(key)?.let(::formatThousands) ?: str(key, fallback).ifBlank { fallback }

private fun formatTokenText(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return "未记录"
    return clean.toLongOrNull()?.let(::formatThousands) ?: clean
}

private fun formatYuan(value: Double): String {
    if (!value.isFinite()) return "未计价"
    if (value == 0.0) return "¥0.00"
    val sign = if (value < 0) "-" else ""
    val magnitude = abs(value)
    if (magnitude < 0.0001) return "$sign<¥0.0001"
    val four = BigDecimal.valueOf(magnitude).setScale(4, RoundingMode.HALF_UP)
    if (four.compareTo(BigDecimal.ONE) < 0) return "$sign¥${four.toPlainString()}"
    val two = BigDecimal.valueOf(magnitude).setScale(2, RoundingMode.HALF_UP).toPlainString()
    val parts = two.split('.')
    val whole = parts[0].toLongOrNull()?.let(::formatThousands) ?: parts[0]
    return "$sign¥$whole.${parts.getOrElse(1) { "00" }}"
}

private fun Obj.costLabel(field: String): String {
    if (isNull(field)) return "未计价"
    return formatYuan(optDouble(field, Double.NaN))
}

private fun formatBytes(bytes: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) {
        v /= 1024.0
        i++
    }
    val num = if (i == 0) bytes.toString() else v.foodNumber(1)
    return "$num ${units[i]}"
}

private fun compactTokens(n: Long): String =
    if (n >= 10000) "%.1f 万".format(Locale.ROOT, n / 10000.0) else formatThousands(n)

private fun parseDateTime(raw: String): LocalDateTime? {
    val clean = raw.trim()
    if (clean.isEmpty()) return null
    return runCatching {
        OffsetDateTime.parse(clean).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
    }.recoverCatching {
        localTimestamp(clean.replace(' ', 'T').take(19))
    }.getOrNull()
}

private fun formatDateTimeLabel(raw: String): String {
    val dt = parseDateTime(raw) ?: return raw.replace('T', ' ').take(16).ifBlank { "—" }
    return "${dt.monthValue}月${dt.dayOfMonth}日 ${"%02d:%02d".format(Locale.ROOT, dt.hour, dt.minute)}"
}

private fun formatFullDateTime(raw: String): String {
    val dt = parseDateTime(raw) ?: return raw.replace('T', ' ').take(19).ifBlank { "未记录" }
    return "%04d-%02d-%02d %02d:%02d:%02d".format(
        Locale.ROOT,
        dt.year, dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute, dt.second
    )
}

private fun shortModel(model: String): String =
    model.replace(Regex("^qwen[\\d.]*-"), "")

private fun listDurationText(row: Obj): String {
    val ms = row.optWholeLong("durationMs") ?: return "—"
    return if (ms >= 1000) "%.1fs".format(Locale.ROOT, ms / 1000.0) else "${ms}ms"
}

private fun detailDurationText(log: Obj): String {
    val ms = log.optWholeLong("durationMs") ?: return "未记录"
    return if (ms >= 1000) "%.2f 秒（%s ms）".format(Locale.ROOT, ms / 1000.0, formatThousands(ms))
    else "${formatThousands(ms)} ms"
}

private fun statsDurationText(stats: Obj): String {
    if (stats.isNull("avgDurationMs")) return "—"
    val ms = stats.optDouble("avgDurationMs", Double.NaN)
    if (!ms.isFinite()) return "—"
    return if (ms >= 1000) "%.1f 秒".format(Locale.ROOT, ms / 1000.0) else "${ms.roundToLong()} ms"
}

private fun listTokensText(row: Obj): String {
    val parts = mutableListOf(
        "入 ${row.recognitionCount("tokensIn", "—")}",
        "出 ${row.recognitionCount("tokensOut", "—")}"
    )
    val cached = row.optWholeLong("cachedTokens") ?: 0L
    if (cached > 0L) parts.add("缓存 ${formatThousands(cached)}")
    return parts.joinToString(" · ")
}

private fun detailKindLabel(kind: String): String = when (kind) {
    "label" -> "营养成分表入库（食物库「拍照识别」）"
    "meal" -> "记一餐 AI 识别"
    else -> "未记录"
}

private fun statsKindLabel(kind: String): String = when (kind) {
    "label" -> "营养成分表入库"
    "meal" -> "记一餐 AI 识别"
    else -> "未记录入口（老记录）"
}

private fun finishReasonLabel(raw: String): String {
    if (raw.isBlank()) return "未记录"
    val desc = when (raw) {
        "stop" -> "正常结束"
        "length" -> "输出被截断（到了长度上限）"
        "content_filter" -> "被服务商的内容审核拦下"
        "tool_calls" -> "模型要求调用工具"
        "insufficient_system_resource" -> "服务商资源不足，中途停止"
        else -> return raw
    }
    return "$desc（$raw）"
}

private fun prettyJson(raw: String): String {
    if (raw.isBlank()) return ""
    var head = ""
    var body = raw.trim()
    val status = Regex("^(HTTP \\d{3})\\n([\\s\\S]*)$").matchEntire(body)
    if (status != null) {
        head = status.groupValues[1] + "\n"
        body = status.groupValues[2].trim()
    }
    body = body.replace(Regex("^```[a-zA-Z]*\\s*"), "").replace(Regex("```\\s*$"), "").trim()
    return runCatching {
        val formatted = when {
            body.startsWith('{') -> JSONObject(body).toString(2)
            body.startsWith('[') -> JSONArray(body).toString(2)
            else -> return raw
        }
        head + formatted
    }.getOrDefault(raw)
}

private fun endpointHost(endpoint: String): String {
    if (endpoint.isBlank()) return "未记录"
    return runCatching { Uri.parse(endpoint).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "未记录"
}

internal fun Obj.recognitionTokens(): List<Pair<String, String>> {
    val input = optLong("tokensIn", -1)
    val output = optLong("tokensOut", -1)
    val cached = optLong("cachedTokens", -1)
    return listOf(
        "输入" to str("tokensIn", "未记录"),
        "其中命中缓存" to str("cachedTokens", "未记录"),
        "其中未命中" to if (cached in 0..input) (input - cached).toString() else "未记录",
        "输出" to str("tokensOut", "未记录"),
        "其中思考" to str("reasoningTokens", if (str("kind").isBlank()) "未记录" else "服务商没给"),
        "合计" to if (input >= 0 && output >= 0) (input + output).toString() else "未记录"
    )
}

// Daily totals include priced calls only. A mixed range has no per-day pricing counts unless provided on the day.
internal fun Obj.dailyRecognitionCost(day: Obj): Float {
    val totalPriced = optWholeLong("pricedRequests") ?: 0L
    val totalRequests = optWholeLong("requests") ?: -1L
    val calls = day.optWholeLong("requests") ?: -1L
    if (calls < 0L || totalPriced <= 0L) return Float.NaN
    val dayPriced = day.optWholeLong("pricedRequests")
    val dayUnpriced = day.optWholeLong("unpricedRequests")
    if (dayPriced != null && dayPriced !in 0..calls) return Float.NaN
    if (dayUnpriced != null && dayUnpriced !in 0..calls) return Float.NaN
    if (dayPriced != null && dayUnpriced != null && dayPriced != calls - dayUnpriced) return Float.NaN
    val confirmed = dayPriced ?: dayUnpriced?.let { calls - it }
    val cost = if (day.isNull("cost")) Double.NaN else day.optDouble("cost", Double.NaN)
    if (!cost.isFinite() || cost < 0.0) return Float.NaN
    if (calls > 0L && confirmed == 0L) return Float.NaN
    if (cost == 0.0 && calls > 0L) {
        if (confirmed != null && confirmed != calls) return Float.NaN
        if (confirmed == null && totalPriced != totalRequests) return Float.NaN
    }
    return cost.toFloat().takeIf { it.isFinite() } ?: Float.NaN
}

internal data class RecognitionLoadError(
    val title: String,
    val message: String,
    val retryable: Boolean
)

internal fun classifyRecognitionDetailError(error: Throwable): RecognitionLoadError = when {
    error is ApiError && error.code == 404 -> RecognitionLoadError(
        title = "找不到这条识别记录",
        message = "记录可能已不存在，或不属于当前账号。",
        retryable = false
    )
    error is ApiError && error.code == 403 -> RecognitionLoadError(
        title = "无权查看这条记录",
        message = "当前账号没有查看这条识别记录的权限。",
        retryable = false
    )
    error is ApiError && error.code == 401 -> RecognitionLoadError(
        title = "登录已失效",
        message = "请重新登录后再查看识别记录。",
        retryable = false
    )
    error is ApiError && error.code == 400 -> RecognitionLoadError(
        title = "记录编号无效",
        message = error.message.ifBlank { "无法读取这条识别记录，请返回识别明细重新打开。" },
        retryable = false
    )
    error is ApiError && error.code == 429 -> RecognitionLoadError(
        title = "请求过于频繁",
        message = "请稍后再重试。",
        retryable = true
    )
    error is ApiError && error.code == -2 -> RecognitionLoadError(
        title = "加载失败",
        message = error.message.ifBlank { "加载失败，请检查网络后重试" },
        retryable = true
    )
    error is ApiError && (error.code == -1 || error.code in 500..599) -> RecognitionLoadError(
        title = "服务暂时不可用",
        message = error.message.ifBlank { "服务响应异常，请稍后重试。" },
        retryable = true
    )
    error is ApiError -> RecognitionLoadError(
        title = "无法查看这条记录",
        message = error.message.ifBlank { "请求失败（${error.code}）" },
        retryable = false
    )
    error is SocketTimeoutException -> RecognitionLoadError(
        title = "加载超时",
        message = "网络响应超时，请检查网络后重试。",
        retryable = true
    )
    error is IOException -> RecognitionLoadError(
        title = "数据暂时无法读取",
        message = "无法连接服务器，请检查网络后重试。",
        retryable = true
    )
    else -> RecognitionLoadError(
        title = "加载失败",
        message = "数据暂时无法读取，请稍后重试。",
        retryable = true
    )
}

@Composable
private fun StatusBadge(
    text: String,
    fail: Boolean = false,
    neutral: Boolean = false,
    warning: Boolean = false
) {
    val bg = if (fail || warning) Wash else Tint
    val fg = when {
        fail -> Danger
        warning -> Deep
        neutral -> Ink
        else -> Teal
    }
    Text(
        text = text,
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        color = fg,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Normal,
        maxLines = 1,
        softWrap = false
    )
}

@Composable
private fun RecognitionLightRule() {
    HorizontalDivider(thickness = .5.dp, color = LineColor.copy(alpha = .05f))
}

@Composable
private fun UsageRow(
    label: String,
    value: String,
    indent: Boolean = false,
    numeric: Boolean = false,
    mono: Boolean = false,
    stacked: Boolean = false,
    tight: Boolean = false,
    subtext: String = "",
    onClick: (() -> Unit)? = null
) {
    val shown = value.ifBlank { "未记录" }
    val clickMod = if (onClick == null) Modifier else Modifier.fitClick(onClick = onClick)
    if (stacked) {
        Column(
            Modifier.fillMaxWidth().then(clickMod).padding(vertical = if (tight) 6.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (tight) 3.dp else 4.dp)
        ) {
            Text(label, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
            Text(
                shown,
                color = Ink,
                fontSize = if (mono) 12.sp else 14.sp,
                fontFamily = if (mono) FontFamily.Monospace else if (numeric) Digits else FontFamily.Default,
                fontWeight = if (numeric) FontWeight.Bold else FontWeight.Normal,
                lineHeight = if (mono) 18.sp else 20.sp
            )
            if (subtext.isNotBlank()) {
                Text(subtext, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        return
    }
    val startPad = if (indent) 14.dp else 0.dp
    val keySize = if (indent) 12.sp else 13.sp
    val valSize = if (indent) 13.sp else 14.sp
    val valColor = if (indent) Muted else Ink
    val valFont = when {
        mono -> FontFamily.Monospace
        numeric -> Digits
        else -> FontFamily.Default
    }
    val valWeight = if (numeric && !indent) FontWeight.Bold else FontWeight.Normal
    val vPad = if (tight) 6.dp else 9.dp
    val minH = if (tight) 32.dp else 39.dp
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickMod)
            .heightIn(min = minH)
            .padding(start = startPad, top = vPad, bottom = vPad),
        content = {
            Text(label, color = Muted, fontSize = keySize, lineHeight = (keySize.value * 1.38f).sp)
            Text(
                shown,
                color = valColor,
                fontSize = valSize,
                fontFamily = valFont,
                fontWeight = valWeight,
                lineHeight = (valSize.value * 1.38f).sp,
                textAlign = TextAlign.End
            )
        }
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth.coerceAtLeast(0)
        val gap = 12.dp.roundToPx()
        val stackGap = 4.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val key = measurables[0].measure(loose.copy(maxWidth = maxW))
        val valueIntrinsic = measurables[1].maxIntrinsicWidth(loose.maxHeight)
        val fitsSideBySide = key.width + gap + valueIntrinsic <= maxW
        val canWrapValueRight = key.width <= (maxW * 0.45f).toInt() && maxW - key.width - gap >= 96.dp.roundToPx()
        if (fitsSideBySide || canWrapValueRight) {
            val valPlaceable = measurables[1].measure(
                loose.copy(maxWidth = (maxW - key.width - gap).coerceAtLeast(0))
            )
            val h = maxOf(key.height, valPlaceable.height, constraints.minHeight)
            val alignTop = valPlaceable.height > key.height * 1.5f
            layout(maxW, h) {
                key.placeRelative(0, if (alignTop) 0 else (h - key.height) / 2)
                valPlaceable.placeRelative(maxW - valPlaceable.width, if (alignTop) 0 else (h - valPlaceable.height) / 2)
            }
        } else {
            val valPlaceable = measurables[1].measure(loose.copy(maxWidth = maxW))
            val h = maxOf(key.height + stackGap + valPlaceable.height, constraints.minHeight)
            layout(maxW, h) {
                key.placeRelative(0, 0)
                valPlaceable.placeRelative(maxW - valPlaceable.width, key.height + stackGap)
            }
        }
    }
}

@Composable
private fun NameValueLayout(
    name: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    nameColor: androidx.compose.ui.graphics.Color = Ink,
    nameSize: Int = 14,
    valueSize: Int = 14,
    valueNumeric: Boolean = false,
    nameWeight: FontWeight = FontWeight.Normal
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Text(
                name,
                color = nameColor,
                fontSize = nameSize.sp,
                fontWeight = nameWeight,
                lineHeight = (nameSize * 1.38f).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                value,
                color = valueColor,
                fontSize = valueSize.sp,
                fontFamily = if (valueNumeric) Digits else FontFamily.Default,
                fontWeight = if (valueNumeric) FontWeight.Bold else FontWeight.Normal,
                lineHeight = (valueSize * 1.38f).sp,
                textAlign = TextAlign.End
            )
        }
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth.coerceAtLeast(0)
        val gap = 10.dp.roundToPx()
        val stackGap = 3.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val right = measurables[1].measure(loose.copy(maxWidth = maxW))
        val remaining = (maxW - right.width - gap).coerceAtLeast(0)
        val minLeft = 80.dp.roundToPx()
        if (remaining >= minLeft) {
            val left = measurables[0].measure(loose.copy(maxWidth = remaining))
            val h = maxOf(left.height, right.height)
            layout(maxW, h) {
                left.placeRelative(0, (h - left.height) / 2)
                right.placeRelative(maxW - right.width, (h - right.height) / 2)
            }
        } else {
            val left = measurables[0].measure(loose.copy(maxWidth = maxW))
            layout(maxW, left.height + stackGap + right.height) {
                left.placeRelative(0, 0)
                right.placeRelative(maxW - right.width, left.height + stackGap)
            }
        }
    }
}

@Composable
internal fun RecognitionSummaryCard(stats: Obj, onClick: () -> Unit) {
    val priced = (stats.optWholeLong("pricedRequests") ?: 0L) > 0L
    val unpriced = stats.optWholeLong("unpricedRequests") ?: 0L
    val costText = if (priced) stats.costLabel("cost") else "未计价"
    val summaryText = "估算 $costText · ${stats.recognitionCount("totalTokens", "0")} token · ${stats.recognitionCount("requests", "0")} 次"
    Glass(onClick = onClick, verticalInset = 14.dp) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label("用量统计 · 全部", size = 13, color = Muted)
                Text(
                    summaryText,
                    color = Ink,
                    fontSize = 14.sp,
                    fontFamily = Digits,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 20.sp
                )
                if (priced && unpriced > 0) {
                    Label(
                        "仅含已计价请求，另有 ${formatThousands(unpriced)} 次未计价",
                        size = 12,
                        color = Muted
                    )
                }
            }
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
        }
    }
}

@Composable
private fun LogStatus(success: Boolean, round: Long) {
    if (!success) {
        Text("失败", Modifier.background(Wash, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
            color = Danger, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
    }
    if (round > 1L) {
        Text("第 $round 轮", Modifier.padding(vertical = 2.dp),
            color = Ink, fontSize = 11.sp, lineHeight = 14.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecognitionLogList(rows: List<Obj>, finished: Boolean, onOpen: (Long) -> Unit) {
    if (rows.isEmpty()) {
        EmptyCard("还没有识别记录", "去食物库点「拍照识别」，识别一次这里就有一条。")
        return
    }
    val compact = compactForm()
    Glass(verticalInset = 4.dp) {
        Column(Modifier.fillMaxWidth()) {
            rows.forEachIndexed { index, row ->
                if (index > 0) FoodRule()
                val success = row.optBoolean("success")
                val round = row.optWholeLong("round") ?: 1L
                val time = formatDateTimeLabel(row.str("createdAt"))
                val duration = listDurationText(row)
                val tokens = listTokensText(row)
                val model = shortModel(row.str("model"))
                val hasBadges = !success || round > 1L
                Column(
                    Modifier
                        .fillMaxWidth()
                        .fitClick { onOpen(row.getLong("id")) }
                        .padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (compact && hasBadges) {
                        Line(Modifier.fillMaxWidth()) {
                            Text(
                                time,
                                Modifier.weight(1f),
                                color = Ink,
                                fontSize = 14.sp,
                                fontFamily = Digits,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                duration,
                                color = Ink,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                fontFamily = Digits,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LogStatus(success, round)
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    time,
                                    Modifier.weight(1f, fill = false),
                                    color = Ink,
                                    fontSize = 14.sp,
                                    fontFamily = Digits,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                LogStatus(success, round)
                            }
                            Text(
                                duration,
                                color = Ink,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                fontFamily = Digits,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (compact) {
                        val fullModel = row.str("model").trim()
                        if (fullModel.isNotBlank()) {
                            Text(
                                if (fullModel.length > 24) fullModel else model,
                                Modifier.fillMaxWidth(),
                                color = LoginHint,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Text(
                            tokens,
                            color = Muted,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            fontFamily = Digits,
                            lineHeight = 17.sp
                        )
                    } else {
                        NameValueLayout(
                            name = tokens,
                            value = model,
                            nameWeight = FontWeight.Bold,
                            valueColor = LoginHint,
                            nameColor = Muted,
                            nameSize = 12,
                            valueSize = 11,
                            valueNumeric = false
                        )
                    }
                }
            }
            if (finished) {
                FoodRule()
                Text(
                    "共 ${rows.size} 条",
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    color = Muted,
                    fontSize = 12.sp,
                    fontFamily = Digits,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
internal fun RecognitionHistory(app: FitApp, get: suspend (String) -> Any? = app::get) {
    Page(app, "识别明细", restoreList = true) {
        NutritionLoad(app, app.userId, request = { get("/food-recognition/stats?range=all") as Obj }) { stats ->
            if ((stats.optWholeLong("requests") ?: 0L) > 0L) {
                RecognitionSummaryCard(stats) { app.go("recognition-log/stats") }
            }
        }
        Label(
            "每次拍照识别一条：用了多少 token、哪个模型、花了多久；点一条看全部信息",
            Modifier.padding(horizontal = 4.dp),
            size = 13,
            color = Muted
        )
        var finished by remember(app.userId, app.epoch) { mutableStateOf(false) }
        PagedRecords(app, "recognition-logs", LogPageSize, fetch = { offset ->
            // 多查一条供 PagedRecords 判断是否触底，末批才显示去重后的总数。
            (get("/food-recognition/logs?offset=$offset&limit=${LogPageSize + 1}") as Arr).objects()
        }, onWindowLoaded = { hasMore -> finished = !hasMore }) { rows ->
            RecognitionLogList(rows, finished) { id ->
                app.go("recognition-log/detail", id)
            }
        }
    }
}

@Composable
internal fun RecognitionDetailContent(
    log: Obj,
    id: Long = log.optLong("id"),
    onCopy: (String, String) -> Unit = { _, _ -> }
) {
    val success = log.optBoolean("success")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RecognitionDetailCards(log, id, success, onCopy)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecognitionDetailCards(log: Obj, id: Long, success: Boolean, onCopy: (String, String) -> Unit) {
    val kind = log.str("kind")
    val legacy = kind.isBlank()
    val round = log.optWholeLong("round") ?: 1L
    val note = log.str("note")
    val tight = !success
    val card = Modifier.testTag("recognition_detail_card")
    val cardInset = if (tight) 13.dp else CardInset
    val modelText = log.str("model").trim().ifBlank { "未记录" }
    val wrapModel = modelText.length > 24 || compactForm()

    // 结果
    Glass(card, verticalInset = cardInset) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StatusBadge(if (success) "成功" else "失败", fail = !success, neutral = false)
            Text(
                formatFullDateTime(log.str("createdAt")),
                color = Muted,
                fontSize = 12.sp,
                fontFamily = Digits
            )
        }
        val titleText = if (success) {
            log.str("resultName").ifBlank { if (legacy) "（旧记录没存识别结果）" else "（没认出名称）" }
        } else {
            log.str("errorMessage").ifBlank { if (legacy) "（旧记录没存失败原因）" else "（没有失败原因）" }
        }
        if (success) Label(titleText, size = 18, bold = true)
        else Text(titleText, color = Danger, style = FitType.sectionTitle, fontWeight = FontWeight.ExtraBold)
        Column(Modifier.fillMaxWidth()) {
            FoodRule()
            UsageRow("入口", detailKindLabel(kind), tight = tight)
            if (round > 1L) {
                FoodRule()
                UsageRow("轮次", "第 $round 轮", numeric = true, tight = tight)
            }
            if (note.isNotBlank()) {
                FoodRule()
                UsageRow(if (round > 1L) "主人的回复" else "提示词", note, tight = tight)
            }
        }
        if (legacy) {
            Label(
                "这是 11 月 9 日更新前的记录，当时只存了 token、模型、耗时和成败，其余显示「未记录」。",
                size = 12,
                color = Muted
            )
        }
    }

    // 模型与参数
    val endpoint = log.str("endpoint").substringBefore('?').substringBefore('#')
    Glass(card, verticalInset = cardInset) {
        Text("模型与参数", color = Ink, style = FitType.body, fontWeight = FontWeight.ExtraBold)
        Column(Modifier.fillMaxWidth()) {
            RecognitionLightRule()
            UsageRow("模型", modelText, stacked = wrapModel, tight = tight)
            FoodRule()
            UsageRow("服务商", endpointHost(endpoint), tight = tight)
            if (endpoint.isNotBlank()) {
                FoodRule()
                UsageRow("接口地址", endpoint, mono = true, stacked = true, tight = tight)
            }
            FoodRule()
            val thinkingText = when {
                legacy -> "未记录"
                else -> when (val mode = log.str("thinkingMode")) {
                    "disabled" -> "关"
                    "enabled" -> "开"
                    "auto" -> "不传，按服务商默认"
                    "" -> "未记录"
                    else -> mode
                }
            }
            UsageRow("思考开关", thinkingText, tight = tight)
            FoodRule()
            val effortText = if (legacy) "未记录" else log.str("reasoningEffort").ifBlank { "没传" }
            UsageRow("思考等级", effortText, tight = tight)
        }
    }

    // Token
    Glass(card, verticalInset = cardInset) {
        Label("Token", bold = true)
        Column(Modifier.fillMaxWidth()) {
            val tokenRows = log.recognitionTokens()
            tokenRows.forEachIndexed { i, (label, raw) ->
                if (i > 0) FoodRule()
                val indented = label.startsWith("其中")
                UsageRow(label, formatTokenText(raw), indent = indented, numeric = true, tight = tight)
            }
        }
    }

    // 价格
    Glass(card, verticalInset = cardInset) {
        val price = log.obj("price")
        Label("价格", bold = true)
        if (price.optBoolean("supported")) {
            val peak = price.optBoolean("peak")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DisplayNum(price.costLabel("total"), size = 24)
                StatusBadge(if (peak) "高峰价" else "空闲价（半价）", warning = peak, neutral = !peak)
            }
            Column(Modifier.fillMaxWidth()) {
                price.arr("items").objects().forEach { item ->
                    FoodRule()
                    val calc = "${item.recognitionCount("tokens", "0")} token × ¥${item.str("unitPrice")} / 百万 token"
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        NameValueLayout(
                            name = item.str("label"),
                            value = item.costLabel("cost"),
                            valueColor = Ink,
                            nameColor = Muted,
                            nameSize = 13,
                            valueSize = 14,
                            valueNumeric = true
                        )
                        Text(calc, color = Muted, fontSize = 11.sp, fontFamily = Digits, lineHeight = 15.sp)
                    }
                }
                FoodRule()
                val callTime = price.str("callTime").replace('T', ' ').take(19)
                UsageRow(
                    "时段",
                    price.str("periodReason").ifBlank { "未记录" },
                    stacked = true,
                    tight = tight,
                    subtext = if (callTime.isNotBlank()) "按请求发出的时刻判断（北京时间 $callTime）" else ""
                )
                FoodRule()
                UsageRow("价目", price.str("modelLabel").ifBlank { "未记录" }, stacked = true, tight = tight)
            }
            val source = price.str("source").ifBlank { "DeepSeek 官方价目" }
            val holidayExtra = if (!price.optBoolean("holidayCovered", true)) {
                "这一年的放假安排还没录入，节假日只按周末判断。"
            } else ""
            Label(
                "按 $source 估算，以 DeepSeek 账单为准。高峰：北京时间周一至周五 9:00–12:00、14:00–18:00（法定节假日除外），其余时段半价。输入已含图片，输出已含思考。$holidayExtra",
                size = 12,
                color = Muted
            )
        } else {
            Label(price.str("note", "仅支持部分 DeepSeek 模型").ifBlank { "仅支持部分 DeepSeek 模型" }, size = 13, color = Muted)
        }
    }

    // 耗时与图片
    Glass(card, verticalInset = cardInset) {
        Label("耗时与图片", bold = true)
        Column(Modifier.fillMaxWidth()) {
            UsageRow("耗时", detailDurationText(log), numeric = true, tight = tight)
            FoodRule()
            val bytes = log.optWholeLong("imageBytes")
            UsageRow(
                "发给模型的图片",
                if (bytes == null) "未记录" else "${formatBytes(bytes)}（${formatThousands(bytes)} 字节）",
                numeric = true,
                tight = tight
            )
            FoodRule()
            UsageRow("图片格式", log.str("imageMime").ifBlank { "未记录" }, tight = tight)
        }
        Label("照片本身不保存（只用来识别）。", size = 12, color = Muted)
    }

    // 服务商回执
    val upstreamId = log.str("upstreamId")
    Glass(card, verticalInset = cardInset) {
        Label("服务商回执", bold = true)
        Column(Modifier.fillMaxWidth()) {
            UsageRow("结束原因", finishReasonLabel(log.str("finishReason")), tight = tight)
            FoodRule()
            UsageRow(
                if (upstreamId.isNotBlank()) "请求 ID（点一下复制）" else "请求 ID",
                upstreamId.ifBlank { "未记录" },
                mono = true,
                stacked = true,
                tight = tight,
                onClick = if (upstreamId.isNotBlank()) { { onCopy(upstreamId, "请求 ID") } } else null
            )
        }
    }

    // 模型原始输出
    val rawOutput = log.str("rawOutput")
    val prettyRaw = remember(rawOutput) { prettyJson(rawOutput) }
    Glass(card) {
        Line(Modifier.fillMaxWidth()) {
            Label(if (success) "模型原始输出" else "模型或服务商返回的原文", Modifier.weight(1f), bold = true)
            if (prettyRaw.isNotBlank()) {
                Text(
                    "复制",
                    Modifier.fitClick(press = PressStyle.Text) { onCopy(rawOutput, "原文") }.padding(horizontal = 6.dp, vertical = 4.dp),
                    color = Deep,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        if (prettyRaw.isNotBlank()) {
            SelectionContainer {
                Text(
                    prettyRaw,
                    Modifier.fillMaxWidth().clip(FormRound).background(Tint).padding(12.dp),
                    color = Ink,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 18.sp
                )
            }
        } else {
            Label(
                when {
                    legacy -> "旧记录没存原文。"
                    success -> "这次没有拿到原文。"
                    else -> "这次模型没有给出回答，服务商回了什么见下面「收到的响应」。"
                },
                size = 13,
                color = Muted
            )
        }
    }

    // 发送的请求 / 收到的响应
    listOf(
        Triple("requestJson", "发送的请求", "请求"),
        Triple("responseJson", "收到的响应", "响应")
    ).forEach { (key, title, what) ->
        val raw = log.str(key)
        var shown by rememberSaveable(id, key) { mutableStateOf(false) }
        val pretty = remember(raw, shown) { if (shown) prettyJson(raw) else raw }
        Glass(card) {
            Line(Modifier.fillMaxWidth()) {
                Label(title, Modifier.weight(1f), bold = true)
                if (pretty.isNotBlank()) {
                    Text(
                        "复制",
                        Modifier.fitClick(press = PressStyle.Text) { onCopy(raw, what) }.padding(horizontal = 6.dp, vertical = 4.dp),
                        color = Deep,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (shown) "收起" else "展开",
                        Modifier.fitClick(press = PressStyle.Text) { shown = !shown }.padding(horizontal = 6.dp, vertical = 4.dp),
                        color = Deep,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            val noteText = when {
                key == "requestJson" && pretty.isNotBlank() ->
                    "发给服务商的完整请求体，只把图片的 base64 换成了「已省略」占位；API Key 在请求头里，不在这里。"
                key == "requestJson" ->
                    "这条记录没存请求（更新前的记录，或照片没发出去）。"
                pretty.isNotBlank() ->
                    "服务商返回的完整内容${if (success) "" else "（失败时是 HTTP 状态和报错正文）"}。"
                else ->
                    "这条记录没存响应（更新前的记录，或请求没发出去）。"
            }
            Label(noteText, size = 12, color = Muted)
            if (pretty.isNotBlank() && shown) {
                SelectionContainer {
                    Text(
                        pretty,
                        Modifier.fillMaxWidth().clip(FormRound).background(Tint).padding(12.dp),
                        color = Ink,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 18.sp
                    )
                }
            }
        }
    }

    if (id > 0L) {
        Text(
            "记录编号 #$id",
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            color = Muted,
            fontSize = 12.sp,
            fontFamily = Digits,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun RecognitionDetail(app: FitApp, id: Long, get: suspend (String) -> Any? = app::get) {
    val clipboard = LocalClipboardManager.current
    val epoch = app.epoch
    val revision = app.revision
    var log by remember(app, epoch, id) { mutableStateOf<Obj?>(null) }
    var failure by remember(app, app.userId, app.revision, id) { mutableStateOf<RecognitionLoadError?>(null) }
    var retry by remember(app, app.userId, id) { mutableIntStateOf(0) }
    Page(app, "识别详情") {
        if (id <= 0L) {
            Glass {
                Label("记录编号无效", size = 16, color = Danger, bold = true)
                Label("无法读取这条识别记录，请返回识别明细重新打开。", size = 13, color = Muted)
                Chip("返回识别明细") { app.back() }
            }
        } else {
            if (log == null && failure == null) LoadingListSection()
            LaunchedEffect(app, revision, epoch, id, retry) {
                failure = null
                try {
                    val result = get("/food-recognition/logs/$id")
                    if (app.epoch != epoch || app.revision != revision) return@LaunchedEffect
                    log = result as? Obj ?: throw ApiError(-2, "服务响应异常，请重新加载")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (app.epoch != epoch || app.revision != revision) return@LaunchedEffect
                    log = null
                    failure = classifyRecognitionDetailError(e)
                }
            }
            val currentFailure = failure
            val currentLog = log
            when {
                currentFailure != null -> Glass {
                    Label(currentFailure.title, size = 16, color = Danger, bold = true)
                    Label(currentFailure.message, size = 13, color = Muted)
                    Line {
                        if (currentFailure.retryable) Chip("重试", true) { retry++ }
                        Chip(if (currentFailure.retryable) "返回" else "返回识别明细") { app.back() }
                    }
                }
                currentLog == null -> Label("正在加载…", color = Muted)
                else -> RecognitionDetailContent(currentLog, id) { text, what ->
                    clipboard.setText(AnnotatedString(text))
                    app.toast("已复制$what")
                }
            }
        }
    }
}

@Composable
private fun GroupSection(title: String, groups: List<Obj>, isKind: Boolean) {
    Glass {
        Label(title, bold = true)
        if (groups.isEmpty()) {
            Label("暂无数据", size = 13, color = Muted)
        } else Column(Modifier.fillMaxWidth()) {
            groups.forEachIndexed { index, group ->
                if (index > 0) FoodRule()
                val requests = group.optWholeLong("requests") ?: 0L
                val unpriced = group.optWholeLong("unpricedRequests") ?: 0L
                val allUnpriced = unpriced >= requests
                val name = if (isKind) statsKindLabel(group.str("key"))
                else group.str("key").ifBlank { "未记录模型" }
                val costText = if (allUnpriced) "未计价" else group.costLabel("cost")
                val tokensText = compactTokens(group.optWholeLong("tokens") ?: 0L)
                val meta = buildString {
                    append("${formatThousands(requests)} 次 · $tokensText token")
                    if (unpriced in 1L until requests) append(" · 其中 ${formatThousands(unpriced)} 次未计价")
                }
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    NameValueLayout(
                        name = name,
                        value = costText,
                        valueColor = if (allUnpriced) Muted else Ink,
                        nameColor = Ink,
                        nameSize = 14,
                        valueSize = 14,
                        valueNumeric = !allUnpriced
                    )
                    Label(meta, size = 12, color = Muted)
                }
            }
        }
    }
}

// 汇总接口也包含未收录的 DeepSeek 型号和缺少模型记录的请求，不能一概归因于其他模型。
internal fun Obj.unpricedRecognitionNote(): String? {
    val count = optWholeLong("unpricedRequests")?.takeIf { it > 0 } ?: return null
    val amount = optWholeLong("unpricedTokens")?.takeIf { it >= 0 }
        ?.let { "（${formatThousands(it)} token）" }.orEmpty()
    return "另有 ${formatThousands(count)} 次${amount}无法按 DeepSeek 价目表估算，未计价。"
}

@Composable
internal fun RecognitionStatsContent(
    stats: Obj,
    range: String,
    metric: String,
    onMetricChange: (String) -> Unit
) {
    val requests = stats.optWholeLong("requests") ?: 0L
    if (requests == 0L) {
        EmptyCard("这段时间暂无识别记录", "换个时间范围看看，或者去拍照识别一次。")
        return
    }
    val pricedRequests = stats.optWholeLong("pricedRequests") ?: 0L
    val unpricedRequests = stats.optWholeLong("unpricedRequests") ?: 0L
    val priced = pricedRequests > 0L
    val compact = compactForm()

    // 首卡：合计与总量拆分
    Glass {
        Label(if (priced && unpricedRequests > 0L) "估算金额 · 仅含已计价请求" else "估算金额", size = 13, color = Muted)
        DisplayNum(if (priced) stats.costLabel("cost") else "未计价", size = 32)
        if (priced) {
            Label("高峰 ${stats.costLabel("peakCost")} · 空闲 ${stats.costLabel("offPeakCost")}", size = 13, color = Ink)
        }
        FoodRule()
        @Composable fun totals(modifier: Modifier = Modifier) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                DisplayNum(stats.recognitionCount("totalTokens", "0"), size = 21)
                Label("总 token", size = 12, color = Muted)
            }
            Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                DisplayNum(stats.recognitionCount("requests", "0"), size = 21)
                Label("次 · 成功 ${stats.recognitionCount("successes", "0")} · 失败 ${stats.recognitionCount("failures", "0")}",
                    size = 12, color = Muted, bold = true)
            }
        }
        if (compact) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                totals()
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                totals(Modifier.weight(1f))
            }
        }
        stats.unpricedRecognitionNote()?.let { Label(it, size = 12, color = Muted, bold = true) }
    }

    // token 构成
    Glass {
        Label("token 构成", bold = true)
        val tokensIn = stats.optWholeLong("tokensIn")
        val cached = stats.optWholeLong("cachedTokens")
        val missText = if (tokensIn != null && cached != null && cached in 0L..tokensIn) {
            formatThousands(tokensIn - cached)
        } else "未记录"
        val cacheRateText = if (stats.isNull("cacheHitRate")) "—" else {
            val rate = stats.optDouble("cacheHitRate", Double.NaN)
            if (rate.isFinite()) "%.1f%%".format(Locale.ROOT, rate * 100.0) else "—"
        }
        Column(Modifier.fillMaxWidth()) {
            UsageRow("输入 · 未命中缓存", missText, numeric = true)
            RecognitionLightRule()
            UsageRow("输入 · 缓存命中", stats.recognitionCount("cachedTokens"), numeric = true)
            RecognitionLightRule()
            UsageRow("输出", stats.recognitionCount("tokensOut"), numeric = true)
            RecognitionLightRule()
            UsageRow("其中思考", stats.recognitionCount("reasoningTokens"), indent = true, numeric = true)
            RecognitionLightRule()
            UsageRow("缓存命中率", cacheRateText, numeric = true)
        }
    }

    // 平均每次
    Glass {
        Label("平均每次", bold = true)
        val avgTokensText = if (stats.isNull("avgTokens")) "—" else {
            val avg = stats.optDouble("avgTokens", Double.NaN)
            if (avg.isFinite()) formatThousands(avg.roundToLong()) else "—"
        }
        val avgCostText = if (!priced || stats.isNull("avgCost")) "未计价" else stats.costLabel("avgCost")
        Column(Modifier.fillMaxWidth()) {
            UsageRow("token", avgTokensText, numeric = true)
            FoodRule()
            UsageRow("金额", avgCostText, numeric = true)
            FoodRule()
            UsageRow("耗时", statsDurationText(stats), numeric = true)
        }
    }

    // 按日趋势
    val days = stats.arr("daily").objects()
    if (days.isNotEmpty()) Glass {
        val metricKeys = listOf("cost", "tokens", "requests")
        val metricLabels = listOf("金额", "token", "次数")
        val selectedMetric = metricKeys.indexOf(metric).coerceAtLeast(0)
        if (compact) {
            Label("按日趋势", bold = true)
            Segments(metricLabels, selectedMetric, Modifier.fillMaxWidth()) { onMetricChange(metricKeys[it]) }
        } else {
            Line(Modifier.fillMaxWidth()) {
                Label("按日趋势", Modifier.weight(1f), bold = true)
                Segments(metricLabels, selectedMetric) { onMetricChange(metricKeys[it]) }
            }
        }
        val costs = metric == "cost"
        when {
            costs && !priced -> Label("这段时间的请求均未计价", size = 13, color = Muted)
            days.size < 2 -> Label("只有一天的数据，画不出趋势。", size = 13, color = Muted)
            else -> {
                val values = days.map {
                    if (costs) stats.dailyRecognitionCost(it) else it.optDouble(metric, Double.NaN).toFloat()
                }
                if (costs && unpricedRequests > 0L) {
                    Label("仅统计已计价金额，无法确定的日期显示为 —", size = 12, color = Muted)
                }
                key(range, metric) {
                    if (costs && values.none { it.isFinite() }) {
                        Label("逐日金额无法确认", size = 13, color = Muted)
                    } else {
                        Trend(
                            values, Modifier.fillMaxWidth().height(180.dp),
                            labels = days.map { it.str("date") },
                            unit = when (metric) {
                                "tokens" -> " token"
                                "cost" -> " 元"
                                else -> " 次"
                            },
                            zeroBased = true, breakOnMissing = true, fractional = costs
                        )
                        Label("单指按住看数值 · 双指捏合缩放 · 双指拖动平移", size = 11, color = Muted)
                    }
                }
            }
        }
    }

    // 按模型 / 按入口
    GroupSection("按模型", stats.arr("byModel").objects(), isKind = false)
    GroupSection("按入口", stats.arr("byKind").objects(), isKind = true)

    // 底部说明
    val from = stats.str("from")
    val to = stats.str("to")
    val years = stats.arr("uncoveredHolidayYears").texts()
    val note = buildString {
        append("金额按 DeepSeek 官方价目逐条估算后合计，以 DeepSeek 账单为准；目前只计算 DeepSeek 的模型。失败的调用也算——token 真实花了。时间按请求发出的时刻（北京时间）划分。")
        if (from.isNotBlank() && to.isNotBlank()) append("当前范围：$from 至 $to。")
        if (years.isNotEmpty()) append("${years.joinToString("、")} 年的放假安排还没录入，这些年份的节假日只按周末判断。")
    }
    Label(note, Modifier.padding(horizontal = 4.dp), size = 13, color = Muted)
}

@Composable
internal fun RecognitionStats(app: FitApp, get: suspend (String) -> Any? = app::get) {
    val ranges = listOf("all" to "全部", "month" to "本月", "week" to "近 7 天")
    var range by rememberSaveable { mutableStateOf("all") }
    var metric by rememberSaveable { mutableStateOf("cost") }
    Page(app, "用量统计") {
        Segments(ranges.map { it.second }, ranges.indexOfFirst { it.first == range }.coerceAtLeast(0),
            Modifier.fillMaxWidth(), contrastSelection = true) {
            range = ranges[it].first
        }
        val requestedRange = range
        NutritionLoad(app, app.userId to requestedRange, request = {
            get("/food-recognition/stats?range=$requestedRange") as Obj
        }) { stats ->
            RecognitionStatsContent(stats, requestedRange, metric) { metric = it }
        }
    }
}
