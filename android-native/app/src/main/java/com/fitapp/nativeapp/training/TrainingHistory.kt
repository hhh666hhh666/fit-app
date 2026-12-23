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
    Page(app, if (selecting) "已选 ${ids.size} 项" else "训练日志", restoreList = true, back = false, actions = {
        if (selecting) {
            Chip(if (loaded.isNotEmpty() && ids.containsAll(loaded)) "取消全选" else "全选") {
                if (!busy) ids = ids.toggleScope(loaded)
            }
            if (ids.isNotEmpty() && !busy) Chip("删除") { confirm = true }
            Chip("取消") { cancelSelection() }
        } else Line(Modifier.glassFrame(CircleShape).padding(horizontal=6.dp)) {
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
        if (!busy) {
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
    BackHandler(edit) { if (!busy) cancel = true }
    BackHandler(summary) { finish() }
    Page(app, if (summary) "训练完成" else "训练详情", back = !summary && !edit,
        showHeader = edit || heading == null, dock = {
            if (!edit) heading?.let { (date, name) ->
                Line(Modifier.fillMaxWidth().padding(start = if (summary) 25.dp else 7.dp,
                    end = PageGutter, top = 18.dp, bottom = 12.dp)) {
                    if (!summary) IconButton(onClick = app::back) {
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
                    if (summary) IconButton(onClick = ::finish, enabled = !busy,
                        modifier = Modifier.size(44.dp).glassFrame(CircleShape, FloatFrost)) {
                        Icon(Icons.Rounded.Close, "关闭", tint = Ink)
                    } else Chip("编辑") { edit = true }
                }
            }
        }, actions = {
        if (!summary) Chip(if (edit) "取消" else "编辑") {
            if (edit) cancel = true else edit = true
        }
    }) {
        TrainingLoad(app, id to retry, { app.get("/workouts/$id") as Obj },
            if (summary) "训练已保存，汇总暂不可用" else "训练详情") { data ->
            val moves = data.arr("blocks").objects().map(Move::history)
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
                val created = localTimestamp(data.getString("createdAt"))
                val date = "${created.monthValue}月${created.dayOfMonth}日 ${created.toLocalTime().toString().take(5)}"
                SideEffect {
                    heading = date to data.str("title")
                    savedNote = data.str("note")
                }
                Glass {
                    val strength = moves.any { !it.cardio }
                    val total = data.optDouble("totalVolume", 0.0)
                    Line(Modifier.fillMaxWidth()) {
                        TrainingPair("时长", workoutClock(data.optInt("durationSec")), modifier = Modifier.weight(1.2f))
                        TrainingPair("组数", moves.sumOf { it.sets.size }.toString(), modifier = Modifier.weight(.65f))
                        TrainingPair(if (strength) "总容量" else if (moves.any { it.stairs }) "总层数" else "成绩",
                            if (strength) volumeText(total) else score(moves), if (strength) "kg" else "", Modifier.weight(1.2f))
                    }
                    if (summary && strength) {
                        var base by remember(id) { mutableStateOf<Double?>(null) }
                        LaunchedEffect(id) {
                            app.run { base = app.readWorkout().takeIf { it.result == id }?.comparison }
                        }
                        base?.takeIf { it > 0 }?.let { prior ->
                            Label("比上次同计划 ${if (total >= prior) "+" else ""}${volumeText(total-prior)} kg", color = Muted)
                        }
                    }
                    if (!data.isNull("calories")) Label("本次消耗  ${data.str("calories")} 大卡", bold = true)
                    else if (!summary) Line {
                        Label("消耗", Modifier.weight(1f), size = 13, color = Muted)
                        Num("—", size = 16)
                    }
                }
                Glass {
                    if (summary) Line {
                        Label("本次动作", Modifier.weight(1f), bold = true)
                        Label("${moves.size} 项", size = 13, color = Muted)
                    }
                    moves.forEachIndexed { index, m ->
                        if (index > 0) Spacer(Modifier.height(12.dp))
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
                        } else m.sets.forEachIndexed { i, set ->
                            Line(Modifier.heightIn(min = 28.dp)) {
                                Label("第 ${i+1} 组", size = 13, color = Muted)
                                if (set.pr) Label("PR", bold = true, color = Deep, size = 12)
                                Spacer(Modifier.weight(1f))
                                Num(set.display(m.stairs), size = 16, color = if (set.pr) Deep else Ink)
                                set.seconds?.let { Num(workoutClock(it), size = 13, color = Muted) }
                            }
                        }
                    }
                }
                if (summary) {
                    Field(note ?: data.str("note"), { note = it.take(500) }, "添加备注…",
                        Modifier.fillMaxWidth().heightIn(min = 68.dp), singleLine = false)
                    PageAction("完成", !busy) { finish() }
                } else {
                    if (data.str("note").isNotEmpty()) Glass { Label("备注", bold = true); Label(data.str("note")) }
                    Chip("删除记录") { remove = true }
                }
            }
        }
    }
    if (cancel) Confirm("放弃修改？", "未保存的修改将丢失。", { cancel = false }, "放弃", true) { cancel = false; edit = false }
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
internal fun DetailForm(app: FitApp, data: Obj, original: List<Move>, save: (Obj) -> Unit) {
    var title by rememberSaveable { mutableStateOf(data.str("title")) }
    var note by rememberSaveable { mutableStateOf(data.str("note")) }
    var calories by rememberSaveable { mutableStateOf(data.str("calories")) }
    var moves by rememberSaveable(stateSaver = moveSaver) { mutableStateOf(original) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    Field(title, { title = it.take(64) }, "训练名称")
    Glass {
        Label("共 ${moves.sumOf { it.sets.size }} 组  ·  ${score(moves)}", bold = true)
        Field(calories, { calories = it.filter(Char::isDigit).take(5) }, "消耗（大卡，可清空）", numeric = true)
    }
    moves.forEachIndexed { i, move ->
        fun apply(m: Move) { moves = moves.changing(i, m) }
        Glass {
            Line {
                Field(move.name, { apply(move.copy(name = it.take(64))) }, "动作名", Modifier.weight(1f))
                if (moves.size > 1) Chip("移除") { moves = moves.filterIndexed { n, _ -> n != i } }
            }
            move.sets.forEachIndexed { j, row ->
                fun change(s: Lift) { apply(move.copy(sets = move.sets.changing(j, s))) }
                val compact = compactForm()
                @Composable fun duration(modifier: Modifier) {
                    Field(row.durationEdit ?: row.seconds?.let(::workoutClock).orEmpty(), {
                        change(row.copy(durationEdit = it))
                    }, "分:秒", modifier)
                }
                Line {
                    Num((j+1).toString(), size = 14)
                    if (move.stairs) Field(row.floors, { change(row.copy(floors = it)) }, "层", Modifier.weight(1f), true)
                    else {
                        Field(row.weight, { change(row.copy(weight = it)) }, "kg", Modifier.weight(1f), true)
                        Field(row.reps, { change(row.copy(reps = it)) }, "次", Modifier.weight(1f), true)
                    }
                    if (!compact) duration(Modifier.weight(1.4f))
                    if (move.sets.size > 1) Chip("－") {
                        apply(move.copy(sets = move.sets.filterIndexed { n, _ -> n != j }))
                    }
                }
                if (compact) Line {
                    Label("用时", size = 13, color = Muted)
                    duration(Modifier.weight(1f))
                }
            }
            Chip("＋ 一组") { apply(move.copy(sets = move.sets + (move.sets.lastOrNull()?.reset() ?: Lift()))) }
        }
    }
    Chip("＋ 添加动作") { pending = true }
    if (pending) ExercisePicker(app, { pending = false }) { m ->
        pending = false
        if (moves.any { it.id == m.id }) app.toast("动作已存在") else moves = moves + m
    }
    Field(note, { note = it.take(500) }, "添加备注…", singleLine = false)
    if (error.isNotBlank()) Label(error, color = Danger)
    PageAction("保存修改", title.isNotBlank() && moves.isNotEmpty()) {
        try {
            val blocks = moves.map { move ->
                require(move.name.isNotBlank()) { "请填写动作名" }
                json("exerciseId" to move.id, "name" to move.name.trim(),
                    "sets" to move.sets.map {
                        val row = if (it.durationEdit == null) it else it.copy(seconds = parseSetDuration(it.durationEdit))
                        row.payload(move.stairs)
                    })
            }
            save(json("title" to title.trim(), "note" to note, "calories" to calories.toIntOrNull(), "blocks" to blocks))
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "请核对每组数据"
        }
    }
}
