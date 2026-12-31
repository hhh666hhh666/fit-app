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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive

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
        parts.drop(1).all { it.length in 1..2 && it.toInt() in 0..59 }) { "组用时请按 01:42 填写" }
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

private const val LogPageSize = 50

// 一次只追加当前 offset。并发插入会把前页最后一条推到下一页，去重不能改变服务端偏移。
internal class WorkoutLogRows(
    val rows: List<Obj> = emptyList(), val offset: Int = 0, val ended: Boolean = false
) {
    val ids = rows.mapTo(linkedSetOf()) { it.getLong("id") }

    fun append(page: List<Obj>): WorkoutLogRows {
        val added = page.filter { item ->
            val id = item.getLong("id")
            require(id > 0) { "记录编号无效" }
            localTimestamp(item.getString("createdAt"))
            id !in ids
        }.distinctBy { it.getLong("id") }
        require(page.size < LogPageSize || added.isNotEmpty()) { "记录列表已变化，请下拉刷新" }
        return WorkoutLogRows(rows + added, offset + page.size, page.size < LogPageSize)
    }

    fun canDelete(confirmed: Set<Long>, selection: Set<Long>) =
        confirmed.isNotEmpty() && confirmed == selection && ids.containsAll(confirmed)
}

private class LogFrame {
    var revision = -1
    var rows: WorkoutLogRows? = null
}

// 只在相邻的手动刷新中保留画面。换月、换账号或中间发生写入时不能沿用旧记录。
@Composable
internal fun rememberLogPreview(
    owner: Long, month: YearMonth, revision: Int, pullRevision: Int, records: WorkoutLogRows, loading: Boolean
): WorkoutLogRows? {
    val last = remember(owner, month) { LogFrame() }
    // 读完已浏览的所有页或失败后即释放预览。同一轮的重试和追加不能再次切回旧列表。
    val preview = remember(last, revision, pullRevision, loading) {
        if (loading && revision == pullRevision && last.revision == revision - 1) last.rows else null
    }
    SideEffect {
        last.revision = revision
        last.rows = preview ?: records.takeIf { it.ended || it.offset > 0 }
    }
    return preview
}

@Composable
internal fun LogSelectionHeader(
    count: Int, all: Boolean, busy: Boolean,
    onToggleAll: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit
) {
    @Composable fun button(
        text: String, modifier: Modifier, color: Color, enabled: Boolean, click: () -> Unit, filled: Boolean = false
    ) {
        val press = if (filled) PressStyle.Scale else PressStyle.Text
        Box(modifier.heightIn(min = 48.dp)
            .fitClick(press, enabled = enabled, role = Role.Button) { if (enabled) click() }
            .then(if (filled) Modifier.background(Tint, CircleShape) else Modifier).clip(CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Label(text, size = 13, bold = true, color = if (enabled) color else color.copy(alpha = .4f))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()
        .padding(start = PageGutter, end = PageGutter, top = 20.dp, bottom = 10.dp)) {
        // 根据可用宽度和字号换行，选择数量和全选文案变化时保持每个操作的位置。
        val scale = LocalDensity.current.fontScale
        val stack = maxWidth < 320.dp || scale > 1.15f
        val label = "已选 $count 项"
        Column(Modifier.fillMaxWidth().glassFrame(if (stack) FitRound else CircleShape, FloatFrost)
            .padding(4.dp)) {
            if (stack) Label(label, Modifier.padding(start = 12.dp, top = 6.dp, bottom = 4.dp), size = 14, bold = true)
            val controls = if (stack) Modifier.align(Alignment.End).width(194.dp * scale.coerceAtLeast(1f))
                else Modifier.fillMaxWidth()
            Row(controls, horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!stack) Label(label, Modifier.weight(1f).padding(start = 12.dp), size = 14, bold = true)
                button(if (all) "取消全选" else "全选", if (stack) Modifier.weight(1.6f) else Modifier.width(78.dp), Muted, !busy, onToggleAll)
                button("删除", if (stack) Modifier.weight(1f) else Modifier.width(52.dp), Danger, count > 0 && !busy, onDelete)
                button("取消", if (stack) Modifier.weight(1f) else Modifier.width(52.dp), Ink, !busy, onCancel, filled = true)
            }
        }
    }
}

private fun Modifier.historyPill() = glassShadow(CircleShape, floating = false)
    .background(Frost, CircleShape).border(.5.dp, FrostEdge, CircleShape).clip(CircleShape)

@Composable
internal fun LogMonthPicker(month: YearMonth, now: YearMonth, change: (YearMonth) -> Unit) {
    Row(Modifier.historyPill().padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(CircleShape).fitClick(PressStyle.Scale, role = Role.Button) { change(month.minusMonths(1L)) },
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.ChevronLeft, "上个月", Modifier.size(22.dp), tint = Ink)
        }
        Num("${month.year}年${month.monthValue}月", Modifier.fitClick(press = PressStyle.Text, role = Role.Button) { change(now) }
            .padding(horizontal = 2.dp), size = 14)
        Box(Modifier.size(34.dp).clip(CircleShape).fitClick(PressStyle.Scale, enabled = month < now, role = Role.Button) {
            change(month.plusMonths(1L))
        }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.ChevronRight, "下个月", Modifier.size(22.dp),
                tint = if (month < now) Ink else Ink.copy(alpha = .25f))
        }
    }
}

