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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.*
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeParseException

private const val BowelPageSize = 30

private val bowelKinds = mapOf("stool" to "大便", "urine" to "小便")
internal fun bowelEditTitle(fresh: Boolean, original: String, current: String): String = when {
    !fresh || current !in bowelKinds -> "编辑记录"
    current != original -> "改为${bowelKinds.getValue(current)}（待保存）"
    else -> "已记一次${bowelKinds.getValue(current)}"
}

private val bristol = listOf("一颗颗的硬球","结块的香肠状","有裂纹的香肠状","光滑的香肠状","边缘清楚的软团","糊状","水样")
private val colors = listOf("无色透明","浅黄","黄","深黄","琥珀","茶褐","红／粉")

@Composable
internal fun BowelPage(app: FitApp, arg: String) {
    BowelPage(app, arg, app::get) { kind -> app.post("/bowel", json("kind" to kind)) as Obj }
}

@Composable
internal fun BowelPage(app: FitApp, arg: String, get: suspend (String) -> Any?, add: suspend (String) -> Obj) {
    var adding by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Obj?>(null) }
    var ask by rememberSaveable { mutableStateOf(arg == "new") }
    var period by rememberSaveable { mutableIntStateOf(30) }
    var openAdded by remember { mutableStateOf(false) }
    val quick: (String) -> Unit = { kind ->
        if (!adding && edit == null) {
            adding = true
            openAdded = true
            ask = false
            app.run {
                try {
                    val row = add(kind)
                    if (openAdded && edit == null) edit = row
                    app.toast("已记一次${bowelKinds[kind]}")
                } finally { adding = false }
            }
        }
    }
    Page(app, "排便记录", restoreList = true) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            bowelKinds.forEach { (key, name) ->
                val type = if (key == "stool") 0 else 1
                Column(Modifier.weight(1f)
                    .fitClick(PressStyle.Card, enabled = !adding, role = Role.Button) { quick(key) }
                    .clip(FitRound).background(MealTints[type]).padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(name, size = 18, color = MealInks[type], bold = true)
                    Label("按现在记一次", size = 13, color = MealInks[type])
                }
            }
        }
        Glass {
            val periods = listOf(7, 30, 90)
            @Composable fun PeriodPicker() {
                Segments(periods.map { "$it 天" }, periods.indexOf(period), contrastSelection = true, slim = true) {
                    period = periods[it]
                }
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
                LoadLife(app, range to app.day, { get("/bowel/stats?days=$range") as Obj }) { stats ->
                    Column(Modifier.fillMaxWidth().onSizeChanged { chartHeight = it.height },
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BowelStats(stats)
                    }
                }
            }
        }
        BowelRecords(app, get) { item ->
            // 打开已有记录即取消自动弹出，即使用户在快捷请求返回前已关掉编辑表单。
            openAdded = false
            edit = item
        }
    }
    if (ask) Sheet("按现在记一次", { ask = false }) {
        bowelKinds.forEach { (k, v) -> Action(v,Modifier.fillMaxWidth()) { quick(k) } }
    }
    edit?.let { BowelEditor(app, it, openAdded) { edit = null } }
}

@Composable
internal fun BowelRecords(app: FitApp, get: suspend (String) -> Any? = app::get, open: (Obj) -> Unit) {
    var finished by remember(app.userId, app.epoch) { mutableStateOf(false) }
    Glass {
        Label("全部记录", bold = true)
        PagedRecords(app, "bowel", BowelPageSize, fetch = { offset ->
            (get("/bowel?limit=${BowelPageSize + 1}&offset=$offset") as Arr).objects()
        }, onWindowLoaded = { hasMore -> finished = !hasMore }) { rows ->
            if (rows.isEmpty()) Label("还没有记录，点上面的按钮记第一次。", color = Muted)
            else Column {
                rows.forEach { row ->
                    HorizontalDivider(color = LineColor)
                    BowelRecordRow(row) { open(row) }
                }
                if (finished) Text("共 ${rows.size} 条", Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    textAlign = TextAlign.Center, color = Muted, fontSize = 12.sp, fontFamily = Digits)
            }
        }
    }
}

