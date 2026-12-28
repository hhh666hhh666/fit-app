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
    fun toWorkout(previous: Double?): Workout {
        require(moves.isNotEmpty()) { "计划没有可用动作，请先编辑计划" }
        return Workout(name, 0L, moves.map { it.asSessionMove() }, id, previousVolume = previous)
    }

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
            Label("点星期选择训练计划，首页会提示当天安排。", note, color = Muted, size = 12)
            Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = 16.dp, vertical = 4.dp)) {
                week.forEachIndexed { i, label ->
                    val slot = days.find { it.optInt("day") == i }
                    val plan = plans.find { it.getLong("id") == slot?.optLong("planId") }
                    val today = app.day.dayOfWeek.value == i + 1
                    if (i > 0) androidx.compose.material3.HorizontalDivider(thickness = .75.dp, color = LineColor)
                    Line(Modifier.fillMaxWidth().clickable(enabled = !busy) { setting = i }.heightIn(min = 52.dp)) {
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
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp), tint = LoginHint)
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
                    Label("休息表示当天不练，清空安排表示还没决定。", size = 13, color = Muted)
                    Line {
                        Chip("休息", selected = slot?.optBoolean("isRest") == true) { change(0L) }
                        Chip("清空安排", selected = slot == null ||
                            slot.optLong("planId") <= 0 && !slot.optBoolean("isRest")) { change(null) }
                    }
                    if (busy) Label("保存中…", color = Muted)
                }
            }
        }
    }
}

// 只在主线程使用。旧读请求晚到时，不得启动训练或解开新请求的锁。
internal class PlanStartGate {
    private var current by mutableStateOf<Any?>(null)
    private var saving = false
    val busy get() = current != null

    fun begin(): Any? = if (busy) null else Any().also { current = it }
    fun owns(ticket: Any) = current === ticket
    fun cancelRead(): Boolean {
        if (saving) return false
        current = null
        return true
    }
    fun writing(ticket: Any) {
        check(owns(ticket))
        saving = true
    }
    fun finish(ticket: Any) {
        if (!owns(ticket)) return
        current = null
        saving = false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrainingPlanCard(plan: Obj, today: Boolean, onEdit: () -> Unit, onPreview: () -> Unit) {
    Glass(onClick = onPreview) {
        Line {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label(plan.str("name"), size = 17, bold = true)
                if (today) Label("今天 · 建议", Modifier.align(Alignment.CenterVertically)
                    .background(Wash, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp),
                    size = 11, color = Deep, bold = true)
            }
            Chip("编辑", onClick = onEdit)
        }
        val names = plan.arr("exerciseNames")
        val count = plan.optInt("exerciseCount")
        val remaining = (count - names.length()).takeIf { it > 0 }?.let { " +$it" }.orEmpty()
        Label((0 until names.length()).joinToString(" · ") { names.optString(it) } + remaining,
            color = Muted, size = 13)
        androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 2.dp),
            thickness = .5.dp, color = LineColor)
        val previous = plan.str("lastTrainedAt").takeIf(String::isNotBlank)?.let {
            val date = it.take(10)
            "上次 " + (runCatching { java.time.LocalDate.parse(date).calendarLabel() }.getOrNull() ?: date)
        } ?: "还没练过"
        val volume = when {
            plan.isNull("lastVolume") -> ""
            !plan.optBoolean("lastHasStrength") -> " · 容量 —"
            else -> " · 容量 ${volumeText(plan.optDouble("lastVolume"))} kg"
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Label(previous, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), size = 12, color = Muted)
            Label("$count 个动作$volume", size = 13, bold = true)
        }
    }
}

