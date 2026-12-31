package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.roundToInt

// 单指只查数值，纵向滑动交给页面。双指操作结束时忽略最后抬起的手指。
private suspend fun PointerInputScope.trendGestures(
    inspect: (Float) -> Unit,
    release: () -> Unit,
    transform: (position: Float, pan: Float, zoom: Float) -> Unit
) = awaitEachGesture {
    val first = awaitFirstDown(requireUnconsumed = false)
    if (size.width <= 0) return@awaitEachGesture
    val width = size.width.toFloat()
    try {
        inspect((first.position.x / width).coerceIn(0f, 1f))
        var dragging = false
        var transforming = false
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val fingers = event.changes.count { it.pressed }
            if (fingers == 0) {
                if (!transforming) inspect((event.changes.first().position.x / width).coerceIn(0f, 1f))
                break
            }
            if (fingers >= 2) {
                if (!transforming) release()
                transforming = true
                val zoom = event.calculateZoom()
                val pan = event.calculatePan().x
                if (zoom != 1f || pan != 0f) {
                    val center = event.calculateCentroid(useCurrent = false)
                    transform((center.x / width).coerceIn(0f, 1f), pan / width, zoom)
                }
            } else if (!transforming) {
                val current = event.changes.first { it.pressed }.position
                val delta = current - first.position
                if (!dragging && delta.getDistance() > viewConfiguration.touchSlop) {
                    if (kotlin.math.abs(delta.y) > kotlin.math.abs(delta.x)) break
                    dragging = true
                }
                if (dragging) inspect((current.x / width).coerceIn(0f, 1f))
            }
            if (dragging || transforming) event.changes.forEach { it.consume() }
        }
    } finally {
        release()
    }
}

private fun trendLabel(value: Float, unit: String): String {
    if (!value.isFinite()) return "—"
    if (value == 0f) return "0$unit"
    val raw = value.toString()
    val number = if ('E' in raw) raw.toBigDecimal().stripTrailingZeros().toPlainString()
                 else raw.removeSuffix(".0")
    return number + unit
}

// Keep only the inspected points, bounded by the largest zoom window.
internal class TrendReadouts(private val values: List<Float>, private val unit: String) {
    private val cache = android.util.LruCache<Int, String>(365)
    operator fun get(index: Int): String = cache[index]
        ?: trendLabel(values[index], unit).also { cache.put(index, it) }
}

// 未上报的数值断线，明确给出的 0 是有效读数。体重等稀疏样本可继续连接相邻测量。
internal fun trendSegments(indices: List<Int>): List<IntRange> {
    if (indices.isEmpty()) return emptyList()
    var start = indices.first()
    return buildList {
        for (i in 1..indices.lastIndex) {
            if (indices[i] != indices[i - 1] + 1) {
                add(start..indices[i - 1])
                start = indices[i]
            }
        }
        add(start..indices.last())
    }
}

// Preserve small monetary values instead of rounding the plot ceiling up to a whole yuan.
internal fun zeroBasedTrendCeiling(peak: Float, fractional: Boolean): Float {
    if (!fractional) return kotlin.math.ceil(peak * 1.15f).coerceAtLeast(1f)
    if (peak <= 0f) return .01f
    return (kotlin.math.round(peak * 1.15f * 10_000f) / 10_000f).coerceAtLeast(maxOf(.0001f, peak))
}