@Composable
private fun BowelRecordRow(row: Obj, open: () -> Unit) {
    val kind = row.str("kind")
    val type = if (kind == "stool") 0 else 1
    val raw = row.str("occurredAt")
    val time = remember(raw) {
        try {
            val at = localTimestamp(raw)
            "${at.monthValue}月${at.dayOfMonth}日 ${at.toLocalTime().toString().take(5)}"
        } catch (_: DateTimeParseException) { "时间无效" }
    }
    val shape = row.optInt("bristol")
    val detail = listOfNotNull(
        bristol.getOrNull(shape - 1)?.let { "$shape 型 · $it" },
        colors.getOrNull(row.optInt("color") - 1),
        row.str("note").takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    Row(Modifier.fillMaxWidth().fitClick(role = Role.Button, onClick = open)
        .padding(horizontal = 2.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(bowelKinds[kind].orEmpty(), Modifier.background(MealTints[type], CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp), size = 12, color = MealInks[type], bold = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(time, color = Ink, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontFamily = Digits)
            if (detail.isNotEmpty()) Text(detail, color = Muted, fontSize = 12.sp, lineHeight = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FitIcon(Glyph.ChevronRight, Muted.copy(alpha = .78f), Modifier.size(16.dp).offset(x = 2.dp))
    }
}

@Composable
private fun BowelSummary(stats: Obj) {
    val style = FitType.detailNumber.copy(fontSize = 11.sp)
    val measurer = rememberTextMeasurer()
    val gap = 12.dp
    val summaries = bowelKinds.keys.map { key ->
        val info = stats.obj(key)
        val perDay = info.optDouble("perDay", 0.0).toBigDecimal().stripTrailingZeros().toPlainString()
        val hours = info.optDouble("avgIntervalHours")
        val interval = when {
            !hours.isFinite() -> "—"
            hours < 1 -> "${(hours * 60).roundToInt()} 分钟"
            hours < 48 -> "${info.str("avgIntervalHours")} 小时"
            else -> "${(hours / 2.4).roundToInt() / 10.0} 天"
        }
        "平均每天 $perDay" to "间隔 $interval"
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        val half = (constraints.maxWidth - with(LocalDensity.current) { gap.roundToPx() }) / 2
        fun width(text: String) = measurer.measure(text, style, softWrap = false).size.width
        // 两列一起换行，数字和单位留在同一句。若单个短语也放不下，改为上下排列。
        val stack = summaries.any { (daily, interval) -> width(daily) > half || width(interval) > half }
        val available = if (stack) constraints.maxWidth else half
        val split = summaries.any { (daily, interval) -> width("$daily · $interval") > available }
        @Composable fun summary(index: Int, modifier: Modifier) {
            val (key, name) = bowelKinds.entries.elementAt(index)
            val (daily, interval) = summaries[index]
            Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(MealInks[index], CircleShape))
                    Label(name, color = Muted, size = 13)
                }
                DisplayNum("${stats.obj(key).optInt("count")} 次")
                Text(if (split) "$daily\n$interval" else "$daily · $interval", color = Muted, style = style)
            }
        }
        if (stack) Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            summaries.indices.forEach { summary(it, Modifier.fillMaxWidth()) }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            summaries.indices.forEach { summary(it, Modifier.weight(1f)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BowelStats(s: Obj) {
    val days = s.arr("days").objects()
    BowelSummary(s)
    val axisHeight = with(LocalDensity.current) { 18.sp.toDp() }
    @Composable fun chart(title: String, plot: @Composable () -> Unit) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Label(title, bold = true)
            Spacer(Modifier.height(6.dp))
            plot()
        }
    }
    chart("每天几次") {
        Stacked(days.map { it.optInt("stool") to it.optInt("urine") })
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = axisHeight),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Label(s.str("from").takeLast(5), size = 12, color = Muted)
            Label(s.str("to").takeLast(5), size = 12, color = Muted)
        }
    }
    chart("一天里的钟点") {
        val stoolHours = s.obj("stool").arr("hours")
        val urineHours = s.obj("urine").arr("hours")
        HourlyBars((0..23).map { stoolHours.optInt(it) to urineHours.optInt(it) }, axisHeight)
    }

    // 两组共用列宽，条形长度分别按各组的最大次数计算。
    val shapes = bristol.indices.map { s.arr("bristol").optInt(it) }
    val shades = colors.indices.map { s.arr("color").optInt(it) }
    val digits = maxOf(shapes.max(), shades.max()).toString().length
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val leadWidth = 36.dp * scale
        val labelWidth = 100.dp * scale
        val countWidth = maxOf(24.dp, (digits * 10 + 4).dp) * scale
        val stacked = maxWidth < leadWidth + labelWidth + countWidth + 6.dp * 3 + 80.dp
        Column {
            listOf("bristol" to shapes, "color" to shades).forEachIndexed { section, (key, counts) ->
                val stool = section == 0
                val maximum = counts.max()
                FlowRow(Modifier.fillMaxWidth().padding(top = if (stool) 8.dp else 16.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Label(if (stool) "大便形态" else "小便颜色", Modifier.align(Alignment.CenterVertically),
                        size = 13, bold = true)
                    Label(if (stool) "（布里斯托分型，3–4 型最理想）" else "（浅黄到黄最常见；持续偏深多喝水）",
                        Modifier.align(Alignment.CenterVertically), size = 13, color = Muted)
                }
                if (maximum == 0) {
                    Label(if (stool) "还没填过形态" else "还没填过颜色", color = Muted)
                    return@forEachIndexed
                }
                counts.forEachIndexed { i, count ->
                    @Composable fun bar(modifier: Modifier) {
                        Box(modifier.height(7.dp).background(Tint, CircleShape).testTag("$key-track-$i")) {
                            if (count > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(count.toFloat() / maximum)
                                .background(MealInks[section], CircleShape).testTag("$key-fill-$i"))
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(leadWidth), contentAlignment = Alignment.Center) {
                            if (stool) Label("${i + 1} 型", Modifier.fillMaxWidth(), size = 12, bold = true)
                            else UrineSwatch(i, 14, ring = if (i < 2) FrostShadow.copy(alpha = .16f) else LineColor)
                        }
                        Label(if (stool) bristol[i] else colors[i], if (stacked) Modifier.weight(1f) else Modifier.width(labelWidth),
                            size = 12, color = Muted)
                        if (!stacked) bar(Modifier.weight(1f))
                        Box(Modifier.width(countWidth), contentAlignment = Alignment.CenterEnd) {
                            Num(count.toString(), size = 13)
                        }
                    }
                    if (stacked) bar(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun HourlyBars(data: List<Pair<Int, Int>>, axisHeight: Dp) {
    val ticks = listOf(0, 6, 12, 18, 23)
    Layout(modifier = Modifier.fillMaxWidth().testTag("bowel-hours"), content = {
        Stacked(data, hourly = true)
        ticks.forEach { Num(it.toString(), size = 12, color = Muted) }
    }) { items, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0)
        val labels = items.drop(1).map { it.measure(loose) }
        // 首尾数字可能比单个桶宽。给两侧留出同样的余量，避免把 23 点向前挤到 22 点下方。
        val edge = maxOf(labels.first().width, labels.last().width)
        val inset = kotlin.math.ceil((edge * data.size - width) / (2f * (data.size - 1))).toInt()
            .coerceIn(0, width / 2)
        val bars = items.first().measure(loose.copy(maxWidth = width - 2 * inset))
        val height = maxOf(axisHeight.roundToPx(), labels.maxOf { it.height })
        val top = bars.height + 4.dp.roundToPx()
        layout(width, top + height) {
            bars.place(inset, 0)
            labels.forEachIndexed { index, label ->
                val center = inset + bars.width * (ticks[index] + .5f) / data.size
                label.place((center - label.width / 2f).roundToInt(), top + (height - label.height) / 2)
            }
        }
    }
}

@Composable
private fun Stacked(data: List<Pair<Int,Int>>, hourly: Boolean = false) {
    val max = (data.maxOfOrNull { it.first + it.second } ?: 0).coerceAtLeast(1)
    val stoolColor = MealInks[0]
    val urineColor = MealInks[1].copy(alpha = .6f)
    Canvas(Modifier.fillMaxWidth().height(85.dp).semantics {
        contentDescription = data.mapIndexed { i, (stool, urine) ->
            (if (hourly) "$i 时 " else "") + "大便${stool}次 小便${urine}次"
        }.joinToString("，")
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
private fun UrineSwatch(index:Int, size:Int = 19, ring: Color = LineColor) {
    Box(Modifier.size(size.dp).background(UrineSwatches[index],CircleShape).border(1.dp,ring,CircleShape))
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
            at = localTimestamp(row.str("occurredAt")).withSecond(0).withNano(0),
            bristolType = row.optInt("bristol").takeIf { it in 1..bristol.size } ?: 0,
            urineColor = row.optInt("color").takeIf { it in 1..colors.size } ?: 0,
            note = row.str("note").take(200),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BowelEditor(
    app: FitApp, row: Obj, fresh: Boolean,
    update: suspend (String, Obj) -> Any? = app::put,
    remove: suspend (String) -> Any? = app::delete,
    done: () -> Unit
) {
    val id = row.getLong("id")
    val initial = remember(row) {
        try { BowelDraft.from(row) } catch (_: DateTimeParseException) { null }
    }
    if (initial == null) {
        Sheet("编辑记录", done) { Label("记录时间无效，请刷新后重试", color = Danger) }
        return
    }
    var draft by remember(id) { mutableStateOf<BowelDraft>(initial) }
    var deleting by remember(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    val path = "/bowel/$id"
    val stool = draft.kind == "stool"
    val context = LocalContext.current
    val title = bowelEditTitle(fresh, initial.kind, draft.kind)
    Sheet(title, done, canDismiss = { !busy }, footer = {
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
                        update(path, draft.toPayload())
                        done()
                    } finally { busy = false }
                }
            }
        }
    }) {
        if (fresh) {
            val field = if (stool) "形态" else "颜色"
            val hint = if (draft.kind == initial.kind) "不用改就直接关掉" else "保存后才会更改类型"
            Label("可以改时刻、补${field}和备注，$hint", size = 13, color = Muted)
        }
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
                BasicTextField(draft.note, { if (!busy) draft = draft.withNote(it) }, Modifier.weight(1f),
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
        app.run { try { remove(path); done() } finally { busy = false } }
    }
}

@Composable
private fun BowelPickerRow(label: String, value: String, enabled: Boolean, open: () -> Unit) {
    HorizontalDivider(color = LineColor)
    Line(Modifier.fillMaxWidth().heightIn(min = 48.dp).fitClick(enabled = enabled, onClick = open)) {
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
            .fitSelectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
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
            .fitClick(PressStyle.Scale, enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else .48f)
            .clip(CircleShape)
            .background(Surface.copy(alpha = .5f))
            .border(1.dp, Danger.copy(alpha = .28f), CircleShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, color = Danger, bold = true)
    }
}
