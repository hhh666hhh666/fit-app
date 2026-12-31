@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal fun beatsRecord(lift: Lift, previous: Lift?): Boolean {
    val kg = lift.weight.toDoubleOrNull() ?: return false
    val reps = lift.reps.toIntOrNull() ?: return false
    val last = previous?.weight?.toDoubleOrNull() ?: return true
    return kg > last || kg == last && reps > (previous.reps.toIntOrNull() ?: 0)
}

internal fun Move.records(best: Lift?): Set<Int> {
    if (cardio || id == null) return emptySet()
    var max = best
    return sets.indices.filter { i ->
        if (sets[i].done && beatsRecord(sets[i], max)) {
            max = sets[i]
            true
        } else false
    }.toSet()
}

// 连续输入期间只写最新一帧。所有保存均校验版本，避免旧页面覆盖已结算或新建的会话。
private class LiveDraft(private val app: FitApp, initial: TrainingState) {
    var state by mutableStateOf(initial)
    var work by mutableStateOf(requireNotNull(initial.active))
    var writing by mutableStateOf(false)
    var submitting by mutableStateOf(false)
    var issue by mutableStateOf("")
    val setFeedback = SetFeedback()
    val dirty get() = writing || issue.isNotEmpty()
    private var confirming by mutableStateOf(false)
    private var failedTransition: (() -> Unit)? = null
    val locked get() = submitting || state.pending != null || confirming
    private var expected = initial.version

    fun edit(next: Workout) {
        if (locked) return
        if (work.current != next.current || work.block.sets.size != next.block.sets.size) setFeedback.dismiss()
        work = next
        issue = ""
        if (writing) return
        writing = true
        app.run {
            try {
                do {
                    val snapshot = work
                    val updated = app.changeTraining(expected) { it.update(snapshot) }
                    expected = updated.version
                    state = updated
                } while (snapshot != work)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = "未保存到本机 · ${e.message ?: "请重试"}"
            } finally {
                writing = false
            }
        }
    }

    // 组完成、撤销和暂停在 Room 写入成功后才切换界面。失败保留原动作和原始时刻供重试。
    private fun transition(next: Workout, acknowledged: () -> Unit = {}) {
        if (dirty || submitting || state.pending != null) return
        setFeedback.dismiss()
        confirming = true
        writing = true
        app.run {
            try {
                val updated = app.changeTraining(expected) { it.update(next) }
                expected = updated.version
                state = updated
                work = next
                failedTransition = null
                confirming = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = "未保存到本机 · ${e.message ?: "请重试"}"
                failedTransition = { transition(next, acknowledged) }
            } finally { writing = false }
            if (issue.isBlank()) acknowledged()
        }
    }

    fun retry() {
        val failed = failedTransition
        if (failed == null) edit(work) else {
            issue = ""
            failed()
        }
    }

    fun togglePause() = transition(work.pauseAt(System.currentTimeMillis()))
    fun undo(index: Int) = transition(work.undo(index))

    fun complete(index: Int, pr: Boolean, feedback: () -> Unit) {
        if (dirty || locked) return
        val acknowledged = setFeedback.acknowledgement(work.current, index, pr, feedback) ?: return
        val row = work
        val next = runCatching { row.complete(index, System.currentTimeMillis()) }
            .getOrElse { app.toast(it.message ?: "请检查本组数据"); return }
        // 先持久化下一动作，再短暂展示刚完成的组。退到后台不会丢失进度。
        transition(next, acknowledged)
    }