@Composable
internal fun TrainingLog(app: FitApp) {
    val now = YearMonth.from(app.day)
    var savedMonth by rememberSaveable { mutableStateOf("") }
    val month = if (savedMonth.isBlank()) now else YearMonth.parse(savedMonth)
    val owner = app.userId
    val revision = app.revision
    var ids by remember(owner, month) { mutableStateOf(emptySet<Long>()) }
    var selecting by remember(owner, month) { mutableStateOf(false) }
    var amount by rememberSaveable(owner, month) { mutableIntStateOf(LogPageSize) }
    var records by remember(owner, month, revision) { mutableStateOf(WorkoutLogRows()) }
    var error by remember(owner, month, revision) { mutableStateOf<String?>(null) }
    var confirm by remember(owner, month, revision) { mutableStateOf<Set<Long>?>(null) }
    var busy by remember(owner, month) { mutableStateOf(false) }
    val loading = !records.ended && records.offset < amount && error == null
    val preview = rememberLogPreview(owner, month, revision, app.pullRevision, records, loading)
    val shown = preview ?: records
    val loaded = records.ids
    val visibleIds = ids.intersect(shown.ids)
    fun rowEnabled() = !busy && preview == null && !(loading && selecting) &&
        owner == app.userId && revision == app.revision
    fun change(next: YearMonth) {
        if (busy || next > now || next == month) return
        ids = emptySet()
        savedMonth = if (next == now) "" else next.toString()
        amount = LogPageSize
    }
    fun cancelSelection() {
        if (busy) return
        selecting = false
        ids = emptySet()
        confirm = null
    }
    // 刷新时等所有曾看过的页重读完，再剔除已不存在或未能核实的选择。
    LaunchedEffect(records, loading) {
        if (!loading && !loaded.containsAll(ids)) ids = ids.intersect(loaded)
    }
    BackHandler(selecting) { cancelSelection() }
    Page(app, "训练日志", restoreList = true, back = false, tabPage = true, headerGap = 4.dp,
        contentBottom = 20.dp, showHeader = !selecting, dock = {
        if (selecting) LogSelectionHeader(
            visibleIds.size, shown.ids.isNotEmpty() && visibleIds.containsAll(shown.ids), busy || loading,
            onToggleAll = { if (!busy && !loading) ids = visibleIds.toggleScope(loaded) },
            onDelete = { if (!busy && !loading && visibleIds.isNotEmpty()) confirm = visibleIds },
            onCancel = ::cancelSelection
        )
    }, actions = {
        LogMonthPicker(month, now, ::change)
    }) {
        TrainingLoad(app, month, { app.get("/workouts/month-summary?month=$month") as Obj }, "月度汇总", clearOnError = true) { stats ->
            LogMonthSummary(stats)
        }
        Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = 14.dp, vertical = 2.dp)) {
            shown.rows.forEachIndexed { index, item ->
                if (index > 0) androidx.compose.material3.HorizontalDivider(color = LineColor)
                val id = item.getLong("id")
                val toggle = {
                    if (rowEnabled()) {
                        selecting = true
                        ids = ids.toggleScope(setOf(id))
                    }
                }
                val selectedRow = id in visibleIds
                Column(Modifier.fillMaxWidth()
                    .then(if (selecting) key(id) {
                        Modifier.semantics { selected = selectedRow }.selectionTint(selectedRow, shape = FormRound)
                    } else Modifier)
                    .fitCombinedClick(
                        enabled = rowEnabled(),
                        onClick = { if (selecting) toggle() else if (rowEnabled()) app.go("detail", id) },
                        onLongClick = toggle, onLongClickLabel = "多选训练记录"
                    ).padding(horizontal = if (selecting) 4.dp else 0.dp, vertical = 14.dp)) {
                    val compact = compactForm()
                    val at = localTimestamp(item.getString("createdAt"))
                    val date = "${at.monthValue}月${at.dayOfMonth}日"
                    val time = "${at.toLocalTime().toString().take(5)} · 周${"一二三四五六日"[at.dayOfWeek.value-1]}"
                    val detail = listOf(item.str("firstExercise"), historyMetric(item))
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    val duration = "${workoutMinutes(item.optInt("durationSec"))} 分钟"
                    val calories = if (item.isNull("calories")) null else "${item.str("calories")} 大卡"
                    Line {
                        if (selecting) {
                            Box(Modifier.size(21.dp).then(
                                if (selectedRow) Modifier.background(Accent, CircleShape)
                                else Modifier.border(1.dp, Muted, CircleShape)
                            ), contentAlignment = Alignment.Center) {
                                if (selectedRow) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = Surface)
                            }
                        }
                        if (!compact) Column(Modifier.width(if (selecting) 74.dp else 82.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
            if (loading) {
                LoadingListSection()
                val base = records
                LaunchedEffect(owner, month, revision, base) {
                    fun current() = isActive && owner == app.userId && revision == app.revision && records === base
                    try {
                        val path = "/workouts?limit=$LogPageSize&offset=${base.offset}&month=$month"
                        val page = (app.get(path) as Arr).objects()
                        if (current()) records = base.append(page)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (current()) error = e.message ?: "加载失败"
                    }
                }
            }
            when {
                loading && preview == null -> Label("加载中…", Modifier.padding(vertical = 12.dp), color = Muted)
                error != null -> Line(Modifier.padding(vertical = 10.dp)) {
                    Label("训练记录 · $error", Modifier.weight(1f), color = Muted)
                    Chip("重试") { if (!busy) error = null }
                }
                shown.rows.isEmpty() -> Line(Modifier.padding(vertical = 16.dp)) {
                    Label("${month.year}年${month.monthValue}月还没有训练记录", Modifier.weight(1f), color = Muted)
                    if (month != now) Chip("回本月") { change(now) }
                }
                !loading && !records.ended -> LoadMoreAtBottom {
                    if (records.offset == amount && !busy) amount += LogPageSize
                }
            }
        }
    }
    val pending = confirm
    if (pending != null) Confirm("删除训练记录", "删除选中的 ${pending.size} 条记录？会移到回收站，30 天内可恢复。",
        { confirm = null }, confirmText = "删除", destructive = true) {
        confirm = null
        if (!busy && !loading && records.canDelete(pending, ids)) {
            busy = true
            app.run {
                try {
                    if (owner != app.userId || revision != app.revision) return@run
                    app.post("/workouts/batch-delete", json("ids" to pending.toList()))
                    ids = emptySet()
                    selecting = false
                    amount = LogPageSize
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
    var focusNote by remember { mutableStateOf(false) }
    var discardOversize by remember { mutableStateOf(false) }
    var savedNote by remember(id) { mutableStateOf("") }
    fun finish() {
        if (busy) return
        val value = note
        if (value == null || value == savedNote) { app.home(); return }
        if (value.length > WorkoutNoteLimit) {
            discardOversize = true
            return
        }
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
        focusNote = false
        if (edit) cancel = true else edit = true
    }
    BackHandler(edit) { back() }
    BackHandler(summary) { finish() }
    Page(app, if (summary) "训练完成" else "训练详情", back = !summary, onBack = ::back,
        showHeader = heading == null, dock = {
            heading?.let { (date, name) ->
                WorkoutDetailHeading(date, name, summary, edit, ::back, backEnabled = !busy) {
                    if (summary) SummaryClose(!busy, ::finish)
                    else if (edit) Chip("取消", enabled = !busy, onClick = ::toggleEdit)
                    else HistoryEditButton(::toggleEdit)
                }
            }
        }, actions = {
            if (!summary) Chip(if (edit) "取消" else "编辑", enabled = !busy, onClick = ::toggleEdit)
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
                DetailForm(app, data, moves, focusNote = focusNote, saving = { busy }) { body ->
                    if (edit && !busy && !cancel) {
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
                        Label("比上次同计划 ${if (total >= prior) "+" else ""}${volumeText(total-prior)} kg",
                            Modifier.padding(horizontal = CardInset), color = Muted)
                    }
                }
                if (summary) {
                    val value = note ?: data.str("note")
                    SummaryNoteField(
                        value = value, onChange = { note = it }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp)
                    )
                    PageBottom {
                        Column {
                            NoteLimitWarning(value)
                            Action("完成", Modifier.fillMaxWidth(), enabled = !busy && value.length <= WorkoutNoteLimit,
                                labelSize = 16, labelWeight = FontWeight.ExtraBold, onClick = ::finish)
                        }
                    }
                } else {
                    if (data.str("note").isBlank()) Glass(onClick = {
                        if (!busy) {
                            focusNote = true
                            edit = true
                        }
                    }) { Label("＋ 添加备注", color = Muted) }
                    Chip("删除记录") { if (!busy) remove = true }
                }
            }
        }
    }
    if (discardOversize) Confirm("备注超过上限", "离开后，本次备注修改将丢失。训练记录已保存。",
        { discardOversize = false }, "放弃备注", true, "继续编辑") { app.home() }
    if (cancel) Confirm("放弃修改？", "未保存的修改将丢失。", { cancel = false }, "放弃修改", true, "继续编辑") {
        cancel = false
        edit = false
        if (leaving) app.back()
    }
    if (remove && heading != null) Confirm("删除这次训练？",
        "${heading?.first} 的「${heading?.second}」将移入回收站，30 天内可在回收站恢复。",
        { remove = false }, "删除", true) {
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
internal fun SummaryClose(enabled: Boolean, onClose: () -> Unit) {
    IconButton(onClick = onClose, enabled = enabled, modifier = Modifier.size(39.dp).historyPill()) {
        Icon(Icons.Rounded.Close, "关闭", Modifier.size(21.dp), tint = Ink)
    }
}

@Composable
internal fun HistoryEditButton(edit: () -> Unit) {
    Box(Modifier.fitClick(PressStyle.Scale, role = Role.Button, onClick = edit).historyPill()
        .padding(horizontal = 14.dp, vertical = 9.dp)) {
        Label("编辑", size = 14, bold = true)
    }
}

@Composable
internal fun WorkoutDetailHeading(
    date: String, name: String, summary: Boolean, edit: Boolean,
    onBack: () -> Unit, backEnabled: Boolean = true, action: @Composable () -> Unit
) {
    if (!summary && !edit) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(date, Modifier.padding(start = 48.dp), size = 13, color = Muted)
            Line(Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.ChevronLeft, "返回", Modifier.size(27.dp), tint = Ink)
                }
                androidx.compose.material3.Text(name, Modifier.weight(1f).heightIn(min = 40.dp), color = Ink,
                    fontSize = if (name.length > 14) 21.sp else 31.sp, letterSpacing = .3.sp,
                    maxLines = 2, lineHeight = if (name.length > 14) 28.sp else 40.sp,
                    fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis)
                action()
            }
        }
        return
    }
    Line(Modifier.fillMaxWidth().padding(start = if (summary) 25.dp else 7.dp,
        end = if (summary) 24.dp else PageGutter, top = 18.dp, bottom = 12.dp)) {
        if (!summary) IconButton(onClick = onBack, enabled = backEnabled) {
            Icon(Icons.Rounded.ChevronLeft, "返回", tint = Ink)
        }
        Column(Modifier.weight(1f)) {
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
        if (summary) Box(Modifier.align(Alignment.Top).padding(top = 3.dp)) { action() }
        else action()
    }
}

@Composable
internal fun WorkoutDetailCards(
    data: Obj, moves: List<Move>, summary: Boolean, comparison: @Composable (Double) -> Unit
) {
    Column(Modifier.fillMaxWidth().glassFrame().padding(vertical = if (summary) 16.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val strength = moves.any { !it.cardio }
        val total = data.optDouble("totalVolume", 0.0)
        val result = when {
            strength -> HistoryMetric("总容量", volumeText(total), "kg")
            moves.any { it.stairs } -> HistoryMetric("总层数", score(moves).removeSuffix(" 层"), "层")
            else -> HistoryMetric("成绩", "—")
        }
        HistoryMetrics(listOf(
            HistoryMetric("时长", workoutClock(data.optInt("durationSec"))),
            HistoryMetric("组数", moves.sumOf { it.sets.size }.toString(), "组"),
            result
        ), centered = true, summary = summary)
        if (summary && strength) comparison(total)
        if (!summary) Column(Modifier.padding(horizontal = CardInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HistoryCalories(data.str("calories"))
        } else if (!data.isNull("calories")) SummaryCalories(data.str("calories"))
    }
    if (summary) SummaryMoves(moves)
    else Glass(verticalInset = CardInset) {
        moves.forEachIndexed { index, m ->
            if (index > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 7.5.dp), color = LineColor)
            Line {
                Label(m.name, Modifier.weight(1f), bold = true)
                Label("${m.sets.size} 组 · ${score(listOf(m))}", size = 13, color = Muted)
            }
            HistoryReadSets(m)
        }
    }
    if (!summary && data.str("note").isNotBlank()) Glass(verticalInset = CardInset) {
        Label("备注", bold = true)
        androidx.compose.material3.Text(data.str("note"), color = Ink, fontSize = 15.sp,
            lineHeight = 25.sp, style = androidx.compose.material3.LocalTextStyle.current.copy(
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
            ))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryMoves(moves: List<Move>) {
    Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = 18.dp).padding(top = 14.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            androidx.compose.material3.Text("本次动作", Modifier.weight(1f).alignByBaseline(),
                style = FitType.sectionTitle, color = Ink, fontWeight = FontWeight.ExtraBold)
            Num("${moves.size} 项", Modifier.alignByBaseline(), size = 13, color = Muted)
        }
        moves.forEachIndexed { index, move ->
            if (index > 0) androidx.compose.material3.HorizontalDivider(color = LineColor, thickness = .5.dp)
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Line {
                    Label(move.name, Modifier.weight(1f), size = 15, bold = true)
                    Num("${move.sets.size} 组 · ${score(listOf(move))}", size = 13, color = Muted)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    move.sets.forEach { set ->
                        Row(Modifier.background(if (set.pr) Wash else Tint, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Num(set.display(move.stairs).replace(" kg ×", " ×"), size = 13,
                                color = if (set.pr) Deep else Ink)
                            if (set.pr) Label("PR", size = 11, color = Deep, bold = true)
                        }
                    }
                }
            }
        }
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
            if (set.pr) Label("PR", Modifier.background(Wash, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp),
                bold = true, color = Deep, size = 12)
        }
        Column {
            if (compact) Line { group() }
            Line(Modifier.heightIn(min = 28.dp)) {
                if (!compact) group()
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Num(set.display(move.stairs), size = 15, color = if (set.pr) Deep else Ink)
                }
                if (clockWidth != null) Box(Modifier.width(clockWidth), contentAlignment = Alignment.CenterEnd) {
                    clocks[index]?.let { Num(it, size = 13, color = Muted) }
                }
            }
        }
    }
}

// The API validates a Java String length. Use the same UTF-16 count without cutting an entered emoji.
internal const val WorkoutNoteLimit = 500

@Composable
internal fun NoteLimitWarning(value: String) {
    if (value.length > WorkoutNoteLimit) {
        Label("备注超过 $WorkoutNoteLimit 字，请减少 ${value.length - WorkoutNoteLimit} 字",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = 6.dp), size = 13, color = Danger)
    }
}

@Composable
internal fun SummaryNoteField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "添加备注…",
    enabled: Boolean = true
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
            val textChanged = incoming.text != value
            state = incoming
            if (textChanged) {
                pendingEdit = true
                onChange(incoming.text)
            }
        },
        modifier = modifier
            .defaultMinSize(minHeight = 46.dp)
            .onFocusChanged { if (!it.isFocused) pendingEdit = false }
            .glassFrame()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        enabled = enabled,
        singleLine = false,
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
        onTextLayout = { layout = it },
        textStyle = androidx.compose.material3.LocalTextStyle.current.copy(
            color = Ink,
            fontSize = 15.sp,
            lineHeight = 25.sp,
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal
        ),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.TopStart) {
                if (textFieldValue.text.isEmpty()) {
                    androidx.compose.material3.Text(
                        hint,
                        fontSize = 15.sp, lineHeight = 25.sp,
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
    if (value.isNotEmpty()) Label("${value.length} / $WorkoutNoteLimit", Modifier.padding(horizontal = 4.dp),
        size = 12, color = if (value.length > WorkoutNoteLimit) Danger else Muted)
}

@Composable
private fun HistoryInput(
    value: String, unit: String, hint: String, modifier: Modifier,
    enabled: Boolean, keyboard: KeyboardType = KeyboardType.Number, change: (String) -> Unit
) {
    Row(modifier.heightIn(min = 36.dp).background(Surface, FormRound).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, change, Modifier.weight(1f).semantics { contentDescription = hint }
            .padding(vertical = 7.dp), enabled = enabled, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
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
internal fun DetailForm(
    app: FitApp, data: Obj, original: List<Move>, focusNote: Boolean = false,
    saving: () -> Boolean = { false }, save: (Obj) -> Unit
) {
    // 控件在重组后禁用。回调还要读取当前状态，拦住点击保存后同一帧送达的输入。
    val editable = !saving()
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
        if (saving()) return
        moves = next
        if (error.isNotEmpty()) validatedBlocks()
    }
    Glass(verticalInset = 14.dp) {
        Label("标题 · 仅修改本次训练，不改变计划", size = 12, color = Muted)
        Field(title, { if (!saving()) title = it.take(64) }, "训练标题", Modifier.fillMaxWidth(), enabled = editable)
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
            HistoryInput(calories, "大卡", "未填", Modifier.width(140.dp), editable) {
                if (!saving()) calories = it.filter(Char::isDigit).take(5)
            }
        }
    }
    moves.forEachIndexed { i, move ->
        fun apply(m: Move) { updateMoves(moves.changing(i, m)) }
        Glass(verticalInset = 14.dp) {
            Line {
                BasicTextField(move.name, { apply(move.copy(name = it.take(64))) },
                    Modifier.weight(1f).semantics { contentDescription = "动作名" },
                    enabled = editable, singleLine = true, textStyle = TextStyle(color = Ink, fontSize = 15.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                    decorationBox = { input ->
                        Box {
                            if (move.name.isEmpty()) Label("动作名", color = Muted)
                            input()
                        }
                    })
                Label("${move.sets.size} 组 · ${score(listOf(move))}", size = 12, color = Muted)
                if (moves.size > 1) Label("移除", Modifier.fitClick(press = PressStyle.Text, enabled = editable) {
                    updateMoves(moves.filterIndexed { n, _ -> n != i })
                }.padding(vertical = 4.dp), size = 12, color = Danger)
            }
            move.sets.forEachIndexed { j, row ->
                fun change(s: Lift) { apply(move.copy(sets = move.sets.changing(j, s))) }
                androidx.compose.material3.HorizontalDivider(color = LineColor)
                @Composable fun values() {
                    Line {
                        if (move.stairs) HistoryInput(row.floors, "层", "层数", Modifier.weight(1f), editable) {
                            change(row.copy(floors = it))
                        } else {
                            HistoryInput(row.weight, "kg", "重量", Modifier.weight(1f), editable, KeyboardType.Decimal) {
                                change(row.copy(weight = it))
                            }
                            Label("×", color = Muted, size = 12)
                            HistoryInput(row.reps, "次", "次数", Modifier.weight(1f), editable) {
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
                    }, enabled = editable && move.sets.size > 1, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, "删除第 ${j + 1} 组", Modifier.size(16.dp),
                            tint = if (move.sets.size > 1) Muted else LineColor)
                    }
                }
                if (compact) values()
                Line {
                    Label("用时", Modifier.widthIn(min = 52.dp), size = 13, color = Muted)
                    HistoryInput(row.durationEdit ?: row.seconds?.let(::workoutClock).orEmpty(),
                        "分:秒", "01:42", Modifier.weight(1f), editable, KeyboardType.Text) {
                        change(row.copy(durationEdit = it))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .fitClick(PressStyle.Scale, enabled = editable) {
                    apply(move.copy(sets = move.sets + (move.sets.lastOrNull()?.reset() ?: Lift())))
                }
                .clip(FormRound).border(1.dp, LineColor, FormRound),
                contentAlignment = Alignment.Center) { Label("＋ 加一组", size = 14) }
        }
    }
    Chip("＋ 添加动作", enabled = editable) { if (!saving()) pending = true }
    if (pending && editable) ExercisePicker(app, { pending = false }) { m ->
        if (!pending || saving()) return@ExercisePicker
        pending = false
        if (moves.any { it.id == m.id }) app.toast("动作已存在") else updateMoves(moves + m)
    }
    val noteFocus = remember { FocusRequester() }
    SummaryNoteField(note, { if (!saving()) note = it },
        Modifier.fillMaxWidth().heightIn(min = 68.dp).focusRequester(noteFocus), enabled = editable)
    LaunchedEffect(focusNote) {
        if (focusNote) noteFocus.requestFocus()
    }
    PageBottom {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (error.isNotBlank()) Label(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                size = 13, color = Danger)
            NoteLimitWarning(note)
            Action("保存修改", Modifier.fillMaxWidth(),
                editable && title.isNotBlank() && moves.isNotEmpty() && note.length <= WorkoutNoteLimit) {
                if (saving() || pending) return@Action
                val blocks = validatedBlocks() ?: return@Action
                save(json("title" to title.trim(), "note" to note, "calories" to calories.toIntOrNull(), "blocks" to blocks))
            }
        }
    }
}
