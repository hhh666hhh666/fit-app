@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
            Label("删除", Modifier.fitClick(PressStyle.Scale, onClick = ask).glassFrame(CircleShape)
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
    var saving by remember { mutableStateOf(false) }
    // 重组前仍可能收到上一帧的点击或键盘输入，改动草稿时再核对一次保存状态。
    val editable = !saving
    val focus = LocalFocusManager.current
    fun openPicker(slot: Int) {
        if (saving) return
        // Restoring focus to the name or set field would reopen the keyboard over the new row.
        focus.clearFocus()
        picker = slot
    }
    var grouping by rememberSaveable { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<Pair<Int, Move>?>(null) }
    fun applyPick(slot: Int, selected: Move) {
        if (saving) return
        val old = rows.getOrNull(slot)
        val move = if (old != null) old.replacedWith(selected, live)
            else selected.copy(sets = if (live) listOf(Lift()) else emptyList())
        rows = if (slot < 0) rows + move else rows.changing(slot, move)
        expanded = true
        edit = if (slot < 0) rows.lastIndex else slot
        locate = edit
    }
    var error by remember { mutableStateOf("") }
    var cancel by remember { mutableStateOf(false) }
    val dirty = title != name || original != rows
    BackHandler(saving || dirty) { if (!saving) cancel = true }
    if (cancel) Confirm("放弃修改？", "尚未应用的调整将丢失。", { cancel = false }, "放弃", true) {
        if (!saving) app.back()
    }
    var removing by remember { mutableStateOf(false) }
    if (delete != null && registerDelete != null) DisposableEffect(saving) {
        registerDelete { if (!saving) removing = true }
        onDispose { registerDelete(null) }
    }
    Glass {
        Line {
            Label(if (live) "本次训练名称" else "计划名称", Modifier.weight(1f), size = 13, color = Muted)
            if (delete != null && registerDelete == null) Label("删除计划",
                Modifier.fitClick(PressStyle.Text, enabled = editable) { if (!saving) removing = true }.padding(10.dp),
                size = 13, color = Danger)
        }
        Field(name, { if (!saving) name = it.take(if (live) 64 else 32) }, if (live) "本次训练名称" else "计划名称",
            Modifier.fillMaxWidth(), enabled = editable, bold = !live)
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
            val linked = rows.mapNotNull { it.circuit }.distinct().size
            if (rows.any { !it.cardio }) {
                val groupLabel = if (linked == 0) "循环组" else "循环组  $linked"
                val editGroups = {
                    if (!saving) {
                        focus.clearFocus()
                        grouping = true
                    }
                }
                if (live) Chip(groupLabel, enabled = editable, onClick = editGroups)
                else PlanToolButton(enabled = editable, onClick = editGroups) {
                    FitIcon(Glyph.Adjust, Muted, Modifier.size(14.dp))
                    Label(groupLabel, size = 13)
                }
            }
        }
        if (rows.isEmpty()) {
            Label(if (live) "请至少保留一个动作才能应用。" else "填写计划名称并添加至少一个动作后即可保存。",
                size = 13, color = Muted)
        }
        val add = Modifier.fitClick(PressStyle.Scale, enabled = editable, role = Role.Button) { openPicker(-1) }
        val addFrame = when {
            rows.isEmpty() -> add.border(1.dp, Accent, FormRound)
            live -> add.border(1.dp, LineColor, FormRound)
            else -> Modifier.padding(top = 9.dp).then(add).planAddOutline()
        }
        Box(Modifier.fillMaxWidth().then(addFrame).heightIn(min = 48.dp).clip(FormRound),
            contentAlignment = Alignment.Center) {
            Label(if (rows.isEmpty()) "从动作库添加第一个动作" else "＋ 添加动作",
                color = if (rows.isEmpty()) Deep else Muted, size = 14, bold = rows.isEmpty())
        }
        if (rows != rows.renumber()) Line {
            Label("循环组编号有间隔或未按顺序排列", Modifier.weight(1f), size = 13, color = Muted)
            Chip("重新编号", enabled = editable) { if (!saving) rows = rows.renumber() }
        }
        rows.take(if (expanded) rows.size else 3).forEachIndexed { i, move ->
            if (!live && i > 0) HorizontalDivider(thickness = .5.dp, color = LineColor)
            key(move.id, i) {
                val requester = remember { BringIntoViewRequester() }
                LaunchedEffect(locate) {
                    if (locate == i && edit == i) {
                        withFrameNanos { }
                        requester.bringIntoView()
                        locate = -1
                    }
                }
                fun change(m: Move) { if (!saving) rows = rows.changing(i, m) }
                fun reorder(to: Int) {
                    if (saving) return
                    rows = rows.toMutableList().apply { add(to, removeAt(i)) }
                    edit = to
                    expanded = true
                    locate = to
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlanMoveSummary(i, move, live, enabled = editable) {
                        if (saving) return@PlanMoveSummary
                        edit = if (edit == i) -1 else i
                        locate = edit
                    }
                    if (edit == i) {
                        Row(Modifier.bringIntoViewRequester(requester).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (i > 0) Chip("上移", enabled = editable) { reorder(i - 1) }
                            if (i < rows.lastIndex) Chip("下移", enabled = editable) { reorder(i + 1) }
                            if (move.completed == 0) {
                                Chip("替换", enabled = editable) { openPicker(i) }
                                Chip("移除", enabled = editable) {
                                    if (saving) return@Chip
                                    rows = rows.filterIndexed { idx, _ -> idx != i }
                                    edit = -1
                                }
                            } else if (move.completed < move.sets.size) {
                                Chip("只保留已完成组", enabled = editable) {
                                    change(move.copy(sets = move.sets.filter { it.done }))
                                }
                            }
                        }
                        if (!move.cardio) {
                            Label("循环组 · 同号动作依次轮换", color = Muted, size = 13)
                            CircuitChips(move.circuit ?: 0, enabled = editable) { n ->
                                change(move.copy(circuit = n.takeIf { it > 0 }))
                            }
                        }
                        TargetSets(move, live, { !saving }, ::change)
                    }
                }
            }
        }
        if (rows.size > 3) {
            val text = if (expanded) "收起" else "展开全部 ${rows.size} 个动作"
            val toggle: () -> Unit = {
                if (!saving) {
                    expanded = !expanded
                    if (!expanded && edit >= 3) edit = -1
                }
            }
            if (live) Chip(text, modifier = Modifier.fillMaxWidth(), enabled = editable, onClick = toggle)
            else PlanToolButton(Modifier.fillMaxWidth(), enabled = editable, onClick = toggle) {
                Label(text, size = 13)
                Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null, modifier = Modifier.size(16.dp), tint = Muted)
            }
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
            if (!saving && additions.isNotEmpty()) {
                rows = rows + additions.map { it.copy(sets = if (live) listOf(Lift()) else emptyList()) }
                expanded = true
                edit = rows.lastIndex
                locate = edit
                picker = -2
            }
        }) else null
    ) { selected ->
        if (saving) return@ExercisePicker
        if (rows.any { it.id == selected.id }) app.toast("该动作已在计划中")
        else {
            val slot = picker
            picker = -2
            val old = rows.getOrNull(slot)
            if (old != null && !old.compatibleWith(selected)) replacement = slot to selected
            else applyPick(slot, selected)
        }
    }
    replacement?.let { (slot, choice) ->
        Confirm("需要重新设置目标", "「${choice.name}」的计量方式不同。替换后会清空原目标和循环组。",
            { replacement = null }, "替换") {
            replacement = null
            applyPick(slot, choice)
        }
    }
    if (grouping) CircuitEditor(rows, { grouping = false }) {
        if (!saving) rows = it
        grouping = false
    }
}

