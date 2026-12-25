package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.*
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp

private val bowelKinds = mapOf("stool" to "大便", "urine" to "小便")
private val bristol = listOf("一颗颗的硬球","结块的香肠状","有裂纹的香肠状","光滑的香肠状","边缘清楚的软团","糊状","水样")
private val colors = listOf("无色透明","浅黄","黄","深黄","琥珀","茶褐","红／粉")

@Composable
internal fun BowelPage(app: FitApp, arg: String) {
    var adding by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Obj?>(null) }
    var ask by rememberSaveable { mutableStateOf(arg == "new") }
    var period by rememberSaveable { mutableIntStateOf(30) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var fresh by remember { mutableStateOf(false) }
    val quick: (String) -> Unit = { kind ->
        if (!adding) {
            adding = true
            ask = false
            app.run {
                try {
                    val row = app.post("/bowel", json("kind" to kind)) as Obj
                    page = 0
                    fresh = true
                    edit = row
                    app.toast("已记一次${bowelKinds[kind]}")
                } finally { adding = false }
            }
        }
    }
    Page(app, "排便记录") {
        Line {
            bowelKinds.forEach { (key, name) ->
                val type = if (key == "stool") 0 else 1
                Column(Modifier.weight(1f).glassFrame(FitRound, MealTints[type])
                    .clickable(enabled = !adding) { quick(key) }.padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(name, size = 18, color = MealInks[type], bold = true)
                    Label("按现在记一次", size = 13, color = MealInks[type])
                }
            }
        }
        Glass {
            val periods = listOf(7, 30, 90)
            @Composable fun PeriodPicker() {
                Segments(periods.map { "$it 天" }, periods.indexOf(period)) { period = periods[it] }
            }
            if (compactForm()) {
                Label("统计", bold = true)
                Row(Modifier.horizontalScroll(rememberScrollState())) { PeriodPicker() }
            } else Line {
                Label("统计", Modifier.weight(1f), bold = true)
                PeriodPicker()
            }
            // 切换周期只保留原图表高度，避免滚动范围缩短把快捷记录移到手指下。
            val density = LocalDensity.current
            var chartHeight by remember(app.userId, density) { mutableIntStateOf(0) }
            Column(Modifier.fillMaxWidth().heightIn(min = with(density) { chartHeight.toDp() })) {
                val range = period
                LoadLife(app, range to app.day, { app.get("/bowel/stats?days=$range") as Obj }) { stats ->
                    Column(Modifier.fillMaxWidth().onSizeChanged { chartHeight = it.height },
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BowelStats(stats)
                    }
                }
            }
        }
        Glass {
            Label("全部记录", bold = true)
            LoadLife(app, page, { (app.get("/bowel?limit=31&offset=${page*30}") as Arr).objects() }) { rows ->
                if (rows.isEmpty()) Label(if(page==0)"还没有记录，点上面的按钮记第一次。" else "本页没有记录", color = Muted)
                rows.take(30).forEach { item ->
                    HorizontalDivider(color = LineColor)
                    val detail = listOfNotNull(
                        bristol.getOrNull(item.optInt("bristol")-1),
                        colors.getOrNull(item.optInt("color")-1),
                        item.str("note").takeIf { it.isNotBlank() }
                    )
                    Column(Modifier.fillMaxWidth().clickable { fresh = false; edit = item }.padding(vertical = 8.dp)) {
                        Line {
                            Label(bowelKinds[item.str("kind")].orEmpty(), Modifier.weight(1f), bold = true)
                            Label(item.str("occurredAt").replace('T',' ').take(16), size = 14, color = Muted)
                        }
                        if (detail.isNotEmpty()) Label(detail.joinToString(" · "), color = Muted, size = 14)
                    }
                }
                Pages(page, rows.size > 30) { page = it }
            }
        }
    }
    if (ask) Sheet("按现在记一次", { ask = false }) {
        bowelKinds.forEach { (k, v) -> Action(v,Modifier.fillMaxWidth()) { quick(k) } }
    }
    edit?.let { BowelEditor(app,it,fresh) { edit = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BowelStats(s: Obj) {
    val days = s.arr("days").objects()
    Line {
        bowelKinds.forEach { (key, name) ->
            val info = s.obj(key)
            Column(Modifier.weight(1f)) {
                Label(name, color = if (key == "stool") MealInks[0] else MealInks[1])
                Num("${info.optInt("count")} 次")
                val hours = info.optDouble("avgIntervalHours")
                val interval = when {
                    !hours.isFinite() -> "—"
                    hours < 1 -> "${(hours * 60).roundToInt()} 分钟"
                    hours < 48 -> "${info.str("avgIntervalHours")} 小时"
                    else -> "${(hours / 2.4).roundToInt() / 10.0} 天"
                }
                Label("平均每天 ${info.optDouble("perDay", 0.0).toBigDecimal().stripTrailingZeros().toPlainString()} · 间隔 $interval",
                    color = Muted, size = 12)
            }
        }
    }
    Label("每天几次", bold = true)
    Stacked(days.map { it.optInt("stool") to it.optInt("urine") })
    Line {
        Label(s.str("from").takeLast(5), Modifier.weight(1f), color = Muted, size = 12)
        Label(s.str("to").takeLast(5), color = Muted, size = 12)
    }
    Label("一天里的钟点", bold = true)
    Stacked((0..23).map { h -> s.obj("stool").arr("hours").optInt(h) to s.obj("urine").arr("hours").optInt(h) })
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("0 时","6 时","12 时","18 时","23 时").forEach { Label(it, size = 12,color = Muted) }
    }
    listOf("bristol" to bristol, "color" to colors).forEach { (key, items) ->
        val stool = key == "bristol"
        FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(if (stool) "大便形态" else "小便颜色", Modifier.align(Alignment.CenterVertically), bold = true)
            Label(if (stool) "（布里斯托分型，3–4 型最理想）" else "（浅黄到黄最常见；持续偏深多喝水）",
                Modifier.align(Alignment.CenterVertically), size = 13, color = Muted)
        }
        val n = s.arr(key)
        val max = (0..6).maxOf { n.optInt(it) }
        if(max==0) {
            Label(if(key=="color") "还没填过颜色" else "还没填过形态",color=Muted)
            return@forEach
        }
        items.forEachIndexed { i, name ->
            Line {
                if(key=="color") UrineSwatch(i)
                Label("${i+1}  $name", Modifier.weight(1.3f), size = 13)
                Box(Modifier.weight(1f).height(6.dp).background(LineColor)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(n.optInt(i)/max.toFloat())
                        .background(if (key=="bristol") MealInks[0] else MealInks[1]))
                }
                Num(n.optInt(i).toString(),size = 14)
            }
        }
    }
}

