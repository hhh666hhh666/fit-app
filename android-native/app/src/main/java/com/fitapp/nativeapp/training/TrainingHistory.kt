@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun monthComparison(stats: Obj): String {
    val last = stats.optDouble("prevTotalVolume", 0.0)
    if (stats.optInt("prevCount") == 0 || last <= 0) return ""
    val difference = (stats.optDouble("totalVolume", 0.0) - last).roundToInt()
    val percent = (difference * 100.0 / last).roundToInt()
    return "比上月 ${if (percent >= 0) "+" else ""}$percent%（${if (difference >= 0) "+" else "−"}" +
        "${volumeText(abs(difference.toDouble()))} kg）"
}

internal fun parseSetDuration(value: String): Int? {
    if (value.isBlank()) return null
    val parts = value.trim().replace('：', ':').split(':')
    require(parts.size in 2..3 && parts.all { it.isNotEmpty() && it.all(Char::isDigit) } &&
        parts.drop(1).all { it.length == 2 && it.toInt() in 0..59 }) { "组用时请按 01:42 填写" }
    return parts.fold(0L) { acc, s ->
        val n = s.toIntOrNull()
        require(n != null && acc * 60 + n <= Int.MAX_VALUE) { "组用时过长" }
        acc * 60 + n
    }.toInt()
}

private fun historyMetric(entry: Obj) = when {
    entry.optBoolean("hasStrength") -> "总容量 ${volumeText(entry.optDouble("totalVolume", 0.0))} kg"
    entry.optInt("totalFloors") > 0 -> "总层数 ${volumeText(entry.optDouble("totalFloors"))} 层"
    else -> "—"
}

@Composable
internal fun LogSelectionHeader(
    count: Int, all: Boolean, busy: Boolean,
    onToggleAll: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit
) {
    @Composable fun button(text: String, modifier: Modifier, color: Color, enabled: Boolean, click: () -> Unit) {
        Box(modifier.heightIn(min = 48.dp).clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button) { if (enabled) click() },
            contentAlignment = Alignment.Center
        ) {
            Label(text, size = 13, bold = true, color = if (enabled) color else color.copy(alpha = .4f))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()
        .padding(start = PageGutter, end = PageGutter, top = 20.dp, bottom = 10.dp)) {
        // 根据可用宽度和字号换行，选择数量和全选文案变化时保持每个操作的位置。
        val stack = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.15f
        val label = "已选 $count 项"
        Column(Modifier.fillMaxWidth().glassFrame(if (stack) FitRound else CircleShape, FloatFrost)
            .padding(4.dp)) {
            if (stack) Label(label, Modifier.padding(start = 12.dp, top = 6.dp, bottom = 4.dp), size = 14, bold = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!stack) Label(label, Modifier.weight(1.8f).padding(start = 12.dp), size = 14, bold = true)
                button(if (all) "取消全选" else "全选", Modifier.weight(1.6f), Muted, !busy, onToggleAll)
                button("删除", Modifier.weight(1f), Danger, count > 0 && !busy, onDelete)
                button("取消", Modifier.weight(1f).background(Tint, CircleShape), Ink, !busy, onCancel)
            }
        }
    }
}