@Composable
private fun PlanToolButton(
    modifier: Modifier = Modifier, enabled: Boolean, onClick: () -> Unit, content: @Composable RowScope.() -> Unit
) {
    Row(modifier.fitClick(PressStyle.Scale, enabled = enabled, role = Role.Button, onClick = onClick).clip(CircleShape).background(Tint)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

private fun Modifier.planAddOutline() = clip(FormRound).drawWithCache {
    val frame = FormRound.createOutline(size, layoutDirection, this)
    val stroke = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.5.dp.toPx(), 1.dp.toPx())))
    onDrawBehind { drawOutline(frame, Muted.copy(alpha = .45f), style = stroke) }
}

private val targetUnitSpace = Regex(" (?=组|次|层|kg)")

@Composable
internal fun PlanMoveSummary(index: Int, move: Move, live: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val compact = compactForm()
    val row = Modifier.fillMaxWidth().fitClick(enabled = enabled, onClick = onClick)
    val targets = move.targets()
    @Composable fun RowScope.heading() {
        Num((index + 1).toString(), Modifier.padding(end = if (live) 0.dp else 6.dp), color = Muted, size = 13)
        Column(Modifier.weight(1f).padding(vertical = if (live) 12.dp else 0.dp)) {
            Label(move.name, bold = true, size = 14)
            Label(move.muscleLabel, size = 12, color = Muted)
            if (live && compact) Label(targets, size = 12, color = Muted)
        }
        move.circuit?.let {
            Label("循环" + cycleLabel(it), Modifier.clip(CircleShape).background(Tint)
                .padding(horizontal = 6.dp, vertical = 3.dp), size = 11)
        }
    }
    if (live) {
        Line(row) {
            heading()
            if (!compact) Label(targets.removePrefix("目标 "), Modifier.widthIn(max = 135.dp), size = 12)
        }
        return
    }
    // Keep each unit with its value and allow long per-set sequences to wrap after a slash.
    val summary = (if (compact) targets else targets.removePrefix("目标 "))
        .replace(targetUnitSpace, "\u00a0").replace("/", "/\u200b")
    Layout(modifier = row.heightIn(min = 48.dp).padding(vertical = 8.dp), content = {
        Line { heading() }
        Label(summary, size = 12, color = if (compact) Muted else Ink)
    }) { (leading, target), constraints ->
        val available = constraints.copy(minWidth = 0, minHeight = 0)
        val detail = target.measure(available)
        val width = constraints.maxWidth
        val gap = 8.dp.roundToPx()
        val remaining = width - detail.width - gap
        val inline = !compact && remaining >= leading.maxIntrinsicWidth(constraints.maxHeight)
        val title = leading.measure(available.copy(maxWidth = if (inline) remaining else width))
        val contentHeight = if (inline) maxOf(title.height, detail.height) else title.height + detail.height
        val height = maxOf(contentHeight, constraints.minHeight)
        layout(width, height) {
            title.placeRelative(0, if (inline) (height - title.height) / 2 else 0)
            if (inline) detail.placeRelative(width - detail.width, (height - detail.height) / 2)
            else detail.placeRelative(0, title.height)
        }
    }
}

