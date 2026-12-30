@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Checkbox
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

import java.util.Locale

@Composable
internal fun <T:Any> TrainingLoad(
    app: FitApp, key: Any, load: suspend () -> T, failureLabel: String = "",
    clearOnError: Boolean = false, content: @Composable (T) -> Unit
) {
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(key, app.userId) { mutableStateOf<T?>(null) }
    var error by remember(key, app.userId) { mutableStateOf<String?>(null) }
    if (result == null && error == null) LoadingListSection()
    val revision = app.revision
    val owner = app.userId
    LaunchedEffect(key, owner, revision, app.day, retry) {
        error = null
        try {
            val response = load()
            if (owner == app.userId && revision == app.revision) result = response
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (owner != app.userId || revision != app.revision) return@LaunchedEffect
            if (clearOnError) result = null
            error = listOf(failureLabel, e.message ?: "加载失败").filter { it.isNotBlank() }.joinToString(" · ")
        }
    }
    if (error != null) {
        Line {
            Label(error.orEmpty(), Modifier.weight(1f), color = Muted)
            Chip("重试") { retry++ }
        }
    } else if (result == null) Label("加载中…", color = Muted)
    result?.let { content(it) }
}

@Composable
internal fun TrainingPair(label: String, value: String, suffix: String = "", modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(label, size = 13, color = Muted)
        Line {
            DisplayNum(value, size = 26)
            if (suffix.isNotEmpty()) Label(suffix, size = 13, color = Muted)
        }
    }
}