@Composable
internal fun TrainingLog(app: FitApp) {
    val now = YearMonth.from(app.day)
    var savedMonth by rememberSaveable { mutableStateOf("") }
    val month = if (savedMonth.isBlank()) now else YearMonth.parse(savedMonth)
    var ids by remember(app.userId, month) { mutableStateOf(emptySet<Long>()) }
    var selecting by remember(app.userId, month) { mutableStateOf(false) }
    val pages = remember(app.userId, month) { mutableStateMapOf<Int, Set<Long>>() }
    val loaded = pages.values.flatten().toSet()
    var amount by rememberSaveable(month) { mutableIntStateOf(50) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun change(next: YearMonth) {
        if (busy || next > now) return
        ids = emptySet()
        savedMonth = if (next == now) "" else next.toString()
        amount = 50
    }
    fun cancelSelection() {
        if (busy) return
        selecting = false
        ids = emptySet()
        confirm = false
    }
    LaunchedEffect(loaded) {
        if (!loaded.containsAll(ids)) {
            ids = ids.intersect(loaded)
            confirm = false
        }
    }
    BackHandler(selecting) { cancelSelection() }
    Page(app, "训练日志", restoreList = true, back = false, tabPage = true, showHeader = !selecting, dock = {
        if (selecting) LogSelectionHeader(
            ids.size, loaded.isNotEmpty() && ids.containsAll(loaded), busy,
            onToggleAll = { if (!busy) ids = ids.toggleScope(loaded) },
            onDelete = { if (!busy && ids.isNotEmpty()) confirm = true },
            onCancel = ::cancelSelection
        )
    }, actions = {
        Line(Modifier.glassFrame(CircleShape).padding(horizontal=6.dp)) {
            Label("‹",Modifier.clickable { change(month.minusMonths(1L)) }.padding(8.dp),size=20)
            Num("${month.year}年${month.monthValue}月",Modifier.clickable { change(now) },size=14)
            Label("›",Modifier.clickable(month<now) { change(month.plusMonths(1L)) }.padding(8.dp),
                size=20,color=if(month<now) Ink else LineColor)
        }
    }) {
        TrainingLoad(app, month, { app.get("/workouts/month-summary?month=$month") as Obj }, "月度汇总", clearOnError = true) { stats ->
            Glass(Modifier.padding(top = 5.dp)) {
                Line {
                    TrainingPair("本月训练", stats.str("count"), "次", Modifier.weight(1f))
                    val volume = stats.optDouble("totalVolume", 0.0)
                    TrainingPair("总容量", if (volume > 0) volumeText(volume) else "—",
                        if (volume > 0) "kg" else "", Modifier.weight(1f).padding(start = 4.dp))
                }
                if (stats.optInt("prevCount") > 0) {
                    val delta = stats.getInt("count") - stats.getInt("prevCount")
                    Label("比上月 ${if (delta >= 0) "+" else ""}$delta 次", color = Muted, size = 13)
                }
                monthComparison(stats).takeIf { it.isNotEmpty() }?.let { Label(it, size = 13, color = Muted) }
            }
        }
        repeat(amount / 50) { page ->
            val offset = page * 50
            TrainingLoad(app, "$month-$page", {
                (app.get("/workouts?limit=50&offset=$offset&month=$month") as Arr).objects()
            }, "训练记录", clearOnError = true) { rows ->
                DisposableEffect(pages, page, rows) {
                    pages[page] = rows.mapTo(mutableSetOf()) { it.getLong("id") }
                    onDispose { pages.remove(page) }
                }
                if (page == 0 && rows.isEmpty()) Glass { Label("这个月还没有训练记录", color = Muted) }
                if (rows.isNotEmpty()) Column(Modifier.fillMaxWidth().glassFrame()
                    .padding(horizontal = 16.dp, vertical = 2.dp)) {
                    rows.forEachIndexed { index, item ->
                        if (index > 0) androidx.compose.material3.HorizontalDivider(color = LineColor)
                        val id = item.getLong("id")
                        val toggle = {
                            if (!busy) {
                                selecting = true
                                ids = ids.toggleScope(setOf(id))
                            }
                        }
                        Column(Modifier.fillMaxWidth().combinedClickable(
                            onClick = { if (!selecting) app.go("detail", id) else toggle() },
                            onLongClick = toggle, onLongClickLabel = "多选训练记录"
                        ).padding(vertical = 16.dp)) {
                            val compact = compactForm()
                            val at = localTimestamp(item.getString("createdAt"))
                            val date = "${at.monthValue}月${at.dayOfMonth}日"
                            val time = "${at.toLocalTime().toString().take(5)} · 周${"一二三四五六日"[at.dayOfWeek.value-1]}"
                            val detail = listOf(item.str("firstExercise"), historyMetric(item))
                                .filter { it.isNotBlank() }.joinToString(" · ")
                            val duration = "${workoutMinutes(item.optInt("durationSec"))} 分钟"
                            val calories = if (item.isNull("calories")) null else "${item.str("calories")} 大卡"
                            Line {
                                if (selecting) Label(if (id in ids) "●" else "○", color = Accent)
                                if (!compact) Column(Modifier.width(82.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Num(date, size = 14)
                                    Label(time, size = 12, color = Muted)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (compact) Label("$date  $time", size = 12, color = Muted)
                                    Label(item.str("title"), bold = true, size = 16)
                                    Label(detail, size = 12, color = Muted)
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Label(duration, size = 12, color = Muted)
                                    if (calories != null) Label(calories, size = 12, color = Muted)
                                }
                            }
                        }
                    }
                }
                if (rows.size == 50 && offset+50 == amount) Chip("加载更多") { amount += 50 }
            }
        }
    }
    if (confirm) Confirm("删除训练记录", "删除选中的 ${ids.size} 条记录？会移到回收站，30 天内可恢复。",
        { confirm = false }, confirmText = "删除", destructive = true) {
        confirm = false
        if (!busy && ids.isNotEmpty()) {
            busy = true
            val selected = ids.toList()
            app.run {
                try {
                    app.post("/workouts/batch-delete", json("ids" to selected))
                    ids = emptySet()
                    selecting = false
                    amount = 50
                } finally { busy = false }
            }
        }
    }
}

private fun score(moves: List<Move>): String = when {
    moves.any { !it.cardio } -> {
        val volume = moves.filterNot { it.cardio }.sumOf { move -> move.sets.sumOf {
            (it.weight.toDoubleOrNull() ?: 0.0) * (it.reps.toIntOrNull() ?: 0)
        } }
        "${volumeText(volume)} kg"
    }
    moves.any { it.stairs } -> "${moves.filter { it.stairs }.sumOf { m -> m.sets.sumOf { it.floors.toIntOrNull() ?: 0 } }} 层"
    else -> "—"
}

@Composable
internal fun WorkoutDetail(app: FitApp, id: Long, summary: Boolean) {
    var edit by rememberSaveable(id) { mutableStateOf(false) }
    var cancel by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var heading by remember(id, retry) { mutableStateOf<Pair<String, String>?>(null) }
    var note by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var savedNote by remember(id) { mutableStateOf("") }
    fun finish() {
        if (busy) return
        val value = note
        if (value == null || value == savedNote) { app.home(); return }
        busy = true
        app.run {
            try {
                app.put("/workouts/$id/note", json("note" to value))
                app.home()
            } finally { busy = false }
        }
    }
    var leaving by remember { mutableStateOf(false) }
    fun back() {
        if (busy) return
        if (!edit) app.back() else {
            leaving = true
            cancel = true
        }
    }
    fun toggleEdit() {
        if (busy) return
        leaving = false
        if (edit) cancel = true else edit = true
    }
    BackHandler(edit) { back() }
    BackHandler(summary) { finish() }
    Page(app, if (summary) "训练完成" else "训练详情", back = !summary, onBack = ::back,
        showHeader = heading == null, dock = {
            heading?.let { (date, name) ->
                WorkoutDetailHeading(date, name, summary, edit, ::back) {
                    if (summary) IconButton(onClick = ::finish, enabled = !busy,
                        modifier = Modifier.size(44.dp).glassFrame(CircleShape, FloatFrost)) {
                        Icon(Icons.Rounded.Close, "关闭", tint = Ink)
                    } else Chip(if (edit) "取消" else "编辑", onClick = ::toggleEdit)
                }
            }
        }, actions = {
            if (!summary) Chip(if (edit) "取消" else "编辑", onClick = ::toggleEdit)
        }) {
        TrainingLoad(app, id to retry, { app.get("/workouts/$id") as Obj },
            if (summary) "训练已保存，汇总暂不可用" else "训练详情") { data ->
            val moves = data.arr("blocks").objects().map(Move::history)
            val created = localTimestamp(data.getString("createdAt"))
            val date = "${created.monthValue}月${created.dayOfMonth}日 ${created.toLocalTime().toString().take(5)}"
            SideEffect {
                heading = date to data.str("title")
                savedNote = data.str("note")
            }
            if (edit) {
                DetailForm(app, data, moves) { body ->
                    if (!busy) {
                        busy = true
                        app.run {
                            try {
                                app.put("/workouts/$id", body)
                                edit = false
                                retry++
                            } finally { busy = false }
                        }
                    }
                }
            } else {
                WorkoutDetailCards(data, moves, summary) { total ->
                    var base by remember(id) { mutableStateOf<Double?>(null) }
                    LaunchedEffect(id) {
                        app.run { base = app.readWorkout().takeIf { it.result == id }?.comparison }
                    }
                    base?.takeIf { it > 0 }?.let { prior ->
                        Label("比上次同计划 ${if (total >= prior) "+" else ""}${volumeText(total-prior)} kg", color = Muted)
                    }
                }
                if (summary) {
                    SummaryNoteField(
                        value = note ?: data.str("note"),
                        onChange = { note = it },
                        hint = "添加备注…",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp)
                    )
                    PageAction("完成", !busy) { finish() }
                } else {
                    Chip("删除记录") { remove = true }
                }
            }
        }
    }
    if (cancel) Confirm("放弃修改？", "未保存的修改将丢失。", { cancel = false }, "放弃", true) {
        cancel = false
        edit = false
        if (leaving) app.back()
    }
    if (remove) Confirm("删除这次训练？", "移入回收站，30 天内可恢复。", { remove = false }, "删除", true) {
        remove = false
        if (!busy) {
            busy = true
            app.run {
                try { app.delete("/workouts/$id"); app.back() } finally { busy = false }
            }
        }
    }
}

@Composable
internal fun WorkoutDetailHeading(
    date: String, name: String, summary: Boolean, edit: Boolean,
    onBack: () -> Unit, action: @Composable () -> Unit
) {
    val readOnly = !summary && !edit
    Line(Modifier.fillMaxWidth().padding(start = if (summary) 25.dp else 7.dp,
        end = PageGutter, top = if (readOnly) 22.dp else 18.dp, bottom = 12.dp)) {
        if (!summary) IconButton(onClick = onBack) {
            Icon(Icons.Rounded.ChevronLeft, "返回", tint = Ink)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (readOnly) 2.dp else 0.dp)) {
            Line {
                Label(date, size = 13, color = Muted)
                if (summary) {
                    Label("·", color = Muted)
                    androidx.compose.material3.Text(name, Modifier.weight(1f),
                        color = Muted, fontSize = 13.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            androidx.compose.material3.Text(if (summary) "训练完成" else name,
                fontSize = if (name.length > 14 && !summary) 21.sp else 30.sp,
                maxLines = 2, lineHeight = if (name.length > 14 && !summary) 28.sp else 36.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        action()
    }
}

@Composable
internal fun WorkoutDetailCards(
    data: Obj, moves: List<Move>, summary: Boolean, comparison: @Composable (Double) -> Unit
) {
    Glass(verticalInset = if (summary) 16.dp else 18.dp) {
        val strength = moves.any { !it.cardio }
        val total = data.optDouble("totalVolume", 0.0)
        Line(Modifier.fillMaxWidth()) {
            TrainingPair("时长", workoutClock(data.optInt("durationSec")), modifier = Modifier.weight(1.2f))
            TrainingPair("组数", moves.sumOf { it.sets.size }.toString(), modifier = Modifier.weight(.65f))
            TrainingPair(if (strength) "总容量" else if (moves.any { it.stairs }) "总层数" else "成绩",
                if (strength) volumeText(total) else score(moves), if (strength) "kg" else "", Modifier.weight(1.2f))
        }
        if (summary && strength) comparison(total)
        if (!summary) HistoryCalories(data.str("calories"))
        else if (!data.isNull("calories")) Label("本次消耗  ${data.str("calories")} 大卡", bold = true)
    }
    Glass(verticalInset = if (summary) 16.dp else CardInset) {
        if (summary) Line {
            Label("本次动作", Modifier.weight(1f), bold = true)
            Label("${moves.size} 项", size = 13, color = Muted)
        }
        moves.forEachIndexed { index, m ->
            if (index > 0) {
                if (summary) Spacer(Modifier.height(12.dp))
                else androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 7.5.dp), color = LineColor)
            }
            Line {
                Label(m.name, Modifier.weight(1f), bold = true)
                Label("${m.sets.size} 组 · ${score(listOf(m))}", size = 13, color = Muted)
            }
            if (summary) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.sets.forEach { set ->
                        val value = set.display(m.stairs).replace(" kg ×", " ×")
                        Num(if (set.pr) "$value PR" else value,
                            Modifier.background(if (set.pr) Wash else Tint, CircleShape)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            size = 14, color = if (set.pr) Deep else Ink)
                    }
                }
            } else HistoryReadSets(m)
        }
    }
    if (!summary && data.str("note").isNotEmpty()) Glass(verticalInset = CardInset) {
        Label("备注", bold = true)
        androidx.compose.material3.Text(data.str("note"), color = Ink, fontSize = 15.sp,
            lineHeight = 25.sp, style = androidx.compose.material3.LocalTextStyle.current.copy(
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
            ))
    }
}

@Composable
internal fun HistoryCalories(value: String) {
    androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 7.dp, bottom = 4.dp), color = LineColor)
    Line {
        Label("消耗", Modifier.weight(1f), size = 13, color = Muted)
        Num(value.ifBlank { "—" }, size = 16)
        if (value.isNotBlank()) Label("大卡", size = 13, color = Muted)
    }
}