    fun close(onFinished: (Long?) -> Unit = { id ->
        if (id == null) app.home() else app.go("summary", id)
    }) {
        if (dirty || locked) return
        submitting = true
        app.run {
            try {
                val id = app.finishTraining(expected, now = System.currentTimeMillis())
                onFinished(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reload()
                app.toast(if (state.pending != null) "结果未确认，请先核对训练日志" else e.message ?: "提交失败")
            } finally { submitting = false }
        }
    }

    private suspend fun reload() {
        state = app.readWorkout()
        expected = state.version
        state.active?.let { work = it }
    }

    fun verify(id: Long?) {
        if (state.pending == null || submitting) return
        submitting = true
        app.run {
            try {
                val result = requireNotNull(app.finishTraining(state.version, matched = id))
                app.go("summary", result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reload()
                app.toast(e.message ?: "请再核对一次")
            } finally { submitting = false }
        }
    }
}

@Composable
internal fun SessionScreen(app: FitApp) {
    var retry by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf<TrainingState?>(null) }
    LaunchedEffect(retry) {
        loadError = ""
        try { loaded = app.openTraining() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadError = "训练数据暂时无法读取，原进度仍保留" }
    }
    val initial = loaded
    if (initial?.active == null) {
        Page(app, "训练") {
            when {
                loadError.isNotEmpty() -> { Label(loadError); Chip("重试") { retry++ } }
                initial == null -> Label("正在恢复…")
                else -> {
                    Label("没有进行中的训练", color = Muted)
                    initial.result?.let { Chip("查看最近汇总") { app.go("summary", it) } }
                    Action("开始训练") { app.go("start") }
                }
            }
        }
        return
    }
    val model = remember(initial) { LiveDraft(app, initial) }
    var ending by remember(model) { mutableStateOf(false) }
    if (model.submitting) {
        BackHandler { app.toast("正在提交，请稍候") }
        Page(app, "正在提交", back = false) { Label("正在保存「${model.work.title}」…") }
    } else if (model.state.pending != null) CheckWorkout(app, model)
    else {
        ActiveSession(app, model) { ending = true }
        if (ending) EndSessionConfirm(model.work, dismiss = { ending = false }) {
            ending = false
            model.close()
        }
    }
}

@Composable
private fun CheckWorkout(app: FitApp, model: LiveDraft) {
    val work = model.work
    val payload = model.state.pending?.obj("body") ?: return
    WorkoutVerification(app, read = { app.get(it) as Arr }, verify = model::verify) {
        Glass {
            Label(work.title, bold = true)
            Label("${work.doneCount} 组 · ${workoutClock(payload.optInt("durationSec"))} · ${work.kcal.ifEmpty { "未填" }} 大卡")
            work.blocks.filter { it.completed > 0 }.forEach { m ->
                Label(m.name + "  " + m.sets.filter { it.done }.joinToString("、") { it.display(m.stairs) }, size = 13)
            }
        }
    }
}

@Composable
private fun SessionClock(model: LiveDraft) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(model) {
        var previous = now
        while (true) {
            now = System.currentTimeMillis()
            val w = model.work
            if (!w.clockWarning && (now < previous || now < w.lastTime) && !model.dirty && !model.locked) {
                model.edit(w.copy(clockWarning = true))
            }
            previous = now
            delay(500)
        }
    }
    val w = model.work
    SessionClockBar(w.paused, workoutClock(w.seconds(now)), !model.dirty && !model.locked) { model.togglePause() }
}

@Composable
internal fun SessionClockBar(paused: Boolean, elapsed: String, enabled: Boolean, toggle: () -> Unit) {
    val dim = workoutProgress(if (paused) 1f else 0f)
    Line(Modifier.fitClick(PressStyle.Scale, enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = toggle)
        .glassFrame(CircleShape)
        .padding(horizontal = 17.dp, vertical = 10.dp)) {
        Canvas(Modifier.size(8.dp)) {
            val radius = size.minDimension / 2
            val stroke = 1.5.dp.toPx()
            drawCircle(Wash, radius + 4.dp.toPx(), alpha = 1f - dim.value)
            drawCircle(Accent, radius, alpha = 1f - dim.value)
            drawCircle(Muted, radius - stroke / 2, alpha = dim.value, style = Stroke(stroke))
        }
        Label(if (paused) "已暂停" else "训练中", size = 13, bold = true)
        DisplayNum(elapsed, Modifier.weight(1f, fill = false), size = 19)
        Box(Modifier.size(32.dp).background(Tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                if (paused) "继续计时" else "暂停计时", Modifier.size(18.dp), tint = Ink)
        }
    }
}

