@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

internal fun planRequest(title: String, moves: List<Move>): Obj {
    require(title.trim().length in 1..32 && moves.isNotEmpty()) { "请填写计划名并添加动作" }
    require(moves.distinctBy { it.id }.size == moves.size) { "同一动作不能重复添加" }
    moves.forEach { move ->
        require(move.sets.size <= 20) { "单个动作最多 20 组" }
        require(move.circuit == null || !move.cardio && move.circuit in 1..9) { "请检查循环组" }
    }
    return json("name" to title.trim(), "exercises" to moves.map { it.toPlan() })
}

internal fun scheduleRequest(slot: Long?): Obj = when (slot) {
    null -> json()
    0L -> json("isRest" to true)
    else -> json("planId" to slot)
}

private data class PlanChoice(val id: Long, val name: String, val moves: List<Move>) {
    companion object {
        fun read(data: Obj) = PlanChoice(data.getLong("id"), data.getString("name"),
            data.getJSONArray("exercises").objects().map(Move::plan))
    }
}

@Composable
internal fun TrainingWeek(app: FitApp) {
    var setting by rememberSaveable { mutableIntStateOf(-1) }
    var busy by remember { mutableStateOf(false) }
    val week = "一二三四五六日"
    Page(app, "训练安排") {
        TrainingLoad(app, "schedule", {
            (app.get("/plans") as Arr).objects() to (app.get("/schedule") as Arr).objects()
        }) { (plans, days) ->
            val note = Modifier.padding(horizontal = 5.dp)
            Label("设置每周安排，开始训练时自动按当天执行", note, color = Muted, size = 12)
            Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = 16.dp, vertical = 4.dp)) {
                week.forEachIndexed { i, label ->
                    val slot = days.find { it.optInt("day") == i }
                    val plan = plans.find { it.getLong("id") == slot?.optLong("planId") }
                    val today = app.day.dayOfWeek.value == i + 1
                    if (i > 0) androidx.compose.material3.HorizontalDivider(thickness = .75.dp, color = LineColor)
                    Line(Modifier.fillMaxWidth().clickable { setting = i }.heightIn(min = 52.dp)) {
                        val dot = Modifier.size(8.dp)
                        Box(if (plan == null) dot.border(1.dp, Muted, CircleShape) else dot.background(Ink, CircleShape))
                        Label("周$label", size = 14, bold = true)
                        if (today) Label("今天", Modifier.background(Surface, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp), size = 12)
                        val name = plan?.str("name") ?: if (slot?.optBoolean("isRest") == true) "休息" else "未安排"
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            Text(name, fontSize = 14.sp, color = if (plan != null) Ink else Muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
                    }
                }
            }
            Label("计划内容在「训练计划」里编辑", note, color = Muted, size = 12)
            if (setting in week.indices) {
                val day = setting
                fun change(id: Long?) {
                    if (busy) return
                    busy = true
                    app.run {
                        try {
                            app.put("/schedule/$day", scheduleRequest(id))
                            setting = -1
                        } finally { busy = false }
                    }
                }
                Sheet("周${week[day]} · 训练安排", { setting = -1 }) {
                    val slot = days.find { it.optInt("day") == day }
                    plans.forEach { p ->
                        Glass(onClick = { change(p.getLong("id")) }) {
                            Line {
                                Label(p.str("name"), Modifier.weight(1f), bold = true)
                                if (slot?.optLong("planId") == p.getLong("id")) Label("✓", color = Accent)
                            }
                        }
                    }
                    Line {
                        Chip("休息", selected = slot?.optBoolean("isRest") == true) { change(0L) }
                        Chip("清空安排") { change(null) }
                        if (busy) Label("保存中…", color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlanBrowser(app: FitApp, initialId: Long, starting: Boolean) {
    var preview by rememberSaveable { mutableLongStateOf(initialId) }
    var comparison by rememberSaveable { mutableStateOf<Double?>(null) }
    var free by remember { mutableStateOf(false) }
    var next by remember { mutableStateOf<Workout?>(null) }
    var busy by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<TrainingState?>(null) }

    fun start(workout: Workout, current: TrainingState) {
        if (busy) return
        busy = true
        val now = System.currentTimeMillis()
        app.run {
            try {
                app.changeTraining(current.version, starting = true) {
                    it.start(workout.copy(startedAt = now), now, current.active?.startedAt)
                }
                preview = 0L
                next = null
                app.go("session")
                app.run { flushWorkouts(app) }
            } finally { busy = false }
        }
    }

    fun request(workout: Workout) {
        if (busy) return
        busy = true
        app.run {
            try { state = app.readWorkout() } finally { busy = false }
            val existing = state ?: return@run
            if (existing.active == null) start(workout, existing) else next = workout
        }
    }

    @Composable
    fun choices() {
        if (starting) {
            if (app.pref("activeWorkout") == "1") Action("继续进行中的训练", Modifier.fillMaxWidth()) { app.go("session") }
            Chip("自由训练 · 选择动作") { free = true }
        }
        TrainingLoad(app, "plans", {
            (app.get("/plans") as Arr).objects() to (app.get("/schedule") as Arr).objects()
        }) { (plans, days) ->
            val slot = days.find { it.getInt("day") + 1 == app.day.dayOfWeek.value }
            val today = slot?.optLong("planId")
            if (!starting && plans.isNotEmpty()) {
                val scheduled = days.count { it.optLong("planId") > 0 && !it.optBoolean("isRest") }
                val hint = if (scheduled > 0) "每周练 $scheduled 天" else "还没排进周表"
                Label("${plans.size} 个计划 · $hint", color = Muted, size = 13)
            }
            if (slot?.optBoolean("isRest") == true) Label("今天休息", color = Muted)
            if (plans.isEmpty()) Glass(onClick = { app.go("plan-edit") }) {
                Label("还没有训练计划", bold = true)
                Label("＋ 新建计划", color = Accent)
            }
            plans.sortedByDescending { it.getLong("id") == today }.forEach { p ->
                val id = p.getLong("id")
                Glass(onClick = {
                    comparison = p.str("lastVolume").toDoubleOrNull()?.takeIf { it > 0 && p.optBoolean("lastHasStrength") }
                    preview = id
                }) {
                    Line {
                        Label(p.str("name"), Modifier.weight(1f), size = 17, bold = true)
                        if (today == id) Label("今天 · 建议", size = 12, color = Accent)
                        if (!starting) Chip("编辑") { app.go("plan-edit", id) }
                        else Label("›", color = Muted, size = 20)
                    }
                    val names = p.arr("exerciseNames")
                    val count = p.optInt("exerciseCount")
                    val remaining = (count - names.length()).takeIf { it > 0 }?.let { " +$it" }.orEmpty()
                    Label((0 until names.length()).joinToString(" · ") { names.optString(it) } + remaining,
                        color = Muted, size = 13)
                    val previous = p.str("lastTrainedAt").takeIf(String::isNotBlank)?.let {
                        val date = it.take(10)
                        "上次 " + (runCatching { java.time.LocalDate.parse(date).calendarLabel() }.getOrNull() ?: date)
                    } ?: "还没练过"
                    val volume = when {
                        p.isNull("lastVolume") -> ""
                        !p.optBoolean("lastHasStrength") -> " · 容量 —"
                        else -> " · 容量 ${volumeText(p.optDouble("lastVolume"))} kg"
                    }
                    Line {
                        Label(previous, Modifier.weight(1f), size = 12, color = Muted)
                        Label("$count 个动作$volume", size = 13, bold = true)
                    }
                }
            }
            if (!starting && plans.isNotEmpty()) {
                Text("点开计划先看编排，再决定开始", Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    textAlign = TextAlign.Center, fontSize = 12.sp, color = Muted)
            }
        }
    }
    if (!starting) {
        Page(app, "训练计划", actions = { Chip("＋ 新建") { app.go("plan-edit") } }) { choices() }
    }
    val conflict = next
    if (conflict != null) {
        val prior = state ?: return
        Sheet("已有训练进行中", { next = null }) {
            Label("${prior.active?.title} · 已完成 ${prior.active?.doneCount} 组", bold = true)
            Action("继续上次训练", Modifier.fillMaxWidth()) { next = null; app.go("session") }
            if (prior.pending != null) Label("保存结果待核实，暂时不能开新训练", color = Muted)
            else {
                Label("开新训练会将上次训练移入回收站，保留 30 天。", color = Muted)
                Chip("开新训练") { start(conflict, prior) }
            }
        }
    } else if (free) {
        ExercisePicker(app, { free = false }) {
            free = false
            request(Workout("自由训练", 0, listOf(it)))
        }
    } else if (preview > 0) {
        val id = preview
        fun closePreview() {
            if (busy) return
            if (starting && initialId > 0) app.back() else preview = 0
        }
        var title by remember(id) { mutableStateOf("计划预览") }
        Sheet(title, ::closePreview) {
            TrainingLoad(app, id, { PlanChoice.read(app.get("/plans/$id") as Obj) }) { plan ->
                SideEffect { title = plan.name }
                Line {
                    Label("${plan.moves.size} 个动作 · 开始前先看清练什么", Modifier.weight(1f), size = 13, color = Muted)
                    if (starting) Chip("编辑") { app.go("plan-edit", plan.id) }
                }
                Glass(verticalInset = 4.dp) {
                    plan.moves.forEachIndexed { i, m ->
                        Line(Modifier.heightIn(min = 61.dp)) {
                            Num((i+1).toString(), Modifier.width(20.dp), size = 13, color = Muted)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Line {
                                    Label(m.name, Modifier.weight(1f, fill = false), bold = true)
                                    m.circuit?.let {
                                        Label("循环${cycleLabel(it)}", Modifier.background(Tint, CircleShape)
                                            .padding(horizontal = 6.dp, vertical = 2.dp), size = 11, color = Muted)
                                    }
                                }
                                Label(m.targets(), color = Muted, size = 13)
                            }
                        }
                    }
                }
                Action("开始训练", Modifier.fillMaxWidth(), !busy && plan.moves.isNotEmpty()) {
                    request(Workout(plan.name, 0L, plan.moves.map { it.asSessionMove() }, plan.id, previousVolume = comparison))
                }
            }
            androidx.compose.material3.TextButton(onClick = ::closePreview,
                modifier = Modifier.fillMaxWidth().border(1.dp, LineColor, CircleShape)) {
                Label("先不练", color = Muted, bold = true)
            }
        }
    } else if (starting) {
        Sheet("选择训练计划", { app.back() }) { choices() }
    }
}
