package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlin.math.roundToInt

// FtTrendChart 的默认跨度是 30 个日期间隔，包含两端的读数。
internal const val BodyTrendInitialDays = 31

internal fun bodyTrendScale(minimum: Float, maximum: Float): ClosedFloatingPointRange<Float> {
    val pad = if (maximum == minimum) 1f else (maximum - minimum) * .2f
    return (minimum - pad)..(maximum + pad)
}

// 整数刻度重叠时才补小数，不改变实际绘制和手势查值的范围。
internal fun bodyTicks(scale: ClosedFloatingPointRange<Float>): List<String> {
    val low = scale.start
    val high = scale.endInclusive
    val ticks = listOf(high, (high + low) / 2, low)
    val integers = ticks.map { it.roundToInt().toString() }
    if (integers.distinct().size == 3) return integers
    for (digits in 1..2) {
        val labels = ticks.map { it.toDouble().foodNumber(digits) }
        if (labels.distinct().size == 3) return labels
    }
    return ticks.map { it.toDouble().foodNumber(3) }
}

internal fun bodyTrendDates(days: List<String>, widthDp: Float, landscape: Boolean): List<String> {
    val limit = if (landscape) 12 else 6
    val count = minOf(days.size, (widthDp / 64f).toInt().coerceIn(2, limit))
    return List(count) { i ->
        val index = (days.lastIndex * i.toFloat() / maxOf(1, count - 1)).roundToInt()
        val day = LocalDate.parse(days[index])
        "${day.monthValue}.${day.dayOfMonth}"
    }
}

@Composable
internal fun BodyTrendAxes(
    modifier: Modifier,
    days: List<String>,
    scale: ClosedFloatingPointRange<Float>?,
    plot: @Composable (Modifier) -> Unit
) {
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val color = Muted.copy(alpha = .78f)
    val labelHeight = with(density) { 14.sp.toDp() }
    val ticks = remember(scale) { scale?.let(::bodyTicks).orEmpty() }
    val labelWidth = (ticks.maxOfOrNull { it.length } ?: 3) * .42f
    val start = maxOf(38.dp, 9.dp + labelHeight * labelWidth)
    val end = 14.dp
    val top = maxOf(16.dp, 9.dp + labelHeight / 2)
    val bottom = maxOf(24.dp, labelHeight * 1.5f + 3.dp)
    BoxWithConstraints(modifier) {
        val width = maxWidth - start - end
        val landscape = config.screenWidthDp > config.screenHeightDp
        val dates = bodyTrendDates(days, width.value / maxOf(1f, density.fontScale), landscape)
        plot(Modifier.fillMaxSize().padding(start, top, end, bottom))
        if (ticks.isNotEmpty()) {
            Column(
                Modifier.fillMaxHeight().padding(start = 6.dp, top = top - labelHeight / 2,
                    bottom = bottom - labelHeight / 2),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                for (text in ticks) Label(text, size = 10, color = color)
            }
        }

        // 只在日期行经过右下角圆钮时避让末端日期，折线和触摸区域始终用整张卡片的宽度。
        var besideAction by remember { mutableStateOf(false) }
        val view = LocalView.current
        val inset = WindowInsets.systemBars.union(WindowInsets.ime).getBottom(density)
        val watchAction = if (currentListScroll() == null) Modifier else Modifier.onGloballyPositioned {
            val y = it.positionInRoot().y
            val actionBottom = view.height - inset - with(density) { 20.dp.toPx() }
            besideAction = y < actionBottom + with(density) { 6.dp.toPx() } &&
                y + it.size.height > actionBottom - with(density) { 58.dp.toPx() }
        }
        Layout(
            content = { dates.forEach { Label(it, size = 10, color = color) } },
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(labelHeight + 6.dp).then(watchAction)
        ) { children, constraints ->
            val ticks = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
            layout(constraints.maxWidth, constraints.maxHeight) {
                val clearance = if (besideAction) 52.dp + 6.dp - CardInset else 2.dp
                ticks.forEachIndexed { i, tick ->
                    val x = start + width * (i.toFloat() / maxOf(1, ticks.lastIndex))
                    val desired = (x - 14.dp).roundToPx().coerceAtMost(constraints.maxWidth - 32.dp.roundToPx())
                    val right = constraints.maxWidth - tick.width - clearance.roundToPx()
                    tick.placeRelative(minOf(desired, right).coerceAtLeast(0), (constraints.maxHeight - tick.height) / 2)
                }
            }
        }
    }
}
