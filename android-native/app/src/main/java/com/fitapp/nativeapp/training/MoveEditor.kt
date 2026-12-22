@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.saveable.Saver

internal val moveSaver = Saver<List<Move>, String>(
    save = { moves -> Arr(moves.map {
        it.snapshot().put("index", it.sourceIndex).put("empty", it.sets.isEmpty())
            .put("sets", Arr(it.sets.ifEmpty { listOf(Lift()) }.map { s ->
                s.snapshot().put("durationEdit", s.durationEdit)
            }))
    }).toString() },
    restore = { raw -> Arr(raw).objects().map { o ->
        val move = Move.read(o)
        move.copy(sets = if (o.optBoolean("empty")) emptyList() else move.sets.mapIndexed { i, set ->
            set.copy(durationEdit = o.arr("sets").getJSONObject(i).opt("durationEdit") as? String)
        },
            sourceIndex = o.str("index").toIntOrNull())
    } }
)

@Composable
internal fun PlanEditor(app: FitApp, id: Long, live: Boolean) {
    val header = if (live) "编辑本次训练" else if (id == 0L) "新建计划" else "编辑计划"
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var remove by remember(id) { mutableStateOf<(() -> Unit)?>(null) }
    Page(app, header, actions = {
        remove?.let { ask ->
            Label("删除", Modifier.glassFrame(CircleShape).clickable(onClick = ask)
                .padding(horizontal = 15.dp, vertical = 10.dp), size = 13, color = Danger)
        }
    }, onBack = { dispatcher?.onBackPressed() ?: app.back() }) {
        if (live) {
            TrainingLoad(app, "training-edit", { app.readWorkout() }) { state ->
                val active = state.active
                if (active == null || state.pending != null || active.paused) {
                    Label("当前无法编辑，请先回到训练页检查状态")
                } else key(active.startedAt) {
                    val version = rememberSaveable { state.version }
                    PlanForm(app, active.title, active.blocks.mapIndexed { i, m -> m.copy(sourceIndex = i) }, true) { name, moves ->
                        app.changeTraining(version) { it.update(active.edit(name, moves)) }
                        app.back()
                    }
                }
            }
        } else if (id == 0L) {
            PlanForm(app, "", emptyList(), false) { name, moves ->
                app.post("/plans", planRequest(name, moves))
                app.back()
            }
        } else {
            TrainingLoad(app, id, { app.get("/plans/$id") as Obj }) { plan ->
                PlanForm(app, plan.str("name"), plan.arr("exercises").objects().map(Move::plan), false,
                    delete = { app.delete("/plans/$id"); app.back() }, registerDelete = { remove = it }) { name, moves ->
                    app.put("/plans/$id", planRequest(name, moves))
                    app.back()
                }
            }
        }
    }
}