@Composable
private fun Stacked(data: List<Pair<Int,Int>>) {
    val max = (data.maxOfOrNull { it.first + it.second } ?: 0).coerceAtLeast(1)
    val stoolColor = MealInks[0]
    val urineColor = MealInks[1]
    Canvas(Modifier.fillMaxWidth().height(85.dp).semantics {
        contentDescription = data.joinToString("，") { "大便${it.first}次 小便${it.second}次" }
    }) {
        drawLine(LineColor, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        val dx = size.width / data.size.coerceAtLeast(1)
        data.forEachIndexed { i, (a,b) ->
            val h = size.height / max
            val left = dx*(i+0.12f)
            drawRect(stoolColor,Offset(left,size.height - a*h), Size(dx*.76f,a*h))
            drawRect(urineColor,Offset(left,size.height - (a+b)*h), Size(dx*.76f,b*h))
        }
    }
}

@Composable
private fun UrineSwatch(index:Int, size:Int = 19) {
    Box(Modifier.size(size.dp).background(UrineSwatches[index],CircleShape).border(1.dp,LineColor,CircleShape))
}

internal data class BowelDraft(
    val kind: String,
    val at: LocalDateTime,
    val bristolType: Int = 0,
    val urineColor: Int = 0,
    val note: String = "",
) {
    fun withKind(nextKind: String): BowelDraft =
        if (nextKind == kind || nextKind !in bowelKinds) this else copy(kind = nextKind)

    fun toggleBristol(value: Int): BowelDraft =
        if (value !in 1..bristol.size) this
        else copy(bristolType = if (bristolType == value) 0 else value)

    fun toggleColor(value: Int): BowelDraft =
        if (value !in 1..colors.size) this
        else copy(urineColor = if (urineColor == value) 0 else value)

    fun withNote(nextNote: String): BowelDraft = copy(note = nextNote.take(200))

    fun toPayload(): Obj = json(
        "occurredAt" to at.format(minuteFormat),
        "kind" to kind,
        "bristol" to (if (kind == "stool" && bristolType in 1..bristol.size) bristolType else null),
        "color" to (if (kind == "urine" && urineColor in 1..colors.size) urineColor else null),
        "note" to note.trim().ifBlank { null },
    )

    companion object {
        fun from(row: Obj): BowelDraft = BowelDraft(
            kind = row.getString("kind"),
            at = row.str("occurredAt").toMinute(),
            bristolType = row.optInt("bristol").takeIf { it in 1..bristol.size } ?: 0,
            urineColor = row.optInt("color").takeIf { it in 1..colors.size } ?: 0,
            note = row.str("note").take(200),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BowelEditor(app: FitApp, row: Obj, fresh: Boolean, done: () -> Unit) {
    val id = row.getLong("id")
    var draft by remember(id) { mutableStateOf(BowelDraft.from(row)) }
    var deleting by remember(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    val path = "/bowel/$id"
    val stool = draft.kind == "stool"
    val context = LocalContext.current
    val title = if (fresh) "已记一次${bowelKinds[row.str("kind")]}" else "编辑记录"
    Sheet(title, { if (!busy) done() }, footer = {
        Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BowelDangerButton("删除", enabled = !busy, modifier = Modifier.weight(1f)) {
                if (!busy) deleting = true
            }
            Box(Modifier.weight(2f)) {
                SaveAction(app, enabled = !busy) {
                    if (busy) return@SaveAction
                    if (draft.at.isAfter(LocalDateTime.now())) {
                        app.toast("时刻不能选未来")
                        return@SaveAction
                    }
                    busy = true
                    try {
                        app.put(path, draft.toPayload())
                        done()
                    } finally { busy = false }
                }
            }
        }
    }) {
        if (fresh) Label(if (stool) "可以改时刻、补形态和备注；不用改就直接关掉"
            else "可以改时刻、补颜色和备注；不用改就直接关掉", size = 13, color = Muted)
        BowelEditorGroup {
            Line(Modifier.heightIn(min = 48.dp)) {
                Label("类型", Modifier.weight(1f), color = Muted)
                val kinds = bowelKinds.keys.toList()
                Segments(bowelKinds.values.toList(), kinds.indexOf(draft.kind)) {
                    if (!busy) draft = draft.withKind(kinds[it])
                }
            }
            val at = draft.at
            BowelPickerRow("日期", at.toLocalDate().toString(), !busy) {
                DatePickerDialog(context, { _, y, m, d ->
                    if (!busy) draft = draft.copy(at = LocalDate.of(y, m + 1, d).atTime(at.toLocalTime()))
                }, at.year, at.monthValue - 1, at.dayOfMonth).apply {
                    datePicker.maxDate = System.currentTimeMillis()
                }.show()
            }
            BowelPickerRow("时刻", at.toLocalTime().toString().take(5), !busy) {
                TimePickerDialog(context, { _, h, m ->
                    if (!busy) draft = draft.copy(at = at.toLocalDate().atTime(h, m))
                }, at.hour, at.minute, true).show()
            }
        }
        BowelEditorGroup {
            Label(if (stool) "形态（选填，再点一下取消）" else "颜色（选填，再点一下取消）",
                Modifier.padding(top = 10.dp, bottom = 6.dp), size = 13, color = Muted)
            FlowRow(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (stool) bristol else colors).forEachIndexed { i, desc ->
                    val active = (if (stool) draft.bristolType else draft.urineColor) == i + 1
                    val type = if (stool) 0 else 1
                    BowelOptionChip(
                        label = if (stool) "${i + 1}  $desc" else desc,
                        selected = active, tint = MealTints[type], ink = MealInks[type], enabled = !busy,
                        leading = { if (!stool) UrineSwatch(i, 14) }
                    ) {
                        if (!busy) draft = if (stool) draft.toggleBristol(i + 1) else draft.toggleColor(i + 1)
                    }
                }
            }
        }
        BowelEditorGroup {
            Line(Modifier.heightIn(min = 48.dp)) {
                Label("备注", color = Muted)
                BasicTextField(draft.note, { draft = draft.withNote(it) }, Modifier.weight(1f),
                    enabled = !busy, singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 16.sp, color = Ink, textAlign = TextAlign.End),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.CenterEnd) {
                            if (draft.note.isEmpty()) Label("选填", color = Muted)
                            inner()
                        }
                    })
            }
        }
    }
    if (deleting) Confirm("移到回收站？", "30 天内可以恢复。", { deleting = false }, "移到回收站", true) {
        if (busy) return@Confirm
        deleting = false
        busy = true
        app.run { try { app.delete(path); done() } finally { busy = false } }
    }
}

@Composable
private fun BowelPickerRow(label: String, value: String, enabled: Boolean, open: () -> Unit) {
    HorizontalDivider(color = LineColor)
    Line(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, onClick = open)) {
        Label(label, Modifier.weight(1f), color = Muted)
        Label(value, size = 16)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = Muted)
    }
}

@Composable
private fun BowelEditorGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Surface, FitRound)
        .padding(horizontal = 14.dp, vertical = 2.dp), content = content)
}

@Composable
private fun BowelOptionChip(
    label: String,
    selected: Boolean,
    tint: Color,
    ink: Color,
    enabled: Boolean,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        Modifier.clip(CircleShape)
            .background(if (selected) tint else Tint)
            .then(if (selected) Modifier.border(1.dp, ink, CircleShape) else Modifier)
            .alpha(if (enabled) 1f else .6f)
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Label(label, size = 13, color = if (selected) ink else Ink, bold = selected)
    }
}

@Composable
private fun BowelDangerButton(
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.defaultMinSize(minHeight = ButtonHeight)
            .alpha(if (enabled) 1f else .48f)
            .clip(CircleShape)
            .background(Surface.copy(alpha = .5f))
            .border(1.dp, Danger.copy(alpha = .28f), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, color = Danger, bold = true)
    }
}
