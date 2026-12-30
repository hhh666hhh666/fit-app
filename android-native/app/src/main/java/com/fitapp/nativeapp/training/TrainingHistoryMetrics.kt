package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

internal data class HistoryMetric(val label: String, val value: String, val unit: String = "")

@Composable
internal fun LogMonthSummary(stats: Obj) {
    val volume = stats.optDouble("totalVolume", 0.0)
    Glass(Modifier.padding(top = 5.dp), verticalInset = 17.dp) {
        HistoryMetrics(listOf(
            HistoryMetric("本月训练", stats.str("count"), "次"),
            HistoryMetric("总容量", if (volume > 0) volumeText(volume) else "—", if (volume > 0) "kg" else "")
        ), centered = false)
        if (stats.optInt("prevCount") > 0) {
            val delta = stats.getInt("count") - stats.getInt("prevCount")
            Label("训练次数比上月 ${if (delta >= 0) "+" else ""}$delta 次", color = Muted, size = 13)
            val comparison = monthComparison(stats)
            if (comparison.isNotEmpty()) Label("容量$comparison", size = 13, color = Muted)
        }
    }
}

// 训练完成卡沿用旧端 1.6 倍行高，保留首行和末行的留白。
private val summaryLineHeight = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

@Composable
internal fun SummaryCalories(value: String) {
    Text(
        buildAnnotatedString {
            append("本次消耗")
            withStyle(FitType.number.toSpanStyle().copy(fontSize = 16.sp, color = Ink)) { append("  $value") }
            withStyle(FitType.smallNumber.toSpanStyle().copy(fontSize = 12.sp)) { append(" 大卡") }
        },
        // 加上卡片内的 8 dp 行距，消耗行与指标间共留 26 dp。
        Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 18.dp),
        color = Muted, textAlign = TextAlign.Center,
        style = FitType.caption.copy(lineHeight = 25.6.sp, lineHeightStyle = summaryLineHeight)
    )
}

@Composable
private fun RowScope.MetricNumber(item: HistoryMetric, style: TextStyle) {
    Text(item.value, Modifier.weight(1f, fill = false).alignBy(LastBaseline), color = Ink, style = style)
    if (item.unit.isNotEmpty()) Num(item.unit, Modifier.alignBy(LastBaseline), size = 12, color = Muted)
}

// 月度两栏左对齐，单次训练三栏居中。先按实际字宽统一字号，长时长和大数字放不下时改为逐行显示。
@Composable
internal fun HistoryMetrics(items: List<HistoryMetric>, centered: Boolean, summary: Boolean = false) {
    val measurer = rememberTextMeasurer()
    val inset = if (centered) 6.dp else 0.dp
    val labelStyle = if (summary) FitType.caption.copy(lineHeight = 19.2.sp, lineHeightStyle = summaryLineHeight)
        else FitType.body.copy(fontSize = 13.sp, lineHeight = (13 * 1.36f).sp)
    fun numberStyle(size: Int) = if (summary) FitType.metric.copy(
        fontSize = size.sp, lineHeight = (size * 1.6f).sp, lineHeightStyle = summaryLineHeight, letterSpacing = (-.02).em
    ) else FitType.metric.copy(fontSize = size.sp, lineHeight = (size * 1.19f).sp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = inset)) {
        val gap = if (centered) 0.dp else 17.dp
        val width = with(LocalDensity.current) {
            (constraints.maxWidth - gap.roundToPx()) / items.size - 2.dp.roundToPx()
        }
        val unitGap = with(LocalDensity.current) { 3.dp.roundToPx() }
        fun fits(item: HistoryMetric, style: TextStyle): Boolean {
            val number = measurer.measure(item.value, style, softWrap = false)
            val unit = if (item.unit.isEmpty()) 0 else unitGap +
                measurer.measure(item.unit, FitType.smallNumber.copy(fontSize = 12.sp), softWrap = false).size.width
            return number.size.width + unit <= width &&
                measurer.measure(item.label, labelStyle, softWrap = false).size.width <= width
        }
        val sizes = if (centered) listOf(if (summary) 22 else 23, 21, 18) else listOf(27, 24, 21, 18)
        val style = sizes.asSequence().map(::numberStyle).firstOrNull { candidate -> items.all { fits(it, candidate) } }
        if (style == null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = if (centered) CardInset - inset else 0.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { item ->
                    Line {
                        Text(item.label, style = labelStyle, color = Muted)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End)) {
                            MetricNumber(item, numberStyle(18))
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                items.forEachIndexed { index, item ->
                    if (index > 0 && !summary) {
                        Spacer(Modifier.width(.5.dp).fillMaxHeight().background(LineColor))
                        if (!centered) Spacer(Modifier.width(gap))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
                        Text(item.label, style = labelStyle, color = Muted)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp,
                            if (centered) Alignment.CenterHorizontally else Alignment.Start)) {
                            MetricNumber(item, style)
                        }
                    }
                }
            }
        }
    }
}