@Composable
internal fun HistoryReadSets(move: Move) {
    val clocks = move.sets.map { it.seconds?.let(::workoutClock) }
    val measurer = rememberTextMeasurer()
    val style = androidx.compose.material3.LocalTextStyle.current.copy(
        fontFamily = Digits, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
    // 同一动作共用最宽的用时列。全部未填时，让成绩直接靠右。
    val clockWidth = clocks.filterNotNull().maxOfOrNull { measurer.measure(it, style).size.width }
        ?.let { with(LocalDensity.current) { it.toDp().coerceAtLeast(46.dp) } }
    val compact = compactForm()
    move.sets.forEachIndexed { index, set ->
        @Composable fun group() {
            Label("第 ${index + 1} 组", size = 13, color = Muted)
            if (set.pr) Label("PR", bold = true, color = Deep, size = 12)
        }
        Column {
            if (compact) Line { group() }
            Line(Modifier.heightIn(min = 28.dp)) {
                if (!compact) group()
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Num(set.display(move.stairs), size = 16, color = if (set.pr) Deep else Ink)
                }
                if (clockWidth != null) Box(Modifier.width(clockWidth), contentAlignment = Alignment.CenterEnd) {
                    clocks[index]?.let { Num(it, size = 13, color = Muted) }
                }
            }
        }
    }
}

