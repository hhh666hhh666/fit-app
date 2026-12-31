package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.math.RoundingMode

private fun Obj.historyTime(): String {
    val raw = str("date").replace('T', ' ').take(16)
    val date = runCatching { LocalDate.parse(raw.take(10)) }.getOrNull() ?: return raw
    return date.calendarLabel() + raw.drop(10)
}

private fun Obj.historyDetails() = buildList {
    str("bodyFat").toBigDecimalOrNull()?.let { add("体脂 ${it.setScale(1, RoundingMode.HALF_UP)}%") }
    girths.forEach { (key, name) ->
        if (!isNull(key)) add("${name.first()} ${amount(key)}")
    }
}.joinToString(" · ")

@Composable
internal fun BodyHistoryRow(
    row: Obj, jin: Boolean, checked: Boolean?, enabled: Boolean,
    startSelection: () -> Unit, click: () -> Unit
) {
    val weight = displayMass(row.str("weight"), jin)
    val change = displayMass(row.str("diff"), jin)
    val note = row.str("note")
    val details = row.historyDetails()
    Row(Modifier.fillMaxWidth().semantics { if (checked != null) selected = checked }
        .fitCombinedClick(enabled = enabled, role = Role.Button,
            onClickLabel = if (checked == null) "编辑记录" else if (checked) "取消选中" else "选中",
            onLongClickLabel = "长按批量删除", onLongClick = if (checked == null) startSelection else null,
            onClick = click)
        .heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (checked != null) BodyTick(checked)
        BoxWithConstraints(Modifier.weight(1f)) {
            val narrow = maxWidth < 280.dp * LocalDensity.current.fontScale
            HistoryValues(row.historyTime(), weight, jin, note, details, change, narrow)
        }
    }
}

@Composable
private fun HistoryValues(
    date: String, weight: String, jin: Boolean, note: String, details: String, change: String, narrow: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(date, Modifier.alignByBaseline().then(if (narrow) Modifier.weight(1f) else Modifier),
                style = FitType.number, fontSize = 14.sp, color = Ink)
            if (!narrow) Text(note, Modifier.alignByBaseline().weight(1f), color = Muted,
                style = FitType.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (weight.isNotEmpty()) Text(buildAnnotatedString {
                append(weight)
                withStyle(SpanStyle(color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Normal)) {
                    append(if (jin) " 斤" else " kg")
                }
            }, Modifier.alignByBaseline(), color = Ink, style = FitType.number, fontSize = 16.sp)
        }
        if (narrow && note.isNotBlank()) Text(note, color = Muted, style = FitType.caption,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (details.isNotEmpty() || change.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(details, Modifier.weight(1f).alignByBaseline(), color = Muted, style = FitType.smallNumber,
                    maxLines = if (narrow) 3 else 1, overflow = TextOverflow.Ellipsis)
                if (change.isNotEmpty()) {
                    val sign = if (change.toDouble() > 0) "+" else ""
                    Text(sign + change, Modifier.alignByBaseline(), color = DietLinkInk, style = FitType.smallNumber)
                }
            }
        }
    }
}

@Composable
internal fun BodyPager(page: Int, rows: Int, total: Int, go: (Int) -> Unit) {
    BodyRule()
    val pages = rows > 20 || page > 0
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = if (pages) Arrangement.SpaceBetween else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        if (pages) PageStep(previous = true, enabled = page > 0) { go(page - 1) }
        Num(bodyPageLabel(page, rows, total), size = 12, color = Muted)
        if (pages) PageStep(previous = false, enabled = rows > 20) { go(page + 1) }
    }
}

@Composable
private fun PageStep(previous: Boolean, enabled: Boolean, click: () -> Unit) {
    val tint = if (enabled) Ink else Muted.copy(alpha = .4f)
    Row(Modifier.fitClick(enabled = enabled, role = Role.Button, onClick = click).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (previous) Icon(Icons.Rounded.ChevronLeft, null, Modifier.size(16.dp), tint)
        Label(if (previous) "上一页" else "下一页", size = 13, color = tint)
        if (!previous) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint)
    }
}