@Composable
internal fun PlanBrowser(app: FitApp, initialId: Long, starting: Boolean) {
    var preview by rememberSaveable { mutableLongStateOf(initialId) }
    var comparison by rememberSaveable { mutableStateOf<Double?>(null) }
    var free by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<Pair<Workout, TrainingState>?>(null) }
    val gate = remember { PlanStartGate() }
    val route = remember { app.stack.last() }
    val busy = gate.busy
    var sheetVersion by remember { mutableIntStateOf(0) }

    // 点击、下滑和系统返回共用关闭逻辑。读计划时可取消；写入已开始时不可再撤回。
    // 下滑会先隐藏 ModalBottomSheet，拒绝关闭时要重新显示，避免写失败后只剩空白页。
    fun dismiss(close: () -> Unit) {
        if (app.stack.lastOrNull() != route) return
        if (gate.cancelRead()) close() else sheetVersion++
    }
    DisposableEffect(gate) { onDispose { gate.cancelRead() } }

    fun request(confirmed: TrainingState? = null, build: suspend () -> Workout) {
        if (app.stack.lastOrNull() != route) return
        val ticket = gate.begin() ?: return
        app.run {
            try {
                val workout = build()
                if (!gate.owns(ticket)) return@run
                val prior = confirmed ?: app.readWorkout()
                if (app.stack.lastOrNull() != route || !gate.owns(ticket)) return@run
                if (prior.active != null && confirmed == null) {
                    replacement = workout to prior
                    return@run
                }
                gate.writing(ticket)
                val now = System.currentTimeMillis()
                app.changeTraining(prior.version, starting = true) {
                    it.start(workout.copy(startedAt = now), now, prior.active?.startedAt)
                }
                if (app.stack.lastOrNull() == route) app.go("session")
                app.run { flushWorkouts(app) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gate.owns(ticket)) throw e
            } finally {
                gate.finish(ticket)
            }
        }
    }

    @Composable
    fun choices() {
        TrainingLoad(app, "plans", {
            (app.get("/plans") as Arr).objects() to (app.get("/schedule") as Arr).objects()
        }) { (plans, days) ->
            val slot = days.find { it.getInt("day") + 1 == app.day.dayOfWeek.value }
            val today = slot?.optLong("planId")
            if (plans.isNotEmpty()) {
                val scheduled = days.count { it.optLong("planId") > 0 && !it.optBoolean("isRest") }
                val hint = if (scheduled > 0) "每周练 $scheduled 天" else "还没排进周表"
                Label("${plans.size} 个计划 · $hint", color = Muted, size = 13)
            }
            if (slot?.optBoolean("isRest") == true) Label("今天休息", color = Muted)
            if (plans.isEmpty()) Glass(onClick = { app.go("plan-edit") }) {
                Label("还没有训练计划", bold = true)
                Label("＋ 新建计划", color = Accent)
            }
            plans.forEach { p ->
                val id = p.getLong("id")
                TrainingPlanCard(p, today == id, onEdit = { app.go("plan-edit", id) }) {
                    comparison = p.str("lastVolume").toDoubleOrNull()?.takeIf { it > 0 && p.optBoolean("lastHasStrength") }
                    preview = id
                }
            }
            if (plans.isNotEmpty()) {
                Text("点开计划先看编排，再决定开始", Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    textAlign = TextAlign.Center, fontSize = 12.sp, color = Muted)
            }
        }
    }
    if (!starting) {
        Page(app, "训练计划", actions = { TrainingCreateButton("新建") { app.go("plan-edit") } }) { choices() }
    }
    key(sheetVersion) {
        val pending = replacement
        if (pending != null) {
            val (conflict, prior) = pending
            val active = requireNotNull(prior.active)
            var confirm by remember(active.startedAt, conflict) { mutableStateOf(false) }
            val duration = workoutClock(active.seconds(System.currentTimeMillis()))
            Sheet("已有训练进行中", { dismiss { replacement = null } }) {
                Label(active.title, bold = true)
                Label("已完成 ${active.doneCount} 组 · 已练 $duration", color = Muted)
                Action("继续上次训练", Modifier.fillMaxWidth(), !busy) { if (!gate.busy) app.go("session") }
                if (prior.pending != null) Label("保存结果待核实，暂时不能开新训练", color = Muted)
                else {
                    Label("开新训练会将上次训练移入回收站，保留 30 天。", color = Muted)
                    Chip("开新训练") { if (!gate.busy) confirm = true }
                }
            }
            if (confirm && prior.pending == null) Confirm("移入回收站并开新训练？",
                "「${active.title}」已完成 ${active.doneCount} 组，已练 $duration。可在 30 天内恢复。将开始「${conflict.title}」。",
                { confirm = false }, "开新训练", true, "取消") {
                confirm = false
                request(prior) { conflict }
            }
        } else if (free) {
            ExercisePicker(app, { free = false }) { move ->
                free = false
                request { Workout("自由训练", 0, listOf(move)) }
            }
        } else if (preview > 0) {
            val id = preview
            fun closePreview() = dismiss {
                if (starting && initialId > 0) app.back() else preview = 0
            }
            var loaded by remember(id, app.userId) { mutableStateOf<PlanChoice?>(null) }
            Sheet(loaded?.name ?: "计划预览", ::closePreview, footer = {
                loaded?.let { plan ->
                    Action("开始训练", Modifier.fillMaxWidth(), !busy && plan.moves.isNotEmpty()) {
                        request { plan.toWorkout(comparison) }
                    }
                }
                androidx.compose.material3.TextButton(onClick = ::closePreview, enabled = !busy,
                    modifier = Modifier.fillMaxWidth()) {
                    Label("先不练", color = Muted)
                }
            }) {
                TrainingLoad(app, id, { PlanChoice.read(app.get("/plans/$id") as Obj) }, clearOnError = true) { plan ->
                    DisposableEffect(plan) {
                        loaded = plan
                        onDispose { loaded = null }
                    }
                    Line {
                        Label("${plan.moves.size} 个动作 · 开始前先看清练什么", Modifier.weight(1f), size = 13, color = Muted)
                        if (starting && !busy) Chip("编辑") { app.go("plan-edit", plan.id) }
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
                }
            }
        } else if (starting) {
            Sheet("选择训练计划", { dismiss { app.back() } }, compactClose = true) {
                StartChoices(app, busy, { if (!gate.busy) free = true }) { item ->
                    request {
                        val id = item.getLong("id")
                        val plan = PlanChoice.read(app.get("/plans/$id") as Obj)
                        require(plan.id == id) { "计划已变化，请重新选择" }
                        plan.toWorkout(item.str("lastVolume").toDoubleOrNull()
                            ?.takeIf { it.isFinite() && it > 0 && item.optBoolean("lastHasStrength") })
                    }
                }
            }
        }
    }
}
