package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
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

@Composable
private fun RowScope.MetricNumber(item: HistoryMetric, size: Int) {
    DisplayNum(item.value, Modifier.weight(1f, fill = false).alignBy(LastBaseline), size)
    if (item.unit.isNotEmpty()) Num(item.unit, Modifier.alignBy(LastBaseline), size = 12, color = Muted)
}

// 月度两栏左对齐，单次训练三栏居中。先按实际字宽统一字号，长时长和大数字放不下时改为逐行显示。
@Composable
internal fun HistoryMetrics(items: List<HistoryMetric>, centered: Boolean) {
    val measurer = rememberTextMeasurer()
    val inset = if (centered) 6.dp else 0.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = inset)) {
        val gap = if (centered) 0.dp else 17.dp
        val width = with(LocalDensity.current) {
            (constraints.maxWidth - gap.roundToPx()) / items.size - 2.dp.roundToPx()
        }
        val unitGap = with(LocalDensity.current) { 3.dp.roundToPx() }
        fun fits(item: HistoryMetric, size: Int): Boolean {
            val number = measurer.measure(item.value, FitType.metric.copy(fontSize = size.sp), softWrap = false)
            val unit = if (item.unit.isEmpty()) 0 else unitGap +
                measurer.measure(item.unit, FitType.smallNumber.copy(fontSize = 12.sp), softWrap = false).size.width
            return number.size.width + unit <= width &&
                measurer.measure(item.label, FitType.body.copy(fontSize = 13.sp), softWrap = false).size.width <= width
        }
        val sizes = if (centered) listOf(23, 21, 18) else listOf(27, 24, 21, 18)
        val size = sizes.firstOrNull { candidate -> items.all { fits(it, candidate) } }
        if (size == null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = if (centered) CardInset - inset else 0.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { item ->
                    Line {
                        Label(item.label, size = 13, color = Muted)
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End)) {
                            MetricNumber(item, 18)
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                items.forEachIndexed { index, item ->
                    if (index > 0) {
                        Spacer(Modifier.width(.5.dp).fillMaxHeight().background(LineColor))
                        if (!centered) Spacer(Modifier.width(gap))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
                        Label(item.label, size = 13, color = Muted)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp,
                            if (centered) Alignment.CenterHorizontally else Alignment.Start)) {
                            MetricNumber(item, size)
                        }
                    }
                }
            }
        }
    }
}