@Composable
internal fun SessionHeader(
    kcal: String, editable: Boolean, opacity: Float, compact: Boolean,
    change: (String) -> Unit, clock: @Composable () -> Unit
) {
    // 两块先按可用宽度各自测量。跨小时变宽时只移动消耗栏，不重建输入框。
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        clock()
        if (compact) SessionCalories(kcal, editable, opacity, compact = true, change = change)
        else Line {
            Label("消耗", size = 12, color = Muted)
            SessionCalories(kcal, editable, opacity, compact = false, change = change)
            Label("大卡", size = 12, color = Muted)
        }
    }) { (timer, burn), constraints ->
        val available = constraints.copy(minWidth = 0)
        val status = timer.measure(available)
        val calories = burn.measure(available)
        val width = constraints.maxWidth
        val inline = !compact && status.width + 8.dp.roundToPx() + calories.width <= width
        val height = if (inline) maxOf(status.height, calories.height)
            else status.height + 12.dp.roundToPx() + calories.height
        layout(width, height) {
            status.placeRelative(0, if (inline) (height - status.height) / 2 else 0)
            if (inline) calories.placeRelative(width - calories.width, (height - calories.height) / 2)
            else calories.placeRelative(0, height - calories.height)
        }
    }
}

@Composable
private fun SessionCalories(value: String, enabled: Boolean, opacity: Float, compact: Boolean, change: (String) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val hint = if (compact) "消耗 · 大卡" else "消耗大卡"
    val field = if (compact) Modifier.fillMaxWidth().heightIn(min = 46.dp) else Modifier.width(61.dp)
    val fade = workoutProgress(opacity)
    BasicTextField(value, change, field.graphicsLayer { alpha = fade.value }
        .background(FloatFrost, shape).border(.5.dp, FrostEdge, shape)
        .semantics { contentDescription = hint }
        .padding(horizontal = if (compact) 7.dp else 0.dp, vertical = if (compact) 12.dp else 8.dp),
        enabled = enabled, singleLine = true, cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (compact) KeyboardType.Decimal else KeyboardType.Number),
        textStyle = TextStyle(color = Ink, fontSize = if (compact) 16.sp else 15.sp, fontFamily = Digits,
            fontWeight = FontWeight.Bold, textAlign = if (compact) TextAlign.Start else TextAlign.Center),
        decorationBox = { input ->
            Box(contentAlignment = if (compact) Alignment.CenterStart else Alignment.Center) {
                if (value.isEmpty()) Label(if (compact) hint else "—", size = if (compact) 14 else 13, color = Muted)
                input()
            }
        })
}

@Composable
internal fun SessionMoveChip(move: Move, active: Boolean, compact: Boolean, enabled: Boolean, select: () -> Unit) {
    // 选中态让橙边直接包住白底，避免玻璃高光盖住外圈。
    val frame = if (active) Modifier.actionShadow(FormRound).clip(FormRound)
        .background(Surface).border(1.dp, Accent, FormRound)
    else Modifier.glassFrame(FormRound)
    Column(Modifier.widthIn(min = 104.dp, max = 172.dp)
        .semantics { selected = active }
        .fitClick(PressStyle.Scale, enabled = enabled, onClick = select).then(frame)
        .padding(horizontal = 16.dp).padding(top = 10.dp, bottom = if (compact) 10.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(move.name, size = 14, bold = true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!active && move.completed == move.sets.size)
                Icon(Icons.Rounded.Check, "动作已完成", Modifier.size(14.dp), tint = Accent)
            Num("${move.completed}/${move.sets.size}", size = 13, color = if (active) Deep else Muted)
        }
    }
}