@Composable
fun Trend(
    values: List<Float>, modifier: Modifier = Modifier, color: Color = Accent,
    labels: List<String> = emptyList(), unit: String = "", target: Float? = null, zeroBased: Boolean = false,
    inlineHint: Boolean = true, lineOnly: Boolean = false, breakOnMissing: Boolean = false,
    fractional: Boolean = false, dottedGrid: Boolean = false, bodyAxes: Boolean = false,
    tooltip: ((Int) -> String)? = null
) {
    if(values.none { it.isFinite() }){ Label("暂无记录",modifier,color=Muted); return }
    val readouts = remember(values, unit) { TrendReadouts(values, unit) }
    var span by remember(values, bodyAxes) {
        mutableFloatStateOf(values.size.coerceAtMost(if (bodyAxes) BodyTrendInitialDays else 30).toFloat())
    }
    var end by remember(values){mutableFloatStateOf(values.size.toFloat())}
    var inspecting by remember(values) { mutableStateOf(false) }
    val density = LocalDensity.current
    val paint = remember(density, tooltip != null) {
        if (tooltip == null) null else android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Surface.toArgb()
            textSize = with(density) { 11.sp.toPx() }
        }
    }
    var cursor by remember(values){mutableIntStateOf(values.lastIndex)}
    var pointerFraction by remember(values) { mutableFloatStateOf(Float.NaN) }
    val trackPointer by rememberUpdatedState(tooltip != null)
    val count by remember(values) { derivedStateOf { span.roundToInt().coerceIn(1,values.size) } }
    val right by remember(values) { derivedStateOf { end.roundToInt().coerceIn(count,values.size) } }
    val left=right-count
    val window=values.subList(left,right)
    val points=window.indices.filter { window[it].isFinite() }
    val segments = if (breakOnMissing && points.size < window.size) trendSegments(points) else emptyList()
    val goal = target?.takeIf { it.isFinite() && it > 0 }
    val minimum = if (zeroBased) 0f else points.minOfOrNull { window[it] } ?: 0f
    val peak = points.maxOfOrNull { window[it] } ?: minimum
    val scale = if (bodyAxes && points.isNotEmpty()) bodyTrendScale(minimum, peak) else null
    val low = scale?.start ?: minimum
    val high = scale?.endInclusive ?: if (zeroBased) zeroBasedTrendCeiling(maxOf(peak, goal ?: 0f), fractional) else peak
    val range=high-low
    fun selected() = cursor.coerceIn(left,right-1)
    fun point(i: Int, width: Float, height: Float) = Offset(
        if (count == 1) width / 2 else i * width / (count - 1),
        if (range <= 0f) height / 2 else height * (1 - (window[i] - low) / range)
    )
    @Composable
    fun plot(area: Modifier) {
            Canvas(area
                .semantics {
                    if (tooltip != null && inspecting) stateDescription = tooltip(selected())
                }
                .pointerInput(values) {
                    trendGestures(
                        release = {
                            inspecting = false
                            if (trackPointer) pointerFraction = Float.NaN
                        },
                        inspect = { fraction ->
                            inspecting = true
                            if (trackPointer) pointerFraction = fraction
                            cursor = right - count + ((count - 1) * fraction).roundToInt()
                        },
                        transform = { pos, pan, zoom ->
                            val old = span
                            span = (old / zoom).coerceIn(minOf(3, values.size).toFloat(), minOf(365, values.size).toFloat())
                            end = (end + (span - old) * (1 - pos) - pan * span).coerceIn(span, values.size.toFloat())
                            cursor = (end - span + pos * (span - 1)).roundToInt()
                        }
                    )
                }
                // 游标移动只更新读数和指示线，窗口不变时复用内层的折线与渐变。
                .graphicsLayer()
                .drawWithContent {
                    drawContent()
                    if (points.isEmpty() || ((tooltip != null || lineOnly) && !inspecting)) return@drawWithContent
                    val at = selected()
                    val p = point(at - left, size.width, size.height)
                    if (tooltip == null) {
                        drawLine(color.copy(.6f), Offset(p.x, 0f), Offset(p.x, size.height), 1.dp.toPx())
                    }
                    if (values[at].isFinite()) {
                        if (!lineOnly) drawCircle(Surface, 6.dp.toPx(), p)
                        drawCircle(color, (if (lineOnly) 4.5.dp else 4.dp).toPx(), p)
                    }
                    // 身体趋势的查值气泡只重绘游标层，不让日期和数字的宽度触发整卡重新测量。
                    if (tooltip != null && paint != null) {
                        val text = tooltip(at)
                        val pad = 8.dp.toPx()
                        val width = (paint.measureText(text) + 2 * pad).coerceAtMost(size.width)
                        val height = paint.descent() - paint.ascent() + pad
                        val x = (p.x - width / 2).coerceIn(0f, size.width - width)
                        val anchor = if (p.y.isFinite()) p.y else size.height / 2
                        val y = (anchor - height - pad).coerceIn(0f, (size.height - height).coerceAtLeast(0f))
                        drawRect(Ink, Offset(x, y), androidx.compose.ui.geometry.Size(width, height))
                        drawContext.canvas.nativeCanvas.drawText(text, x + pad, y + pad / 2 - paint.ascent(), paint)
                    }
                }
                .then(
                    if (tooltip == null) Modifier
                    else Modifier.graphicsLayer().drawWithContent {
                        drawContent()
                        if (inspecting && points.isNotEmpty() && pointerFraction.isFinite()) {
                            val x = pointerFraction.coerceIn(0f, 1f) * size.width
                            drawLine(color.copy(.6f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                    }
                )
                .graphicsLayer()) {
                val lines = if (bodyAxes) 3 else if (range > 0f) 4 else 1
                val grid = when {
                    bodyAxes -> PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                    dottedGrid -> PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 2.dp.toPx()))
                    else -> null
                }
                val gridColor = if (bodyAxes) LineColor.copy(alpha = .14f) else LineColor
                repeat(lines) {
                    val y=if(lines==1) size.height/2 else size.height*it/(lines-1)
                    drawLine(gridColor, Offset(0f,y), Offset(size.width,y), 1.dp.toPx(), pathEffect = grid)
                }
                if (goal != null && goal > low && goal < high) {
                    val y = size.height * (1f - (goal - low) / range)
                    val dash = 6.dp.toPx()
                    drawLine(Muted, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
                }
                fun position(i: Int) = point(i, size.width, size.height)
                if (points.isEmpty()) return@Canvas
                val width = if (lineOnly) 1.5.dp else 2.dp
                val stroke = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val fill = Brush.verticalGradient(listOf(color.copy(.2f), Color.Transparent))
                fun drawSeries(indices: Iterable<Int>, first: Int, last: Int) {
                    if (first == last) {
                        drawCircle(color, 2.dp.toPx(), position(first))
                        return
                    }
                    val path = Path()
                    for (i in indices) {
                        val p = position(i)
                        if (i == first) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                    }
                    drawPath(path, color, style = stroke)
                    if (!lineOnly) {
                        path.lineTo(position(last).x, size.height)
                        path.lineTo(position(first).x, size.height)
                        path.close()
                        if (points.size < 32) for (i in indices) drawCircle(color, 2.dp.toPx(), position(i))
                        drawPath(path, fill)
                    }
                }
                if (segments.isEmpty()) drawSeries(points, points.first(), points.last())
                else for (segment in segments) drawSeries(segment, segment.first, segment.last)
            }
    }
    if (bodyAxes) {
        BodyTrendAxes(modifier, labels.subList(left, right), scale) { plot(it) }
        return
    }
    Column(modifier.fillMaxWidth().heightIn(min=125.dp)) {
        if (tooltip == null) Line(Modifier.graphicsLayer()) {
            val at = selected()
            Label(labels.getOrNull(at) ?: "第 ${at+1} 项",size=12,color=Muted)
            Num(readouts[at],size=17)
            if (inlineHint) {
                Spacer(Modifier.weight(1f))
                Label("双指缩放 · 拖动查看",size=11,color=Muted)
            }
        }
        Row(Modifier.fillMaxWidth().weight(1f)) {
            if(points.isNotEmpty()) {
                // 短刻度保留稳定的横轴起点，避免字体或数位变化使同一触点落在相邻日期。
                // 长刻度和大字模式仍按实际内容扩展，手势与折线继续共用画布坐标系。
                Column(Modifier.widthIn(min = 32.dp).fillMaxHeight().padding(vertical=4.dp),
                    verticalArrangement=if(high==low) Arrangement.Center else Arrangement.SpaceBetween,
                    horizontalAlignment=Alignment.End) {
                    Label(trendLabel(high,unit),size=11,color=Muted)
                    if(high!=low) Label(trendLabel(low,unit),size=11,color=Muted)
                }
            }
            plot(Modifier.weight(1f).fillMaxHeight().padding(vertical=12.dp,horizontal=5.dp))
        }
        Line { Label(labels.getOrNull(left).orEmpty(),size=11,color=Muted)
            Spacer(Modifier.weight(1f));Label(labels.getOrNull(right-1).orEmpty(),size=11,color=Muted) }
    }
}