internal fun limitNoteValue(incoming: TextFieldValue, maxLength: Int = 500): TextFieldValue {
    if (incoming.text.length <= maxLength) return incoming
    val end = if (maxLength > 0 && incoming.text[maxLength - 1].isHighSurrogate() &&
        incoming.text[maxLength].isLowSurrogate()) maxLength - 1 else maxLength
    val text = incoming.text.take(end)
    return TextFieldValue(
        text = text,
        selection = TextRange(
            incoming.selection.start.coerceIn(0, text.length),
            incoming.selection.end.coerceIn(0, text.length)
        ),
        composition = incoming.composition?.let {
            TextRange(
                it.start.coerceIn(0, text.length),
                it.end.coerceIn(0, text.length)
            )
        }
    )
}

@Composable
internal fun SummaryNoteField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "添加备注…",
    maxLength: Int = 500
) {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val pad = with(LocalDensity.current) { 12.dp.toPx() }
    var state by remember { mutableStateOf(TextFieldValue(value)) }
    val textFieldValue = if (state.text == value) state else state.copy(text = value, composition = null)
    SideEffect { if (state != textFieldValue) state = textFieldValue }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var pendingEdit by remember { mutableStateOf(false) }

    // 首次聚焦与选区移动由输入框处理。仅在文字变化后，等新排版就绪再露出整行。
    LaunchedEffect(bringIntoViewRequester, pad) {
        snapshotFlow {
            val result = layout
            if (!pendingEdit || result == null || result.layoutInput.text.text != state.text) null
            else result to state.selection.end
        }.collect { request ->
            if (request == null) return@collect
            withFrameNanos { }
            val (result, offset) = request
            if (!pendingEdit || layout !== result || state.text != result.layoutInput.text.text ||
                state.selection.end != offset) return@collect
            pendingEdit = false
            val line = result.getLineForOffset(offset)
            val caret = result.getCursorRect(offset)
            bringIntoViewRequester.bringIntoView(caret.copy(
                right = caret.left + 1f,
                top = result.getLineTop(line) - pad,
                bottom = result.getLineBottom(line) + pad
            ))
        }
    }

    BasicTextField(
        value = textFieldValue,
        onValueChange = { incoming ->
            val accepted = limitNoteValue(incoming, maxLength)
            val textChanged = accepted.text != value
            state = accepted
            if (textChanged) {
                pendingEdit = true
                onChange(accepted.text)
            }
        },
        modifier = modifier
            .defaultMinSize(minHeight = 46.dp)
            .onFocusChanged { if (!it.isFocused) pendingEdit = false }
            .background(Surface, FormRound)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        enabled = true,
        singleLine = false,
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
        onTextLayout = { layout = it },
        textStyle = androidx.compose.material3.LocalTextStyle.current.copy(
            color = Ink,
            fontSize = 16.sp,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal
        ),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (textFieldValue.text.isEmpty()) {
                    androidx.compose.material3.Text(
                        hint,
                        fontSize = 14.sp,
                        color = Muted,
                        maxLines = Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(Modifier.bringIntoViewRequester(bringIntoViewRequester)) {
                    inner()
                }
            }
        }
    )
}