@Composable
internal fun PlanForm(
    app: FitApp, title: String, original: List<Move>, live: Boolean,
    delete: (suspend () -> Unit)? = null,
    registerDelete: (((() -> Unit)?) -> Unit)? = null,
    commit: suspend (String, List<Move>) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(title) }
    var rows by rememberSaveable(stateSaver = moveSaver) { mutableStateOf(original) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var edit by rememberSaveable { mutableIntStateOf(-1) }
    var locate by remember { mutableIntStateOf(-1) }
    var picker by remember { mutableIntStateOf(-2) } // -1 新增，非负为替换
    val focus = LocalFocusManager.current
    fun openPicker(slot: Int) {
        // Restoring focus to the name or set field would reopen the keyboard over the new row.
        focus.clearFocus()
        picker = slot
    }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var cancel by remember { mutableStateOf(false) }
    val dirty = title != name || original != rows
    BackHandler(saving || dirty) { if (!saving) cancel = true }
    if (cancel) Confirm("放弃修改？", "尚未应用的调整将丢失。", { cancel = false }, "放弃", true) { app.back() }
    var removing by remember { mutableStateOf(false) }
    if (delete != null && registerDelete != null) DisposableEffect(saving) {
        registerDelete { if (!saving) removing = true }
        onDispose { registerDelete(null) }
    }
    Glass {
        Line {
            Label(if (live) "本次训练名称" else "计划名称", Modifier.weight(1f), size = 13, color = Muted)
            if (delete != null && registerDelete == null) Label("删除计划", Modifier.clickable(enabled = !saving) { removing = true }
                .padding(10.dp), size = 13, color = Danger)
        }
        Field(name, { name = it.take(if (live) 64 else 32) }, if (live) "本次训练名称" else "计划名称", Modifier.fillMaxWidth())
        if (!live) Label("${rows.size} 个动作 · 共 ${rows.sumOf { it.sets.size }} 组", size = 13, color = Muted)
        if (live) Label("仅调整这次训练，已完成组和原计划不变。", size = 13, color = Muted)
    }
    if (removing && delete != null) {
        Confirm("删除计划「$title」？", "将移入回收站，并移除周安排中的关联。历史记录保留。未保存的修改将丢失。",
            { removing = false }, "删除", true) {
            removing = false
            if (!saving) {
                saving = true
                app.run {
                    try { delete() } finally { saving = false }
                }
            }
        }
    }
    Glass {
        Line {
            Column(Modifier.weight(1f)) {
                Label("动作编排", bold = true)
                Label("按顺序执行 · 点一行调整", size = 13, color = Muted)
            }
            val linked = rows.count { it.circuit != null }
            if (linked > 0) Label("循环组  $linked", Modifier.clip(CircleShape).background(Tint)
                .padding(horizontal = 12.dp, vertical = 8.dp), size = 13)
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).border(1.dp, LineColor, FormRound)
            .clip(FormRound).clickable { openPicker(-1) }, contentAlignment = Alignment.Center) {
            Label(if (rows.isEmpty()) "从动作库添加第一个动作" else "＋ 添加动作", color = Muted, size = 14)
        }
        if (rows != rows.renumber()) Line {
            Label("循环组编号有间隔或未按顺序排列", Modifier.weight(1f), size = 13, color = Muted)
            Chip("重新编号") { rows = rows.renumber() }
        }
        rows.take(if (expanded) rows.size else 3).forEachIndexed { i, move ->
            key(move.id, i) {
                val requester = remember { BringIntoViewRequester() }
                LaunchedEffect(locate) {
                    if (locate == i && edit == i) {
                        withFrameNanos { }
                        requester.bringIntoView()
                        locate = -1
                    }
                }
                fun change(m: Move) { rows = rows.changing(i, m) }
                fun reorder(to: Int) {
                    rows = rows.toMutableList().apply { add(to, removeAt(i)) }
                    edit = to
                    expanded = true
                    locate = to
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Line(Modifier.fillMaxWidth().clickable {
                        edit = if (edit == i) -1 else i
                        locate = edit
                    }) {
                        Num("${i + 1}", color = Muted, size = 13)
                        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                            Label(move.name, bold = true, size = 14)
                            Label(move.muscleLabel, size = 12, color = Muted)
                            if (compactForm()) Label(move.targets(), size = 12, color = Muted)
                        }
                        move.circuit?.let { Label("循环${cycleLabel(it)}", Modifier.clip(CircleShape).background(Tint)
                            .padding(horizontal = 6.dp, vertical = 3.dp), size = 11) }
                        if (!compactForm()) Label(move.targets().removePrefix("目标 "),
                            Modifier.widthIn(max = 135.dp), size = 12)
                    }
                    if (edit == i) {
                        Row(Modifier.bringIntoViewRequester(requester).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (i > 0) Chip("上移") { reorder(i - 1) }
                            if (i < rows.lastIndex) Chip("下移") { reorder(i + 1) }
                            if (move.completed == 0) {
                                Chip("替换") { openPicker(i) }
                                Chip("移除") { rows = rows.filterIndexed { idx, _ -> idx != i }; edit = -1 }
                            } else if (move.completed < move.sets.size) {
                                Chip("只保留已完成组") { change(move.copy(sets = move.sets.filter { it.done })) }
                            }
                        }
                        if (!move.cardio) {
                            Label("循环组 · 同号动作依次轮换", color = Muted, size = 13)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Chip("不参与", move.circuit == null) { change(move.copy(circuit = null)) }
                                (1..9).forEach { n ->
                                    Chip(cycleLabel(n), move.circuit == n) { change(move.copy(circuit = n)) }
                                }
                            }
                        }
                        TargetSets(move, live, ::change)
                    }
                }
            }
        }
        if (rows.size > 3) Chip(if (expanded) "收起" else "展开全部 ${rows.size} 个动作", modifier = Modifier.fillMaxWidth()) {
            expanded = !expanded
            if (!expanded && edit >= 3) edit = -1
        }
    }
    if (error.isNotEmpty()) Label(error, color = Danger)
    PageAction(if (saving) "保存中…" else if (live) "应用到本次" else if (delete != null) "保存修改" else "保存计划",
        !saving && rows.isNotEmpty() && name.isNotBlank()) {
        if (!saving) {
            saving = true
            app.run {
                try { commit(name.trim(), rows) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "保存失败" }
                finally { saving = false }
            }
        }
    }
    if (picker >= -1) ExercisePicker(app, { picker = -2 },
        existing = rows.mapNotNull { it.id }.toSet(),
        pickMany = if (picker == -1) ({ selected ->
            val additions = selected.distinctBy { it.id }.filter { move -> rows.none { it.id == move.id } }
            if (additions.isNotEmpty()) {
                rows = rows + additions.map { it.copy(sets = if (live) listOf(Lift()) else emptyList()) }
                expanded = true
                edit = rows.lastIndex
                locate = edit
                picker = -2
            }
        }) else null
    ) { selected ->
        if (rows.any { it.id == selected.id }) app.toast("该动作已在计划中")
        else {
            val slot = picker
            val move = selected.copy(
                sets = if (live) listOf(Lift()) else emptyList(),
                circuit = if (selected.cardio) null else rows.getOrNull(slot)?.circuit
            )
            rows = if (slot < 0) rows + move else rows.changing(slot, move)
            expanded = true
            edit = if (slot < 0) rows.lastIndex else slot
            locate = edit
            picker = -2
        }
    }
}