@Composable
private fun ActiveSession(app: FitApp, model: LiveDraft, askToEnd: () -> Unit) {
    var discard by remember { mutableStateOf(false) }
    val w = model.work
    val feedback = LocalHapticFeedback.current
    var records by remember { mutableStateOf<Map<Long, Lift>?>(null) }
    LaunchedEffect(w.startedAt) {
        try {
            records = (app.get("/stats?period=week") as Obj).getJSONArray("prs")
                .objects().associate { it.getLong("exerciseId") to Lift.fromApi(it) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* 无历史时不猜纪录 */ }
    }
    BackHandler {
        when {
            model.issue.isNotBlank() -> discard = true
            model.writing -> app.toast("正在保存进度")
            else -> app.back()
        }
    }
    val receipt = model.setFeedback.visible()
    val index = receipt?.move ?: w.current
    val current = w.blocks[index]
    val removedSets = remember(model, w.blocks.size) {
        List(w.blocks.size) { mutableStateOf<RemovedSet?>(null) }
    }
    val next = w.next(index)
    val chips = rememberLazyListState(initialFirstVisibleItemIndex = index)
    FollowSessionMove(chips, index)
    val compact = compactForm()
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(Modifier.fillMaxSize().padding(horizontal = PageGutter).padding(top = 19.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 14.dp)) {
        val canEdit = !w.paused && !model.locked
        val kcalAlpha = if (w.paused) .72f else 1f
        fun calories(value: String) {
            if (canEdit) model.edit(model.work.copy(kcal = value.filter(Char::isDigit).take(5)))
        }
        SessionHeader(w.kcal, canEdit, kcalAlpha, compact, ::calories) { SessionClock(model) }
        if (model.issue.isNotBlank()) Line {
            Label(model.issue, Modifier.weight(1f), size = 13, color = Danger)
            Chip("重试") { model.retry() }
        }
        if (w.clockWarning) Label("设备时间发生变化，请核对时长", color = Danger, size = 13)
        LazyRow(state = chips, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(w.blocks) { i, move ->
                SessionMoveChip(move, index == i, compact, enabled = !model.locked) {
                    model.setFeedback.dismiss()
                    if (model.work.current != i) model.edit(model.work.copy(current = i))
                }
            }
        }
        w.circuitHint(index)?.let {
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Spacer(Modifier.size(5.dp).background(Muted, CircleShape))
                Label(it, color = Muted, size = 13, bold = true)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val arrival = Modifier.moveArrival(index)
            key(index) {
                val pr = records?.let { current.records(it[current.id]) } ?: emptySet()
                SessionMoveCard(app, current, if (next?.first == index) next.second else -1,
                    pr, receipt?.row, canEdit && index == w.current, !model.dirty,
                    onChange = { move ->
                        // 切动作或完成一组后，上一输入框迟到的 IME 事件不能覆盖新进度。
                        val latest = model.work
                        if (latest.current == index && !latest.paused && latest.block.completed == current.completed)
                            model.edit(latest.replace(move))
                    },
                    onComplete = complete@{ n ->
                        if (model.work.current != index) return@complete
                        val best = current.records(records?.get(current.id)).lastOrNull()?.let { current.sets[it] }
                            ?: records?.get(current.id)
                        val record = records != null && !current.cardio && current.id != null &&
                            beatsRecord(current.sets[n], best)
                        model.complete(n, record) {
                            feedback.performHapticFeedback(if (record) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
                        }
                    }, onUndo = { n -> if (model.work.current == index) model.undo(n) },
                    editPlan = { if (!model.dirty) app.go("plan-edit", arg = "live") },
                    paused = w.paused, removedSet = removedSets[index], modifier = arrival,
                    coolingDown = model.setFeedback.coolingDown())
                Label("长按组次可删除这一组，或取消完成", Modifier.align(Alignment.CenterHorizontally), size = 12, color = Muted)
            }
        }
        if (!keyboard) SessionDock(w, compact, !model.dirty && !model.locked) {
            model.setFeedback.dismiss()
            if (model.work.allSetsDone) model.close() else askToEnd()
        }
    }
    if (discard) Confirm("放弃未保存的输入？", "离开后只能恢复到上一次已保存的状态。",
        { discard = false }, "放弃", true) { app.back() }
}

// 两步都叠在发起操作的主页面上。只在用户主动继续或核对结果时才打开训练。
@Composable
internal fun WorkoutQuickActions(app: FitApp, dismiss: () -> Unit) {
    val origin = remember { app.stack.last() }
    var draft by remember { mutableStateOf<LiveDraft?>(null) }
    LaunchedEffect(app) {
        try {
            val state = app.openTraining()
            if (state.active == null) {
                dismiss()
                app.toast("当前没有进行中的训练")
            } else draft = LiveDraft(app, state)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            dismiss()
            app.toast("暂时无法读取训练，原进度仍保留")
        }
    }
    val model = draft ?: return
    var ending by remember { mutableStateOf(false) }
    val work = model.state.active
    if (work == null) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    val pending = ending && model.state.pending != null
    val resume = {
        dismiss()
        app.go("session")
    }
    val total = work.blocks.sumOf { it.sets.size }
    val done = work.doneCount
    val remaining = total - done
    Confirm(
        title = when {
            !ending -> if (work.paused) "训练已暂停" else "训练进行中"
            pending -> "结果待核实"
            done > 0 && remaining > 0 -> "提前结束训练？"
            else -> "结束本次训练？"
        },
        message = when {
            !ending -> "${work.title} · 已完成 $done/$total 组"
            pending -> "上次保存的结果还没确认，请先核对训练日志，避免重复记录。"
            else -> endMessage(done, remaining)
        },
        onDismiss = dismiss,
        dismissText = if (ending) "取消" else "继续上次",
        onDismissAction = if (ending) dismiss else resume,
        confirmText = when {
            !ending -> "结束训练"
            pending -> "去核对"
            done == 0 -> "确认结束"
            else -> "保存并结束"
        },
        buttons = if (ending) ConfirmButtons.TrainingEnd else ConfirmButtons.TrainingChoice,
        progress = if (model.submitting) "正在结束训练…" else null
    ) {
        when {
            !ending -> ending = true
            pending -> resume()
            else -> model.close { id ->
                dismiss()
                // 零组没有汇总。提交完成时也不要把用户从已切换的页面拉走。
                if (id != null && app.stack.lastOrNull() === origin) app.go("summary", id)
            }
        }
    }
}

private fun endMessage(done: Int, remaining: Int) = when {
    done == 0 -> "还没完成任何一组。\n本次不记训练，也不计消耗。"
    remaining > 0 -> "还有 $remaining 组未完成。\n只保存已完成的 $done 组。"
    else -> "已完成全部 $done 组。\n结束后将保存到训练日志。"
}

@Composable
private fun EndSessionConfirm(w: Workout, dismiss: () -> Unit, finish: () -> Unit) {
    val done = w.doneCount
    val remaining = w.blocks.sumOf { it.sets.size } - done
    Confirm(if (done > 0 && remaining > 0) "提前结束训练？" else "结束本次训练？",
        endMessage(done, remaining), dismiss, confirmText = "结束", dismissText = "继续",
        buttons = ConfirmButtons.TrainingEnd, onConfirm = finish)
}

@Composable
private fun SessionDock(w: Workout, compact: Boolean, enabled: Boolean, finish: () -> Unit) {
    val strength = w.blocks.any { !it.cardio }
    val stairs = !strength && w.blocks.any { it.stairs }
    val floors = if (stairs) w.floors else 0
    val value = when {
        strength -> volumeText(w.volume)
        floors > 0 -> floors.toString()
        else -> "—"
    }
    val unit = when {
        strength -> "kg"
        floors > 0 -> "层"
        else -> ""
    }
    Line(Modifier.fillMaxWidth().glassFrame(if (compact) FitRound else CircleShape, FloatFrost)
        .padding(start = if (compact) 14.dp else 22.dp, end = if (compact) 9.dp else 6.dp, top = 9.dp, bottom = 9.dp)) {
        Column(Modifier.weight(1f)) {
            Label("本次 ${w.doneCount} 组 · ${if (stairs) "总层数" else "总重"}", size = 12, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DisplayNum(value, Modifier.alignByBaseline(), size = if (compact || value.length > 7) 20 else 26)
                if (unit.isNotEmpty()) Label(unit, Modifier.alignByBaseline(), size = 13, color = Muted)
            }
        }
        Box(Modifier.heightIn(min = ButtonHeight)
            .fitClick(PressStyle.Scale, enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = finish)
            .clip(CircleShape).background(Tint)
            .padding(horizontal = if (compact) 14.dp else 27.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center) {
            Label("结束训练", bold = true, color = if (enabled) Ink else Muted)
        }
    }
}

@Composable
internal fun SessionMoveCard(
    app: FitApp, move: Move, active: Int, records: Set<Int>, flash: Int?, editable: Boolean, saved: Boolean,
    onChange: (Move) -> Unit, onComplete: (Int) -> Unit, onUndo: (Int) -> Unit,
    modifier: Modifier = Modifier,
    editPlan: (() -> Unit)? = null, paused: Boolean = false,
    removedSet: MutableState<RemovedSet?> = remember { mutableStateOf<RemovedSet?>(null) },
    coolingDown: Boolean = false
) {
    var action by remember { mutableIntStateOf(-1) }
    var undo by remember { mutableIntStateOf(-1) }
    var remove by remember { mutableIntStateOf(-1) }
    var removed by removedSet
    var last by remember { mutableStateOf(move.last) }
    // 仅随暂停状态淡化，避免短暂保存或完成闪光时整卡抖动闪烁。
    val dim by workoutProgress(if (paused) 1f else 0f)
    val cardAlpha = 1f - 0.38f * dim
    val fieldAlpha = 1f - 0.10f * dim
    val accentColor = lerp(Accent, Muted, dim * 0.75f)
    val deepColor = lerp(Deep, Muted, dim * 0.85f)
    val actionTint = Tint.copy(alpha = Tint.alpha * (1f - 0.45f * dim))
    val actionInk = lerp(Ink, Muted, dim)
    val inputBorder = lerp(Protein, Muted, dim * 0.7f)
    val inputBg = lerp(Surface, Surface.copy(alpha = 0.55f), dim)
    val completeShadow = if (active < 0) 0.dp else (7f * (1f - dim)).dp
    val completeBrush = if (active >= 0) Ember else SolidColor(Muted)
    LaunchedEffect(move.id) {
        if (move.id != null) try {
            val prior = app.get("/workouts/last-record?exerciseId=${move.id}") as? Obj
            last = prior?.let { Lift.fromApi(it).display(move.stairs) } ?: "暂无记录"
        } catch (e: CancellationException) { throw e } catch (_: Exception) { last = "暂时不可用" }
    }
    Box(modifier.graphicsLayer { alpha = cardAlpha }) {
        Glass {
            Line(Modifier.padding(start = 3.dp, top = 5.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(move.name, Modifier.weight(1f, fill = false), color = Ink, style = FitType.body,
                        fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold)
                    Label(move.muscleLabel, Modifier.background(Tint, CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
                        size = 12, color = Muted)
                }
                if (move.id != null && saved) Row(
                    Modifier.clip(FormRound).fitClick(PressStyle.Text) { app.go("exercise-detail", move.id) }
                        .heightIn(min = 34.dp).padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label("要领", size = 13)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = Ink)
                }
            }
            Text(buildAnnotatedString {
                append("上次  ")
                withStyle(SpanStyle(color = Ink, fontWeight = FontWeight.Bold)) {
                    append(last.ifBlank { "—" })
                }
                if (move.goal.startsWith("目标 ")) {
                    append("    目标 ")
                    withStyle(SpanStyle(color = Ink, fontWeight = FontWeight.Bold, fontFamily = Digits)) {
                        val goal = move.goal.removePrefix("目标 ")
                        append(if (move.stairs && '/' !in goal) goal.replace("组 · ", "组 × ") else goal)
                    }
                } else if (move.goal.isNotBlank()) append("    ${move.goal}")
            }, Modifier.padding(start = 3.dp, top = 5.dp, bottom = 8.dp),
                color = Muted, fontSize = 13.sp, lineHeight = 17.68.sp)
            // 可提前填写当前动作的首个未完成组。能否完成仍由整组循环的顺序决定。
            // 跨动作时旧卡暂留展示回执，此时不要把按钮移向尚未轮到的预填组。
            val inputRow = if (active < 0 && move.circuit != null && flash == null)
                move.sets.indexOfFirst { !it.done } else active
            @Composable fun undoRemovalAt(position: Int) {
                val item = removed ?: return
                if (position != item.index.coerceAtMost(move.sets.size)) return
                Line {
                    Label("已删除第 ${item.index + 1} 组", Modifier.weight(1f), size = 13, color = Muted)
                    TextButton(enabled = editable, onClick = {
                        if (removed === item) {
                            removed = null
                            onChange(item.restore(move))
                        }
                    }) { Label("撤销", color = if (editable) Deep else Muted) }
                }
            }
            WorkoutSetList(move.sets.size, inputRow, flash, paused, move.stairs, undo = { undoRemovalAt(it) },
                button = { finishing ->
                    val control = if (finishing) Modifier else Modifier
                        .semantics { contentDescription = "完成第 ${inputRow + 1} 组" }
                        .fitClick(PressStyle.Scale, enabled = active >= 0 && editable && saved && !coolingDown) {
                            onComplete(inputRow)
                        }
                    Box(Modifier.size(54.dp).then(control)
                        .shadow(if (finishing) 7.dp else completeShadow, CircleShape, spotColor = accentColor)
                        .clip(CircleShape).background(if (finishing) Ember else completeBrush)
                        .background(Muted.copy(alpha = dim)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Check, null, Modifier.size(24.dp), tint = Surface)
                    }
                }
            ) { i, selected, previous, mark, values ->
                val lift = move.sets[i]
                fun change(s: Lift) { if (editable) onChange(move.copy(sets = move.sets.changing(i, s))) }
                val menu = if (!previous && editable) Modifier.pointerInput(i) {
                    detectTapGestures(onLongPress = { action = i })
                }.semantics(mergeDescendants = true) {
                    onLongClick("第 ${i + 1} 组操作") { action = i; true }
                } else Modifier.semantics(mergeDescendants = true) { }
                Line(Modifier.fillMaxWidth().clip(if (move.stairs) RoundedCornerShape(18.dp) else FormRound)
                    .then(menu)
                    .padding(start = 12.dp, end = if (move.stairs) 12.dp else 10.dp)
                    .padding(vertical = if (selected) 12.dp else 8.dp)) {
                    Num("${i + 1}", Modifier.widthIn(min = 19.dp).then(if (previous) Modifier.graphicsLayer { alpha = 0f } else Modifier), size = 14, color = if (selected) deepColor else Muted)
                    if (selected) {
                        if (move.stairs) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val width = 64.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                                SetInput(lift.floors, "层数", Modifier.weight(1f, fill = false).width(width)
                                    .graphicsLayer { alpha = fieldAlpha }, editable, lerp(inputBorder, Surface, .45f),
                                    inputBg, previous = previous, values = values) { change(lift.copy(floors = it)) }
                                Label("层", Modifier.setToken(values, "层"), size = 12, color = deepColor)
                            }
                        } else if (compactForm()) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Line {
                                    SetInput(lift.weight, "重量", Modifier.weight(1f).graphicsLayer { alpha = fieldAlpha },
                                        editable, inputBorder, inputBg, compact = true, previous = previous, values = values) { change(lift.copy(weight = it)) }
                                    Label("kg", Modifier.setToken(values, "kg"), size = 12, color = deepColor)
                                }
                                Line {
                                    SetInput(lift.reps, "次数", Modifier.weight(1f).graphicsLayer { alpha = fieldAlpha },
                                        editable, inputBorder, inputBg, compact = true, previous = previous, values = values) { change(lift.copy(reps = it)) }
                                    Label("次", Modifier.setToken(values, "次"), size = 12, color = deepColor)
                                }
                            }
                        } else {
                            SetInput(lift.weight, "重量", Modifier.weight(1.25f, fill = false).width(64.dp),
                                editable, inputBorder, inputBg, previous = previous, values = values) { change(lift.copy(weight = it)) }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Label("kg", Modifier.setToken(values, "kg"), size = 12, color = deepColor)
                                Label("×", Modifier.setToken(values, "×"), size = 12, color = Muted)
                            }
                            SetInput(lift.reps, "次数", Modifier.weight(1f, fill = false).width(52.dp),
                                editable, inputBorder, inputBg, previous = previous, values = values) { change(lift.copy(reps = it)) }
                            Label("次", Modifier.setToken(values, "次"), size = 12, color = deepColor)
                            Spacer(Modifier.weight(.24f))
                        }
                        Spacer(Modifier.size(54.dp))
                    } else {
                        val display = lift.display(move.stairs)
                        if (values != null) {
                            val size = if (lift.done) 15 else 17
                            Text(display, with(values) { Modifier.weight(1f).label() }, color = if (lift.done) Ink else Muted,
                                style = if (lift.done) FitType.body else FitType.number, fontSize = size.sp,
                                fontWeight = FontWeight.Bold, lineHeight = (size * 1.36f).sp, onTextLayout = values::measure)
                        } else if (lift.done) Label(display, Modifier.weight(1f), bold = true)
                        else Num(display, Modifier.weight(1f), size = 17, color = Muted)
                        if (i in records) Label("PR", Modifier.recordArrival(flash == i),
                            size = 13, bold = true, color = accentColor)
                        val extra = values?.run { Modifier.extra() } ?: Modifier
                        lift.seconds?.let { Num(workoutClock(it), extra, size = 14, color = Muted) }
                        if (lift.done) {
                            CompletedSetMark(mark, accentColor)
                        } else Canvas(extra.size(30.dp).semantics { contentDescription = "未完成" }) {
                            val width = 1.dp.toPx()
                            drawCircle(Muted.copy(alpha = .48f), radius = size.minDimension / 2 - width,
                                style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2 * width, 2 * width))))
                        }
                    }
                }
            }
            undoRemovalAt(move.sets.size)
            Line {
                @Composable fun actionButton(text: String, edit: Boolean, click: () -> Unit) {
                    val showIcon = !compactForm()
                    val withPlus = showIcon && !edit
                    Row(Modifier.weight(1f).heightIn(min = 46.dp)
                        .fitClick(PressStyle.Scale, enabled = editable, role = androidx.compose.ui.semantics.Role.Button, onClick = click)
                        .clip(FormRound).background(actionTint)
                        .padding(start = 4.dp, end = if (withPlus) 10.dp else 4.dp, top = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (withPlus) 2.dp else 4.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (showIcon) {
                            if (edit) FitIcon(Glyph.Adjust, actionInk, Modifier.size(17.dp))
                            else Icon(Icons.Rounded.Add, null, Modifier.size(21.dp), tint = actionInk)
                        }
                        Label(text, size = 14, color = actionInk)
                    }
                }
                actionButton("加一组", false) {
                    onChange(move.copy(sets = move.sets + move.sets.last().reset()))
                }
                if (editPlan != null) actionButton("编辑本次计划", true, editPlan)
            }
        }
    }
    if (action in move.sets.indices) {
        val i = action
        Sheet("第 ${i+1} 组", { action = -1 }) {
            if (move.sets[i].done) Chip("取消完成", modifier = Modifier.fillMaxWidth()) { action = -1; undo = i }
            if (move.sets.size > 1) Chip("删除这组", modifier = Modifier.fillMaxWidth()) {
                action = -1
                if (move.sets[i].done) remove = i
                else if (editable) {
                    removed = RemovedSet(i, move.sets[i], move.completed)
                    onChange(move.copy(sets = move.sets.filterIndexed { n, _ -> n != i }))
                }
            }
            else Label("每个动作至少保留一组", color = Muted)
        }
    }
    if (undo >= 0) Confirm("取消完成？", "本动作第 ${undo+1} 组和后续已完成组都将回到未完成。",
        { undo = -1 }) { onUndo(undo); undo = -1 }
    if (remove >= 0) Confirm("删除第 ${remove+1} 组？", "本次训练中将不再保留这组。",
        { remove = -1 }, "删除", true) {
        onChange(move.copy(sets = move.sets.filterIndexed { i, _ -> i != remove }))
        remove = -1
    }
}