@Composable
private fun HistoryInput(
    value: String, unit: String, hint: String, modifier: Modifier,
    keyboard: KeyboardType = KeyboardType.Number, change: (String) -> Unit
) {
    Row(modifier.heightIn(min = 36.dp).background(Surface, FormRound).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, change, Modifier.weight(1f).semantics { contentDescription = hint }
            .padding(vertical = 7.dp), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            textStyle = TextStyle(color = Ink, fontSize = 15.sp, fontFamily = Digits),
            decorationBox = { input ->
                Box {
                    if (value.isEmpty()) Label(hint, color = Muted, size = 12)
                    input()
                }
            })
        Label(unit, color = Muted, size = 12)
    }
}

@Composable
internal fun DetailForm(app: FitApp, data: Obj, original: List<Move>, save: (Obj) -> Unit) {
    var title by rememberSaveable { mutableStateOf(data.str("title")) }
    var note by rememberSaveable { mutableStateOf(data.str("note")) }
    var calories by rememberSaveable { mutableStateOf(data.str("calories")) }
    var moves by rememberSaveable(stateSaver = moveSaver) { mutableStateOf(original) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun validatedBlocks(): List<Obj>? = try {
        moves.map { move ->
            require(move.name.isNotBlank()) { "请填写动作名" }
            json("exerciseId" to move.id, "name" to move.name.trim(),
                "sets" to move.sets.map {
                    val row = if (it.durationEdit == null) it else it.copy(seconds = parseSetDuration(it.durationEdit))
                    row.payload(move.stairs)
                })
        }.also { error = "" }
    } catch (e: IllegalArgumentException) {
        error = e.message ?: "请核对每组数据"
        null
    }
    fun updateMoves(next: List<Move>) {
        moves = next
        if (error.isNotEmpty()) validatedBlocks()
    }
    Glass(verticalInset = 14.dp) {
        Label("标题", size = 12, color = Muted)
        Field(title, { title = it.take(64) }, "训练标题", Modifier.fillMaxWidth())
    }
    val compact = compactForm()
    Glass {
        val metric = when {
            moves.any { !it.cardio } -> "总容量"
            moves.any { it.stairs } -> "总层数"
            else -> "成绩"
        }
        Line {
            TrainingPair("时长", workoutClock(data.optInt("durationSec")), modifier = Modifier.weight(1.2f))
            TrainingPair("组数", moves.sumOf { it.sets.size }.toString(), "组", Modifier.weight(.8f))
            if (!compact) TrainingPair(metric, score(moves), modifier = Modifier.weight(1.3f))
        }
        if (compact) TrainingPair(metric, score(moves))
        androidx.compose.material3.HorizontalDivider(color = LineColor)
        Line {
            Label("消耗", Modifier.weight(1f), size = 13, color = Muted)
            HistoryInput(calories, "大卡", "未填", Modifier.width(140.dp)) {
                calories = it.filter(Char::isDigit).take(5)
            }
        }
    }
    moves.forEachIndexed { i, move ->
        fun apply(m: Move) { updateMoves(moves.changing(i, m)) }
        Glass(verticalInset = 14.dp) {
            Line {
                BasicTextField(move.name, { apply(move.copy(name = it.take(64))) },
                    Modifier.weight(1f).semantics { contentDescription = "动作名" },
                    singleLine = true, textStyle = TextStyle(color = Ink, fontSize = 15.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                    decorationBox = { input ->
                        Box {
                            if (move.name.isEmpty()) Label("动作名", color = Muted)
                            input()
                        }
                    })
                Label("${move.sets.size} 组 · ${score(listOf(move))}", size = 12, color = Muted)
                if (moves.size > 1) Label("移除", Modifier.clickable {
                    updateMoves(moves.filterIndexed { n, _ -> n != i })
                }.padding(vertical = 4.dp), size = 12, color = Danger)
            }
            move.sets.forEachIndexed { j, row ->
                fun change(s: Lift) { apply(move.copy(sets = move.sets.changing(j, s))) }
                androidx.compose.material3.HorizontalDivider(color = LineColor)
                @Composable fun values() {
                    Line {
                        if (move.stairs) HistoryInput(row.floors, "层", "层数", Modifier.weight(1f)) {
                            change(row.copy(floors = it))
                        } else {
                            HistoryInput(row.weight, "kg", "重量", Modifier.weight(1f), KeyboardType.Decimal) {
                                change(row.copy(weight = it))
                            }
                            Label("×", color = Muted, size = 12)
                            HistoryInput(row.reps, "次", "次数", Modifier.weight(1f)) {
                                change(row.copy(reps = it))
                            }
                        }
                    }
                }
                Line {
                    Label("第 ${j + 1} 组", if (compact) Modifier.weight(1f) else Modifier.widthIn(min = 52.dp),
                        size = 13, color = Muted)
                    if (!compact) Box(Modifier.weight(1f)) { values() }
                    IconButton(onClick = {
                        apply(move.copy(sets = move.sets.filterIndexed { n, _ -> n != j }))
                    }, enabled = move.sets.size > 1, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, "删除第 ${j + 1} 组", Modifier.size(16.dp),
                            tint = if (move.sets.size > 1) Muted else LineColor)
                    }
                }
                if (compact) values()
                Line {
                    Label("用时", Modifier.widthIn(min = 52.dp), size = 13, color = Muted)
                    HistoryInput(row.durationEdit ?: row.seconds?.let(::workoutClock).orEmpty(),
                        "分:秒", "01:42", Modifier.weight(1f), KeyboardType.Text) {
                        change(row.copy(durationEdit = it))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(FormRound).border(1.dp, LineColor, FormRound)
                .clickable { apply(move.copy(sets = move.sets + (move.sets.lastOrNull()?.reset() ?: Lift()))) },
                contentAlignment = Alignment.Center) { Label("＋ 加一组", size = 14) }
        }
    }
    Chip("＋ 添加动作") { pending = true }
    if (pending) ExercisePicker(app, { pending = false }) { m ->
        pending = false
        if (moves.any { it.id == m.id }) app.toast("动作已存在") else updateMoves(moves + m)
    }
    Field(note, { note = it.take(500) }, "添加备注…", singleLine = false)
    PageBottom {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (error.isNotBlank()) Label(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                size = 13, color = Danger)
            Action("保存修改", Modifier.fillMaxWidth(), title.isNotBlank() && moves.isNotEmpty()) {
                val blocks = validatedBlocks() ?: return@Action
                save(json("title" to title.trim(), "note" to note, "calories" to calories.toIntOrNull(), "blocks" to blocks))
            }
        }
    }
}