internal fun Move.compatibleWith(other: Move): Boolean = stairs == other.stairs && cardio == other.cardio

internal fun Move.replacedWith(selected: Move, live: Boolean): Move {
    require(completed == 0)
    val compatible = compatibleWith(selected)
    return selected.copy(
        sets = when {
            live -> listOf(Lift())
            compatible -> sets
            else -> emptyList()
        },
        circuit = if (compatible && !selected.cardio) circuit else null
    )
}

@Composable
private fun CircuitChips(code: Int, enabled: Boolean = true, change: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        (0..9).forEach { n ->
            Chip(if (n == 0) "不参与" else cycleLabel(n), code == n, enabled = enabled) { change(n) }
        }
    }
}

@Composable
private fun CircuitEditor(rows: List<Move>, dismiss: () -> Unit, apply: (List<Move>) -> Unit) {
    var codes by rememberSaveable { mutableStateOf(rows.map { it.circuit ?: 0 }) }
    Sheet("循环组", dismiss, footer = {
        Line(Modifier.fillMaxWidth()) {
            Chip("取消", onClick = dismiss)
            Action("应用分组", Modifier.weight(1f)) {
                apply(rows.mapIndexed { index, move ->
                    move.copy(circuit = codes[index].takeIf { !move.cardio && it > 0 })
                })
            }
        }
    }) {
        Label("同字母的动作按列表顺序轮换。选择「不参与」即可移出，有氧动作不参与循环。", size = 13, color = Muted)
        Glass {
            rows.forEachIndexed { i, move ->
                if (i > 0) androidx.compose.material3.HorizontalDivider(color = LineColor)
                Line(Modifier.fillMaxWidth()) {
                    Num("${i + 1}", size = 13, color = Muted)
                    Label(move.name, Modifier.weight(1f), bold = true)
                    Label(when {
                        move.cardio -> "有氧"
                        codes[i] == 0 -> "不参与"
                        else -> "循环${cycleLabel(codes[i])}"
                    }, size = 13, color = Muted)
                }
                if (!move.cardio) CircuitChips(codes[i]) { codes = codes.changing(i, it) }
            }
        }
    }
}