@Composable
private fun TargetSets(move: Move, live: Boolean, apply: (Move) -> Unit) {
    val sets = move.sets
    val min = if (live) maxOf(move.completed, 1) else 0
    Line {
        Label("目标组数", Modifier.weight(1f), bold = true)
        if (sets.size > min) Chip("−") { apply(move.copy(sets = sets.dropLast(1))) }
        Num(sets.size.toString(), size = 18)
        if (sets.size < 20) Chip("＋") { apply(move.copy(sets = sets + (sets.lastOrNull()?.reset() ?: Lift()))) }
    }
    if (sets.isEmpty()) Label("留空时开练后自行填写。", color = Muted, size = 13)
    sets.forEachIndexed { index, s ->
        fun change(l: Lift) { apply(move.copy(sets = sets.changing(index, l))) }
        Line {
            Num((index + 1).toString(), size = 14)
            when {
                s.done -> Label("✓  ${s.display(move.stairs)}", Modifier.weight(1f), color = Muted)
                move.stairs -> Field(s.floors, { change(s.copy(floors = it)) }, "层", Modifier.weight(1f), true)
                move.cardio && !live -> Label("仅记录组数", Modifier.weight(1f), color = Muted)
                else -> {
                    Field(s.weight, { change(s.copy(weight = it)) }, "kg", Modifier.weight(1f), true)
                    Field(s.reps, { change(s.copy(reps = it)) }, "次", Modifier.weight(1f), true)
                }
            }
            if (!s.done && sets.size > min) Chip("移除") {
                apply(move.copy(sets = sets.filterIndexed { j, _ -> j != index }))
            }
        }
    }
    val first = sets.firstOrNull { !it.done }
    if (first != null && sets.count { !it.done } > 1 && (!move.cardio || move.stairs)) {
        Chip("首组目标应用到余下各组") { apply(move.copy(sets = sets.map { if (it.done) it else first })) }
    }
}