@Composable
internal fun TrainingStats(app: FitApp) {
    val periods = linkedMapOf("week" to "本周", "month" to "本月", "year" to "全年")
    var period by rememberSaveable { mutableStateOf("week") }
    val selected = period
    val epoch = app.epoch
    val owner = app.userId
    val day = app.day
    val revision = app.revision
    var last by remember(epoch, owner, day) { mutableStateOf<StatsPeriodFrame?>(null) }
    val preview = last?.preview(revision, app.pullRevision)
    val reads = key(epoch, owner, day, revision) {
        val scope = rememberCoroutineScope()
        remember(scope) {
            StatsPeriodReads(scope, mutableStateMapOf()) { target -> readTrainingStats(app.get("/stats?period=$target")) }
        }
    }
    var retry by remember(reads, selected) { mutableIntStateOf(0) }
    var error by remember(reads, selected) { mutableStateOf<String?>(null) }
    LaunchedEffect(reads, selected, retry) {
        fun current() = epoch == app.epoch && owner == app.userId && day == app.day && revision == app.revision
        if (!current()) return@LaunchedEffect
        error = null
        last = preview
        try {
            val data = reads.read(selected)
            if (current() && selected == period) last = StatsPeriodFrame(selected, revision, data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current()) error = e.message ?: "加载失败"
        }
    }
    val totals = reads[selected] ?: preview?.totals(selected)
    val shared = totals ?: preview?.data
    Page(app, "统计", back = false, tabPage = true, actions = {
        Segments(periods.values.toList(), periods.keys.indexOf(selected), contrastSelection = true) {
            period = periods.keys.elementAt(it)
        }
    }) {
        if (error != null) {
            Line {
                Label(error.orEmpty(), Modifier.weight(1f), color = Muted)
                Chip("重试") { retry++ }
            }
        } else if (shared == null) Label("加载中…", color = Muted)
        shared?.let { data ->
            val minutes = totals?.let { workoutMinutes(it.durationSec) }
            val placeholder = if (error == null) "…" else "—"
            val compact = compactForm()
            val numberSize = if (compact) 24 else 31
            Glass(Modifier.padding(top = 5.dp), verticalInset = 18.dp) {
                Line {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label("${periods[selected]}训练", size = 13, color = Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            DisplayNum(totals?.count?.toString() ?: placeholder, Modifier.alignByBaseline(), numberSize)
                            if (totals != null) Label("次", Modifier.alignByBaseline(), size = 13, color = Muted)
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label("总训练时长", size = 13, color = Muted)
                        val digits = FitType.metric.toSpanStyle().copy(color = Ink, fontSize = numberSize.sp)
                        if (minutes == null) DisplayNum(placeholder, size = numberSize)
                        else Text(buildAnnotatedString {
                            if (minutes >= 60) {
                                withStyle(digits) { append((minutes / 60).toString()) }
                                append(" 小时 ")
                            }
                            withStyle(digits) { append((minutes % 60).toString()) }
                            append(if (minutes >= 60) " 分" else " 分钟")
                        }, color = Muted, fontSize = 13.sp, lineHeight = (numberSize * 1.19f).sp)
                    }
                }
            }
            val weeks = data.weekly
            val max = weeks.max().coerceAtLeast(1)
            Glass {
                Line {
                    Label("近 4 周训练次数", Modifier.weight(1f), bold = true)
                    val average = weeks.average()
                    Num(String.format(Locale.ROOT, "周均 %.1f 次", average), size = 13, color = Muted)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 140.dp), verticalAlignment = Alignment.Bottom) {
                    weeks.forEachIndexed { i, n ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Num(n.toString(), size = 12)
                            Box(Modifier.width(28.dp).height((n * 78f / max).coerceAtLeast(2f).dp)
                                .background(if (i == weeks.lastIndex) Ink else Muted.copy(alpha = 0.35f), RoundedCornerShape(8.dp)))
                            Label(when (val ago = weeks.lastIndex - i) {
                                0 -> "本周"
                                1 -> "上周"
                                else -> "$ago 周前"
                            }, size = 12, color = Muted)
                        }
                    }
                }
            }
            Glass {
                val prs = data.records
                Line {
                    Label("个人最好成绩",Modifier.weight(1f),bold=true)
                    Num("${prs.size} 项",size=13,color=Muted)
                }
                if (prs.isEmpty()) {
                    Label("还没有个人纪录", bold = true)
                    Label("完成一次力量训练后，在这里查看每个动作的最好成绩。", size = 13, color = Muted)
                }
                else Column(Modifier.padding(top = 2.dp)) {
                    prs.forEach { pr ->
                        HorizontalDivider(color = LineColor, thickness = 0.5.dp)
                        Line(Modifier.fillMaxWidth().fitClick { app.go("exercise-detail", pr.exerciseId) }
                            .padding(vertical = 14.dp)) {
                            Label(pr.name, Modifier.weight(1f), size = 14)
                            Text(pr.lift.recordText(), style = FitType.number, fontSize = 14.sp, color = Ink)
                            Label(pr.date.toString().drop(5).replace("-", "月") + "日", size = 12, color = Muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExercisePicker(
    app: FitApp, dismiss: () -> Unit, existing: Set<Long> = emptySet(),
    pickMany: ((List<Move>) -> Unit)? = null, pick: (Move) -> Unit
) {
    var multiple by remember { mutableStateOf(false) }
    var ordered by remember { mutableStateOf(emptyList<Move>()) }
    val choose: (Move) -> Unit = { move ->
        when {
            !multiple -> pick(move)
            move.id in existing -> app.toast("该动作已在计划中")
            ordered.any { it.id == move.id } -> ordered = ordered.filterNot { it.id == move.id }
            else -> ordered = ordered + move
        }
    }
    Sheet("选择动作", dismiss, footer = if (multiple) ({
        Action("按顺序添加 ${ordered.size} 个动作", Modifier.fillMaxWidth(), ordered.isNotEmpty()) {
            pickMany?.invoke(ordered)
        }
    }) else null, header = if (pickMany != null) ({
        Label("选择动作", Modifier.weight(1f), size = 20, bold = true)
        Chip(if (multiple) "取消多选" else "多选", multiple) {
            multiple = !multiple
            ordered = emptyList()
        }
    }) else null) {
        ExerciseList(app, choose, if (multiple) ordered else null, existing)
    }
}

@Composable
internal fun TrainingCreateButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).fitClick(press = PressStyle.Scale, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.glassFrame(CircleShape, FloatFrost).heightIn(min = 40.dp)
            .padding(horizontal = 15.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(fontSize = 16.sp)) { append("＋") }
                append(" $label")
            }, color = Ink, style = FitType.body, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun ExerciseLibrary(app: FitApp) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val muscle = rememberSaveable { mutableStateOf("") }
    val selecting = remember(app.userId) { mutableStateOf(false) }
    Page(app, "动作库", headerGap = 6.dp, restoreList = true, actions = {
        if (selecting.value) Chip("取消") { dispatcher?.onBackPressed() }
        else TrainingCreateButton("新增") { adding = true }
    }, onBack = { dispatcher?.onBackPressed() ?: app.back() }) {
        ExerciseList(app, filter = muscle, multiMode = selecting)
    }
    if (adding) CreateExercise(app, null, { adding = false }, muscle.value)
}

@Composable
private fun CreateExercise(
    app: FitApp, source: Obj?, dismiss: () -> Unit, filter: String, pick: ((Move) -> Unit)? = null
) {
    var name by rememberSaveable { mutableStateOf(source?.str("name").orEmpty()) }
    var muscle by rememberSaveable { mutableStateOf(initialMuscle(source, filter)) }
    var busy by remember { mutableStateOf(false) }
    Sheet(if (source == null) "新增动作" else "复制为自定义动作", dismiss, canDismiss = { !busy }) {
        if (source != null) Label("将创建独立动作，不继承原动作的个人纪录和上次提示，历史训练不变。",
            size = 13, color = Muted)
        Line {
            Label("动作名称", Modifier.weight(1f), bold = true)
            val left = 64 - name.length
            Label(if (left >= 0) "还能输入 $left 字" else "超出 ${-left} 字",
                size = 12, color = if (left < 0) Danger else Muted)
        }
        Field(name, { name = it }, "例如：哑铃推举", Modifier.fillMaxWidth(), enabled = !busy)
        Label("肌群", bold = true)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            muscleNames.forEach { (k, v) -> Chip(v, muscle == k, enabled = !busy) { if (!busy) muscle = k } }
        }
        if (source?.str("metric") == "floors") Label("自定义动作按重量和次数记录，无法复制层数口径。", color = Muted)
        Action("创建", Modifier.fillMaxWidth(), !busy && name.isNotBlank() && name.length <= 64) {
            busy = true
            app.run {
                try {
                    val saved = app.post("/exercises", json("name" to name.trim(), "muscle" to muscle)) as Obj
                    dismiss()
                    pick?.invoke(Move.exercise(saved))
                } finally { busy = false }
            }
        }
    }
}

internal fun initialMuscle(source: Obj?, filter: String): String =
    source?.str("muscle")?.takeIf { it in muscleNames } ?: filter.takeIf { it in muscleNames } ?: "chest"

private const val ExerciseBatch = 60

@Composable
internal fun MuscleFilters(counts: Map<String, Int>, selected: String, change: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().glassFrame(CircleShape).padding(4.dp)
        .horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        (mapOf("" to "全部") + muscleNames).forEach { (key, name) ->
            val active = selected == key
            val count = counts[key] ?: 0
            Text(buildAnnotatedString {
                append(name)
                if (count > 0) withStyle(FitType.detailNumber.toSpanStyle().copy(color = LoginHint)) {
                    append(" $count")
                }
            }, Modifier.clip(CircleShape).selectionTint(active, Tint)
                .fitSelectable(active, role = Role.Tab) { if (!active) change(key) }
                .padding(horizontal = 15.dp, vertical = 7.dp),
                style = FitType.body, fontSize = 13.sp, lineHeight = 18.sp,
                color = if (active) Ink else Muted, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
        }
    }
}

@Composable
private fun ExerciseList(
    app: FitApp, pick: ((Move) -> Unit)? = null, ordered: List<Move>? = null, existing: Set<Long> = emptySet(),
    filter: MutableState<String> = rememberSaveable { mutableStateOf("") },
    multiMode: MutableState<Boolean> = remember(app.userId) { mutableStateOf(false) }
) {
    var muscle by filter
    var search by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable { mutableIntStateOf(ExerciseBatch) }
    var selected by remember(app.userId) { mutableStateOf(emptySet<Long>()) }
    var selecting by multiMode
    fun cancelSelection() {
        selecting = false
        selected = emptySet()
    }
    var confirm by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var copy by remember { mutableStateOf<Obj?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun deleteExercises(ids: List<Long>) {
        if (busy || ids.isEmpty()) return
        busy = true
        app.run {
            try {
                app.post("/exercises/batch-delete", json("ids" to ids))
                cancelSelection()
            } finally { busy = false }
        }
    }
    BackHandler(selecting) { if (!busy) cancelSelection() }
    LibrarySearch(search, "搜索动作（中英文都行）", softHint = true) { search = it; limit = ExerciseBatch }
    TrainingLoad(app, "exercises", { (app.get("/exercises") as Arr).objects() }) { all ->
        val counts = remember(all) { all.groupingBy { it.str("muscle") }.eachCount() }
        MuscleFilters(counts, muscle) {
            muscle = it
            limit = ExerciseBatch
        }
        if (pick != null) Chip("＋ 新建自定义动作") { adding = true }
        val matches = remember(all, muscle, search) {
            val q = search.trim()
            all.filter { e ->
                (muscle.isBlank() || muscle == e.str("muscle")) &&
                    (e.str("name").contains(q, true) || e.str("nameEn").contains(q, true))
            }
        }
        if (selecting) {
            val focusManager = LocalFocusManager.current
            val scope = matches.filter { !it.optBoolean("preset") || it.optBoolean("archived") }
                .mapTo(mutableSetOf()) { it.getLong("id") }
            LaunchedEffect(all) {
                val valid = all.filter { !it.optBoolean("preset") || it.optBoolean("archived") }
                    .map { it.getLong("id") }.toSet()
                if (!valid.containsAll(selected)) {
                    selected = selected.intersect(valid)
                    confirm = false
                }
            }
            PageBottom {
                Line(Modifier.fillMaxWidth().glassFrame(FitRound, FloatFrost).padding(8.dp)) {
                    Label("已选 ${selected.size} 项", Modifier.weight(1f), size = 13, bold = true)
                    Chip(if (scope.isNotEmpty() && selected.containsAll(scope)) "取消全选" else "全选") {
                        if (!busy) selected = selected.toggleScope(scope)
                    }
                    if (selected.isNotEmpty() && !busy) Chip("删除") {
                        focusManager.clearFocus()
                        confirm = true
                    }
                }
            }
        }
        Glass(verticalInset = 11.dp) {
            Line(Modifier.fillMaxWidth()) {
                Label("${muscleNames[muscle] ?: "全部"} · ${matches.size} 个", size = 13, color = Muted)
                Spacer(Modifier.weight(1f))
                if (ordered != null) Label("按选择顺序添加", size = 12, color = Muted)
                else if (pick != null) Label("点选动作后返回", size = 12, color = Muted)
                else if (!selecting) Label("长按自定义或已下架的动作可批量删除", size = 11, color = Muted)
            }
            if (matches.isEmpty()) {
                val emptyTitle = if (search.isNotBlank()) "没有匹配的动作" else "这一类还没有动作"
                val emptyHint = when {
                    pick != null -> "点上方「新建自定义动作」，创建后即可选用。"
                    selecting -> "换个搜索词，或切换肌群。"
                    else -> "点右上角「新增」，建一个自定义动作。"
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label(emptyTitle, bold = true)
                    Label(emptyHint, size = 13, color = Muted)
                }
            }
            matches.take(limit).forEachIndexed { index, e ->
                if (index > 0 || pick == null) HorizontalDivider(thickness = .5.dp, color = LineColor)
                val id = e.getLong("id")
                val archived = e.optBoolean("archived")
                val order = ordered?.indexOfFirst { it.id == id } ?: -1
                val editable = !e.optBoolean("preset") || archived
                val toggle = {
                    if (editable && !busy) {
                        selecting = true
                        selected = selected.toggleScope(setOf(id))
                    }
                }
                if (archived && e.optBoolean("preset") && pick == null && !selecting) {
                    ArchivedExerciseRow(e, enabled = !busy, onSelect = toggle,
                        onCopy = { copy = e }, onDelete = { deleteExercises(listOf(id)) },
                        onDetails = { app.go("exercise-detail", id) })
                    return@forEachIndexed
                }
                val interaction = if (selecting) Modifier.fitToggleable(
                    value = id in selected, enabled = editable && !busy, role = Role.Checkbox,
                    onValueChange = { toggle() }
                ) else Modifier.fitCombinedClick(
                    onClick = { if (pick != null) pick(Move.exercise(e)) else app.go("exercise-detail", id) },
                    onLongClick = if (editable && pick == null) toggle else null,
                    onLongClickLabel = "选择删除"
                )
                Line(Modifier.clip(RoundedCornerShape(12.dp))
                    .then(if (selecting || ordered != null) key(id) {
                        Modifier.selectionTint(id in selected || order >= 0)
                    } else Modifier)
                    .then(interaction).padding(vertical = 5.5.dp)) {
                    if (selecting) Checkbox(checked = id in selected, onCheckedChange = null,
                        enabled = editable && !busy)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Label(e.str("name"), bold = true)
                        Label(muscleNames[e.str("muscle")] ?: e.str("muscle"), size = 13, color = Muted)
                    }
                    if (ordered != null && id in existing) Label("已添加", color = Muted, size = 13)
                    else if (order >= 0) Num((order + 1).toString(), color = Accent, size = 18)
                    else if (pick != null) Label("＋", color = Accent, size = 21)
                    else if (editable && !selecting) Chip("自定义") { toggle() }
                    if (pick == null && !selecting) Label("›", size = 20, color = Muted)
                }
            }
            // /exercises returns the entire catalogue. Only compose the next batch when its
            // boundary enters the clipped viewport, both in the library and in the picker.
            if (limit < matches.size) key(limit, muscle, search) {
                var atEnd by remember { mutableStateOf(false) }
                Spacer(Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned {
                    atEnd = !it.boundsInWindow().isEmpty
                })
                if (atEnd) LaunchedEffect(Unit) { limit += ExerciseBatch }
            }
        }
    }
    if (adding || copy != null) CreateExercise(app, copy, { copy = null; adding = false }, muscle, pick)
    if (confirm) Confirm("删除 ${selected.size} 个动作？", "已完成的历史训练不受影响。已下架的预置只对自己隐藏。",
        { confirm = false }, confirmText = "删除", destructive = true) {
        confirm = false
        deleteExercises(selected.toList())
    }
}

private enum class ArchivedPrompt { Menu, Delete }

@Composable
internal fun ArchivedExerciseRow(
    exercise: Obj, enabled: Boolean, onSelect: () -> Unit, onCopy: () -> Unit,
    onDelete: () -> Unit, onDetails: () -> Unit
) {
    val name = exercise.str("name")
    val muscle = exercise.str("muscle")
    var prompt by remember(exercise.getLong("id")) { mutableStateOf<ArchivedPrompt?>(null) }
    Line(Modifier.clip(RoundedCornerShape(12.dp)).fitCombinedClick(
        enabled = enabled, press = PressStyle.Card, role = Role.Button, onClickLabel = "打开动作菜单",
        onLongClick = onSelect, onLongClickLabel = "选择删除", onClick = { prompt = ArchivedPrompt.Menu }
    ).padding(vertical = 5.5.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(name, Modifier.weight(1f, fill = false), bold = true)
                Label("已下架", Modifier.background(Tint, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
                    size = 11, color = Muted)
            }
            Label(muscleNames[muscle] ?: muscle, size = 13, color = Muted)
        }
        Label("›", size = 20, color = Muted)
    }
    when (prompt) {
        ArchivedPrompt.Menu -> FoodChoiceSheet(
            dismiss = { prompt = null },
            choices = listOf(
                "复制一份为自定义动作" to { prompt = null; onCopy() },
                "删除（只对自己隐藏）" to { prompt = ArchivedPrompt.Delete },
                "查看动作详情" to { prompt = null; onDetails() }
            )
        )
        ArchivedPrompt.Delete -> Confirm("删除动作",
            "「$name」已下架，删除后只会从你的动作库隐藏，过去的训练和计划都不受影响。",
            { prompt = null }, confirmText = "删除", destructive = true) {
            prompt = null
            onDelete()
        }
        null -> Unit
    }
}

@Composable
internal fun ExerciseInfo(app: FitApp, id: Long) {
    Page(app, "动作详情", insetBack = true) {
        TrainingLoad(app, id, {
            try {
                ExerciseResult(app.get("/exercises/$id") as Obj)
            } catch (e: ApiError) {
                when (e.code) {
                    403 -> ExerciseResult(null, "当前无权查看这个动作")
                    404 -> ExerciseResult(null, "动作不存在或已删除")
                    else -> throw e
                }
            }
        }, clearOnError = true) { result ->
            if (result.data == null) Glass {
                Label(result.reason, bold = true)
                Chip("返回上一页") { app.back() }
            } else ExerciseDetails(result.data) { frame ->
                RemoteImage(app, "/exercises/$id/media?kind=gif", frame, fit = true)
            }
        }
    }
}

private data class ExerciseResult(val data: Obj?, val reason: String = "")

@Composable
internal fun ExerciseDetails(e: Obj, demo: @Composable (Modifier) -> Unit) {
    val preset = e.optBoolean("preset")
    val media = e.optBoolean("media")
    val target = e.str("target")
    if (media) Glass {
        demo(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 230.dp)
            .fillMaxWidth().aspectRatio(1f).clip(FormRound).background(Surface))
        Label("动图 © Gym visual", Modifier.align(Alignment.CenterHorizontally), color = Muted, size = 12)
    }
    Glass {
        Line {
            Label(e.str("name"), Modifier.weight(1f), size = 22, bold = true)
            if (!preset) Label("自定义", size = 13, color = Muted)
            else if (e.optBoolean("archived")) Label("已下架", size = 13, color = Muted)
        }
        if (e.str("nameEn").isNotBlank()) Label(e.str("nameEn"), color = Muted)
        if (e.str("metric") == "floors") Label("按层数记录", size = 13, color = Muted)
    }
    Glass {
        Label("练到哪里", bold = true)
        val muscles = e.arr("secondary")
        listOf(
            "肌群" to (muscleNames[e.str("muscle")] ?: e.str("muscle")),
            "器械" to e.str("equipment"),
            "主要目标肌" to target,
            "辅助肌群" to (0 until muscles.length()).joinToString("、") { muscles.optString(it) }
        ).forEach { (label, value) ->
            if (value.isNotBlank()) Line {
                Label(label, color = Muted, size = 14)
                Text(value, Modifier.weight(1f), color = Ink, textAlign = TextAlign.End)
            }
        }
    }
    val steps = e.arr("steps")
    if (!media && steps.length() == 0 && target.isBlank()) {
        Text(if (preset) "这个动作还没有动图和要领。" else "自定义动作没有动图和要领。",
            Modifier.fillMaxWidth(), color = Muted, fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
    }
    if (steps.length() > 0) Glass {
        Label("动作要领", bold = true)
        repeat(steps.length()) { i ->
            Line {
                Num("${i + 1}", size = 15, color = Accent)
                Label(steps.getString(i), Modifier.weight(1f))
            }
        }
        Label("要领译自开源动作数据集，仅供参考", size = 13, color = Muted)
    }
}