internal fun Move.resizedTo(count: Int): Move {
    require(count in completed..maxOf(20, sets.size))
    if (count >= sets.size) return copy(sets = sets + List(count - sets.size) { sets.lastOrNull()?.reset() ?: Lift() })
    // Completed sets need not form a prefix. Trim pending sets from the end only.
    var retain = count - completed
    return copy(sets = sets.filter { it.done || retain-- > 0 })
}

@Composable
private fun TargetSets(move: Move, live: Boolean, canEdit: () -> Boolean, apply: (Move) -> Unit) {
    val editable = canEdit()
    val sets = move.sets
    val min = if (live) maxOf(move.completed, 1) else 0
    // Live workouts can already have more than the plan editor's 20-set limit.
    val max = if (live) maxOf(20, sets.size) else 20
    var setting by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Line {
        Label("目标组数", Modifier.weight(1f), bold = true)
        if (sets.size > min) Chip("−", enabled = editable) { apply(move.resizedTo(sets.size - 1)) }
        Num(sets.size.toString(), Modifier
            .fitClick(PressStyle.Scale, enabled = editable, role = Role.Button) {
                if (canEdit()) { focus.clearFocus(); setting = true }
            }
            .clip(CircleShape).background(Tint)
            .semantics { contentDescription = "输入目标组数" }
            .padding(horizontal = 14.dp, vertical = 8.dp), size = 18)
        if (sets.size < 20) Chip("＋", enabled = editable) { apply(move.resizedTo(sets.size + 1)) }
    }
    if (setting) {
        var count by rememberSaveable { mutableStateOf(sets.size.toString()) }
        val value = count.toIntOrNull()
        val valid = value != null && value in min..max
        Sheet("目标组数", { setting = false }, footer = {
            Line(Modifier.fillMaxWidth()) {
                Chip("取消") { setting = false }
                Action("应用组数", Modifier.weight(1f), valid && editable) {
                    if (canEdit() && value != null && value in min..max) {
                        apply(move.resizedTo(value))
                        setting = false
                    }
                }
            }
        }) {
            Label("${move.name} · $min 至 $max 组", bold = true)
            Field(count, { if (canEdit()) count = it }, "输入组数",
                Modifier.fillMaxWidth().semantics { contentDescription = "目标组数输入框" }, numeric = true, enabled = editable)
            if (!valid) Label("请输入 $min 至 $max 的整数", size = 13, color = Danger)
            else if (value < sets.size) {
                Label("将从末尾移除 ${sets.size - value} 组未完成目标，已完成组保留。", size = 13, color = Danger)
            }
        }
    }
    if (sets.isEmpty()) Label("留空时开练后自行填写。", color = Muted, size = 13)
    sets.forEachIndexed { index, s ->
        fun change(l: Lift) { apply(move.copy(sets = sets.changing(index, l))) }
        Line {
            Num((index + 1).toString(), size = 14)
            when {
                s.done -> Label("✓  ${s.display(move.stairs)}", Modifier.weight(1f), color = Muted)
                move.stairs -> Field(s.floors, { change(s.copy(floors = it)) }, "层", Modifier.weight(1f), true, enabled = editable)
                move.cardio && !live -> Label("仅记录组数", Modifier.weight(1f), color = Muted)
                else -> {
                    Field(s.weight, { change(s.copy(weight = it)) }, "kg", Modifier.weight(1f), true, enabled = editable)
                    Field(s.reps, { change(s.copy(reps = it)) }, "次", Modifier.weight(1f), true, enabled = editable)
                }
            }
            if (!s.done && sets.size > min) Chip("移除", enabled = editable) {
                apply(move.copy(sets = sets.filterIndexed { j, _ -> j != index }))
            }
        }
    }
    val first = sets.firstOrNull { !it.done }
    if (first != null && sets.count { !it.done } > 1 && (!move.cardio || move.stairs)) {
        Chip("首组目标应用到余下各组", enabled = editable) {
            apply(move.copy(sets = sets.map { if (it.done) it else first }))
        }
    }
}