@Composable
private fun SetInput(
    value: String, hint: String, modifier: Modifier, enabled: Boolean,
    borderColor: Color, containerColor: Color, compact: Boolean = false, previous: Boolean = false,
    values: SetValueMotion? = null, change: (String) -> Unit
) {
    val base = modifier.setToken(values, hint, compact).heightIn(min = 46.dp)
    val field = if (values == null) base.background(containerColor, FormRound).border(1.dp, borderColor, FormRound)
    else base.drawBehind {
        val amount = values.borderAlpha
        val outline = FormRound.createOutline(size, layoutDirection, this)
        drawOutline(outline, containerColor, alpha = amount)
        drawOutline(outline, borderColor, alpha = amount, style = Stroke(1.dp.toPx()))
    }
    val style = TextStyle(color = Ink, fontSize = if (compact) 16.sp else 20.sp, fontFamily = Digits,
        fontWeight = FontWeight.ExtraBold, textAlign = if (compact) TextAlign.Start else TextAlign.Center)
    val alignment = if (compact) Alignment.CenterStart else Alignment.Center
    if (previous) {
        Box(field.padding(horizontal = 4.dp), contentAlignment = alignment) {
            Text(value, style = style, maxLines = 1, softWrap = false)
        }
        return
    }
    BasicTextField(value, change, field.semantics { contentDescription = hint }.padding(horizontal = 4.dp),
        enabled = enabled, singleLine = true, cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (hint == "层数") KeyboardType.Number else KeyboardType.Decimal,
            imeAction = if (compact) ImeAction.Default else if (hint == "重量") ImeAction.Next else ImeAction.Done),
        textStyle = style,
        decorationBox = { input -> Box(contentAlignment = alignment) {
            if (compact && value.isEmpty()) Text(hint, fontSize = 14.sp, color = Muted, maxLines = 1)
            input()
        } })
}
