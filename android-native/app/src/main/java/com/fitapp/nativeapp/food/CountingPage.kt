package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.RamenDining
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import android.animation.ValueAnimator
import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime

private const val EATING_KEY = "meal-counter"
private val countWrites = Mutex()

internal suspend fun FitApp.loadCounter() = countWrites.withLock { load(EATING_KEY)?.let(Eating::restore) }

@Composable
fun CountBar(app: FitApp) {
    var current by remember(app.userId) { mutableStateOf<Eating?>(null) }
    LaunchedEffect(app.userId, app.revision) {
        try {
            current = app.loadCounter()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            app.toast("无法读取边吃边数，请重新打开")
        }
    }
    current?.let { state ->
        Glass(onClick = { app.go("eat-count") }) {
            Line {
                Column(Modifier.weight(1f)) {
                    Label(if (state.pending) "记录待核对" else "正在数${mealNames[state.meal]}", color = Accent, bold = true)
                    Label(state.counted.joinToString(" · ") { "${it.name} ${it.count} ${it.unit}" }.ifBlank { "还没开始数" },
                        size = 13, color = Muted)
                }
                Chip("继续 ›", true) { app.go("eat-count") }
            }
        }
    }
}

private val CountHueIndices = listOf(1, 4, 2, 5, 3)

private fun countHue(index: Int): Pair<Color, Color> {
    val slot = CountHueIndices[index % CountHueIndices.size]
    return MealInks[slot] to MealTints[slot]
}

private fun Modifier.dashedFrame(radius: Dp, color: Color = Muted.copy(alpha = 0.4f)) = drawBehind {
    val stroke = 2.dp.toPx()
    val half = stroke / 2f
    val r = radius.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(half, half),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(r, r),
        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))
    )
}

@Composable
internal fun ChooseCountMeal(dismiss: () -> Unit, choose: (String) -> Unit) {
    val guessed = remember { mealByClock(LocalDateTime.now().toLocalTime()) }
    MealChoiceSheet(guessed, dismiss, choose)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MealChoiceSheet(activeMeal: String, dismiss: () -> Unit, choose: (String) -> Unit) {
    val ordered = mealNames.keys.sortedByDescending { it == activeMeal }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        scrimColor = Ink.copy(alpha = .32f),
        dragHandle = null
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().clip(FitRound).background(CanvasBottom)) {
                ordered.forEachIndexed { index, key ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline, color = LineColor)
                    Box(Modifier.fillMaxWidth().heightIn(min = 51.dp)
                        .clickable(role = Role.Button) { choose(key) }.padding(10.dp),
                        contentAlignment = Alignment.Center) {
                        val name = mealNames.getValue(key)
                        Label(if (key == activeMeal) "$name（现在）" else name, size = 17)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 51.dp)
                .clip(FitRound).background(CanvasBottom)
                .clickable(role = Role.Button, onClick = dismiss),
                contentAlignment = Alignment.Center) {
                Label("取消", size = 17, color = Muted, bold = true)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CountingPage(app: FitApp, arg: String) {
    var state by remember { mutableStateOf<Eating?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var finishFlow by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var undo by remember { mutableStateOf<Eating?>(null) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val active = remember { mutableStateOf(true) }
    val view = LocalView.current
    val haptic = app.pref("count-haptic", "1") == "1"
    DisposableEffect(Unit) { onDispose { active.value = false } }

    fun change(next: Eating, reversible: Boolean = false) {
        if (saving) return
        undo = if (reversible) state else null
        state = next
        app.run {
            countWrites.withLock { app.store(EATING_KEY, next.draft()) }
        }
    }
    fun start(meal: String) {
        val date = LocalDateTime.now()
        change(Eating(date.toLocalDate().toString(), mealClock(date.toLocalTime()), meal))
        dialog = "add"
    }
    fun clear() {
        if (saving) return
        saving = true
        app.run {
            try {
                countWrites.withLock { app.store(EATING_KEY, null) }
                if (active.value) app.back()
            } finally {
                saving = false
            }
        }
    }
    fun submit(current: Eating) {
        if (saving || current.pending) return
        saving = true
        dialog = ""
        app.run {
            try {
                val payload = current.request()
                val sending = current.copy(pending = true)
                // Store the uncertain state before sending. A killed process must never repeat this batch automatically.
                countWrites.withLock {
                    app.store(EATING_KEY, sending.snapshot())
                    state = sending
                    try {
                        app.post("/diet/meals/counted", payload)
                    } catch (e: ApiError) {
                        if (e.code in 400..499) {
                            app.store(EATING_KEY, current.snapshot())
                            state = current
                        }
                        throw e
                    }
                    app.store(EATING_KEY, null)
                }
                if (active.value) app.back()
                app.toast("已记进${mealNames[current.meal]}")
                current.counted.filter { it.canSave && it.savePortion }.forEach { item ->
                    try {
                        val path = "/foods/${item.id}"
                        val food = app.get(path) as Obj
                        when (item.portionSync(food)) {
                            PortionSync.UPDATE -> {
                                val values = food.foodFields() + mapOf(
                                    "portionLabel" to item.unit.trim(),
                                    "portionGrams" to requireNotNull(item.piece).foodNumber()
                                )
                                app.put(path, foodWritePayload(values))
                            }
                            PortionSync.CONFLICT -> app.toast("${item.name}已记下，常用份已变化，未覆盖")
                            PortionSync.SKIP -> Unit
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        app.toast("${item.name}已记下，常用份请到食物库核对")
                    }
                }
            } finally {
                saving = false
            }
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    var readError by remember { mutableStateOf(false) }
    LaunchedEffect(app.userId, retry) {
        readError = false
        try {
            val existing = app.loadCounter()
            state = existing
            if (existing == null && arg in mealNames) start(arg)
            mismatch = existing != null && arg in mealNames && existing.meal != arg
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            readError = true
        }
    }
    val current = state
    LaunchedEffect(current?.date, current?.time, current?.pending) {
        if (current == null || current.pending) return@LaunchedEffect
        while (true) {
            now = LocalDateTime.now()
            val millisToNextMinute = (60_000L - (System.currentTimeMillis() % 60_000L) + 50L)
                .coerceIn(1_000L, 60_100L)
            delay(millisToNextMinute)
        }
    }
    if (loaded && !readError && current == null) {
        ChooseCountMeal(app::back, ::start)
        return
    }
    val editable = current?.takeIf { loaded && !readError && !saving && !it.pending }
    Page(app, "边吃边数", actions = {
        if (editable != null) {
            val mealIdx = mealNames.keys.indexOf(editable.meal)
            val tint = if (mealIdx >= 0) MealInks[mealIdx] else Accent
            Row(
                Modifier.glassFrame(CircleShape, FloatFrost)
                    .clickable(role = Role.Button, onClickLabel = "切换餐次") { dialog = "meal" }
                    .heightIn(min = 38.dp)
                    .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (mealIdx >= 0) FitIcon(Glyph.entries[mealIdx + 6], tint, Modifier.size(16.dp))
                Label(mealNames[editable.meal] ?: "选择餐次", size = 14, color = tint, bold = true)
            }
        }
    }, footer = if (editable != null && editable.foods.isNotEmpty()) ({
        val counted = editable.counted
        CountFooter(counted) {
            val missing = editable.foods.indexOfFirst { it.count > 0 && it.grams == null }
            if (missing >= 0) {
                index = missing
                finishFlow = true
                dialog = "piece"
            } else {
                finishFlow = false
                dialog = "finish"
            }
        }
    }) else null) {
        if (readError) {
            Label("本次计数读取失败", color = Danger)
            Chip("重试") { retry++ }
            Chip("放弃本次计数") { dialog = "discard" }
        } else if (!loaded) Label("正在读取…", color = Muted)
        else if (current == null || saving) Label("正在保存…", color = Muted)
        else if (current.pending) {
            Glass {
                Label("还不能确认这次是否已记下", bold = true)
                Label("${current.date} · ${mealNames[current.meal]} · ${current.time}")
                CountTotals(current)
                Label("请先核对当天记录，避免同一餐重复记入。")
                Action("核对当天饮食") { app.go("diet", arg = current.date) }
                Chip("已记入，结束计数") { dialog = "discard" }
                Chip("未记入，恢复计数") { dialog = "resume" }
            }
        } else {
            Line {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val elapsed = elapsedEatingLabel(current.date, current.time, now)
                    val startLabel = if (current.date == now.toLocalDate().toString()) {
                        "${current.time} 开始"
                    } else {
                        "${current.date} ${current.time} 开始"
                    }
                    if (elapsed != null) {
                        Label(elapsed, color = Ink, size = 14, bold = true)
                        Label(startLabel, color = Muted, size = 12)
                    } else {
                        Label(startLabel, color = Muted, size = 12)
                    }
                }
                Row(
                    Modifier.clip(CircleShape).background(Tint)
                        .semantics {
                            role = Role.Switch
                            stateDescription = if (haptic) "已开启" else "已关闭"
                        }
                        .clickable { app.setPref("count-haptic", if (haptic) "0" else "1") }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(7.dp).background(if (haptic) MealInks[5] else Muted.copy(alpha = 0.45f), CircleShape))
                    Label(if (haptic) "震动开" else "震动关", size = 12, color = if (haptic) Ink else Muted)
                }
            }
            if (current.foods.isEmpty()) {
                CountEmptyCard { dialog = "add" }
                undo?.let { previous ->
                    Box(Modifier.align(Alignment.CenterHorizontally)) {
                        Chip("撤销") { change(previous) }
                    }
                }
            } else {
                current.foods.forEachIndexed { i, item ->
                    fun increment(delta: Int) {
                        val latest = state ?: return
                        val count = (latest.foods.getOrNull(i)?.count ?: return) + delta
                        if (count < 0 || latest.pending || saving) return
                        val piece = latest.foods[i].piece
                        if (delta > 0 && piece != null && portionWeight(count.toString(), true, piece) == null) {
                            app.toast("总量最多 9999.99${latest.foods[i].food.foodUnit()}，请先调整每份用量")
                            return
                        }
                        change(latest.replace(i, latest.foods[i].copy(count = count)), true)
                        if (haptic) view.performHapticFeedback(
                            if (delta > 0 && count % 10 == 0) HapticFeedbackConstants.LONG_PRESS
                            else HapticFeedbackConstants.CLOCK_TICK
                        )
                    }
                    CountCard(
                        item = item,
                        hueIndex = i,
                        thumb = if (item.id > 0 && item.food.str("imageKey").isNotBlank()) ({
                            Photo(app, "/foods/${item.id}/image?kind=thumb&v=${Uri.encode(item.food.str("imageKey"))}",
                                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)))
                        }) else null,
                        onIncrement = ::increment,
                        onEditPiece = { index = i; finishFlow = false; dialog = "piece" },
                        onLongClick = { index = i; finishFlow = false; dialog = "manage" }
                    )
                }
                CountAddRow(
                    undoLabel = undo?.let { "撤销" },
                    onAdd = { dialog = "add" },
                    onUndo = { undo?.let { change(it) } }
                )
                Label("长按卡片可以改单位、清零或不数这一种",
                    Modifier.align(Alignment.CenterHorizontally), size = 13, color = Muted)
            }
            Label("放弃这次计数", Modifier.align(Alignment.CenterHorizontally)
                .clickable(role = Role.Button) { dialog = "discard" }.padding(12.dp), size = 14, color = Danger)
        }
    }
    if (mismatch) Confirm("正在数${mealNames[current?.meal]}", "同一时间只能数一场，继续已有的计数？",
        { app.back() }) { mismatch = false }
    val close = { dialog = ""; finishFlow = false }
    if (dialog == "discard") Confirm("结束这次计数？", "本机计数将清除，已记入的饮食不受影响。", close, "结束计数", true) {
        close()
        clear()
    }
    if (current == null || saving) return
    when (dialog) {
        "meal" -> MealChoiceSheet(current.meal, close) { meal ->
            if (meal != current.meal) change(current.copy(meal = meal))
            close()
        }
        "manage" -> current.foods.getOrNull(index)?.let { item ->
            Sheet(item.name, close) {
                Chip("修改单位和重量") { finishFlow = false; dialog = "piece" }
                if (item.count > 0) Chip("清零") { dialog = "reset" }
                Chip("移除") { dialog = "remove" }
            }
        }
        "resume" -> Confirm("确认还未记入？", "恢复后再次提交可能产生重复记录。", close) {
            change(current.copy(pending = false))
            close()
        }
        "add" -> Sheet("数哪一种", close, header = {
            Column(Modifier.weight(1f).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Label("数哪一种", size = 21, bold = true)
                Label("食物库的食物和吃过的临时条目都能数",
                    size = 12, color = Muted)
            }
        }) {
            MealCandidates(app) { food ->
                val add = CountFood(food)
                if (current.foods.any { it.sameFood(add) }) app.toast("已经在数${add.name}")
                else change(current.copy(foods = current.foods + add))
                close()
            }
        }
        "reset" -> current.foods.getOrNull(index)?.let { item ->
            Confirm("把${item.name}清零？", "保留单位和每份重量。", close, "清零", true) {
                change(current.replace(index, item.copy(count = 0)), true)
                close()
            }
        }
        "remove" -> current.foods.getOrNull(index)?.let { item ->
            Confirm("移除${item.name}？", "这一项的计数会清零。", close, "移除", true) {
                change(current.copy(foods = current.foods.filterIndexed { i, _ -> i != index }), true)
                close()
            }
        }
        "piece" -> current.foods.getOrNull(index)?.let { item ->
            val pendingMissing = if (finishFlow) current.missingWeightCount else 0
            key(index, finishFlow) {
                PieceEditor(item, finishFlow, pendingMissing, close) { saved ->
                    val updated = current.replace(index, saved)
                    change(updated)
                    if (finishFlow) {
                        val nextMissing = updated.foods.indexOfFirst { it.count > 0 && it.grams == null }
                        if (nextMissing >= 0) {
                            index = nextMissing
                            dialog = "piece"
                        } else {
                            finishFlow = false
                            dialog = "finish"
                        }
                    } else {
                        close()
                    }
                }
            }
        }
        "finish" -> Sheet("记进${mealNames[current.meal]}", close) {
            val elapsed = elapsedEatingLabel(current.date, current.time, now)
            val startInfo = if (elapsed != null) {
                "${current.date} · $elapsed（${current.time} 开始）"
            } else {
                "${current.date}  ${current.time} 开始"
            }
            Label(startInfo, size = 13, color = Muted)
            CountTotals(current)
            Action("确认记下", Modifier.fillMaxWidth()) { submit(current) }
        }
    }
}

@Composable
private fun PieceEditor(
    item: CountFood,
    requireWeight: Boolean,
    remainingMissing: Int,
    close: () -> Unit,
    save: (CountFood) -> Unit
) {
    var unit by rememberSaveable(item.id, item.name) { mutableStateOf(item.unit) }
    var raw by rememberSaveable(item.id, item.name) { mutableStateOf(item.piece?.foodNumber().orEmpty()) }
    var write by rememberSaveable(item.id, item.name) { mutableStateOf(item.savePortion) }
    val unitSuffix = item.food.foodUnit()
    val check = validatePieceInput(unit, raw, item.count, unitSuffix, requireWeight)
    val hasExistingPortion = item.food.optDouble("portionGrams") > 0
    val existingSummary = if (hasExistingPortion) {
        "1${item.food.portionName()} ${item.food.optDouble("portionGrams").foodNumber()}$unitSuffix"
    } else null
    Sheet(item.name, close) {
        if (requireWeight) {
            val hint = if (remainingMissing > 1) "还有 $remainingMissing 项未填重量，先补齐这一项"
                else "补齐单份重量后即可确认记下"
            Label(hint, size = 13, color = Accent)
        }
        PortionUnitField(unit) { unit = it }
        val prompt = "一${unit.trim().ifBlank { "份" }}多少 $unitSuffix"
        Field(raw, { raw = it }, if (requireWeight) prompt else "$prompt（可先留空）", numeric = true)
        if (!check.valid && check.message != null) {
            Label(check.message, color = Danger, size = 13)
        } else if (!requireWeight && raw.isBlank()) {
            Label("可先按「${check.cleanUnit}」计数，结束前再补单份重量。", color = Muted, size = 12)
        }
        if (item.canSave) {
            val canToggle = check.piece != null
            val checked = write && canToggle
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(
                            value = checked,
                            enabled = canToggle,
                            role = Role.Checkbox,
                            onValueChange = { write = it }
                        )
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = null,
                        enabled = canToggle,
                        colors = CheckboxDefaults.colors(checkedColor = Accent)
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Label("同步更新常用份量", size = 14, color = if (canToggle) Ink else Muted)
                        val note = when {
                            !canToggle -> "填好单份重量后可勾选，默认只改本次"
                            existingSummary != null -> "默认只改本次，不覆盖原常用份（$existingSummary）"
                            else -> "默认只改本次，勾选后将存为常用份量"
                        }
                        Label(note, size = 12, color = Muted)
                    }
                }
            }
        }
        Action("确定", Modifier.fillMaxWidth(), check.valid) {
            val nextPiece = check.piece
            save(item.copy(unit = check.cleanUnit, piece = nextPiece, savePortion = write && nextPiece != null))
        }
    }
}

@Composable
internal fun CountEmptyCard(onAdd: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(FitRound).dashedFrame(25.dp)
            .clickable(role = Role.Button, onClick = onAdd)
            .padding(horizontal = 20.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(Surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Add, null, Modifier.size(32.dp), tint = Ink)
        }
        Label("选第一种要数的食物", size = 16, bold = true)
        Label("之后吃一个，点一下", size = 13, color = Muted)
    }
}

@Composable
internal fun CountAddRow(undoLabel: String?, onAdd: () -> Unit, onUndo: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = undoLabel != null && (maxWidth < 300.dp || fontScale >= 1.35f)
        val addBox: @Composable (Modifier) -> Unit = { mod ->
            Row(
                mod.heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                    .dashedFrame(16.dp).clickable(role = Role.Button, onClick = onAdd)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = Muted)
                Label("再数一种", size = 14, color = Muted)
            }
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                addBox(Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.End)) {
                    Chip(undoLabel, onClick = onUndo)
                }
            }
        } else {
            Line(Modifier.fillMaxWidth()) {
                addBox(Modifier.weight(1f))
                if (undoLabel != null) Chip(undoLabel, onClick = onUndo)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CountCard(
    item: CountFood,
    hueIndex: Int,
    thumb: (@Composable () -> Unit)? = null,
    onIncrement: (Int) -> Unit,
    onEditPiece: () -> Unit,
    onLongClick: () -> Unit
) {
    val (hueFg, hueBg) = countHue(hueIndex)
    val unit = item.food.foodUnit()
    val piece = item.piece?.let { "1${item.unit} ${it.foodNumber()}$unit" }
    val amount = item.grams?.let { "共 ${it.foodNumber()}$unit" }
    val fontScale = LocalDensity.current.fontScale
    Column(
        Modifier.fillMaxWidth().glassFrame().combinedClickable(
            onLongClick = onLongClick,
            onClick = { onIncrement(1) }
        ).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (thumb != null) thumb()
            else Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(hueBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.RamenDining, null, Modifier.size(22.dp), tint = hueFg)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label(item.name, size = 16, bold = true)
                val pieceColor = if (piece == null) hueFg else Muted
                Row(
                    Modifier.clip(CircleShape)
                        .background(if (piece == null) hueBg else Color.Transparent)
                        .clickable(role = Role.Button, onClick = onEditPiece)
                        .padding(horizontal = if (piece == null) 8.dp else 0.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label(piece ?: "一${item.unit}多少 $unit？", Modifier.weight(1f, fill = false),
                        size = 12, color = pieceColor, bold = piece == null)
                    Icon(Icons.Rounded.Edit, null, Modifier.size(12.dp), tint = pieceColor)
                }
            }
            if (item.count > 0 && item.grams != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Num(item.nutrient("kcal").foodNumber(0), size = 16, color = Ink)
                    Label("大卡", size = 11, color = Muted)
                }
            }
        }
        key(item.food) { CountDots(item.count, hueFg, hueBg) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 300.dp || fontScale >= 1.25f || item.unit.length > 2 || item.count >= 100
            val hint: @Composable () -> Unit = {
                Label(
                    if (item.count == 0) "吃一个，点一下" else amount ?: "还没填重量",
                    color = Muted, size = 12
                )
            }
            val stepper: @Composable () -> Unit = {
                val longUnit = item.unit.length > 2
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CountStep(item.name, false, item.count > 0, hueFg) { onIncrement(-1) }
                    AnimatedContent(
                        item.count,
                        Modifier.weight(1f, fill = false).widthIn(min = 66.dp),
                        label = "食物个数",
                        contentAlignment = Alignment.Center,
                        transitionSpec = {
                            val direction = if (targetState > initialState) 1 else -1
                            (slideInVertically(tween(180)) { it * direction } + fadeIn()) togetherWith
                                (slideOutVertically(tween(180)) { -it * direction } + fadeOut())
                        }
                    ) { n ->
                        val textColor = if (n == 0) Muted.copy(alpha = 0.7f) else Ink
                        if (longUnit) {
                            Text(
                                "$n${item.unit}",
                                Modifier.padding(horizontal = 4.dp),
                                color = textColor,
                                fontSize = if (item.unit.length > 4) 18.sp else 20.sp,
                                lineHeight = if (item.unit.length > 4) 23.sp else 25.sp,
                                fontFamily = Digits,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center
                            )
                        } else {
                            DisplayNum("$n${item.unit}", size = 24, color = textColor)
                        }
                    }
                    CountStep(item.name, true, true, hueFg) { onIncrement(1) }
                }
            }
            if (stacked) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    hint()
                    Box(Modifier.align(Alignment.End)) { stepper() }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) { hint() }
                    stepper()
                }
            }
        }
    }
}

@Composable
internal fun CountFooter(counted: List<CountFood>, onFinish: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 300.dp || fontScale >= 1.4f
        val shape = RoundedCornerShape(if (stacked) 25.dp else 32.dp)
        if (stacked) {
            Column(
                Modifier.fillMaxWidth().glassFrame(shape, FloatFrost)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CounterSummary(counted)
                Action("吃完了", Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = counted.isNotEmpty(), onClick = onFinish)
            }
        } else {
            Row(
                Modifier.fillMaxWidth().glassFrame(shape, FloatFrost)
                    .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) { CounterSummary(counted) }
                Action("吃完了", Modifier.heightIn(min = 48.dp), enabled = counted.isNotEmpty(), onClick = onFinish)
            }
        }
    }
}

@Composable
private fun CountTotals(current: Eating) {
    val counted = current.counted
    val compact = compactForm()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        counted.forEachIndexed { idx, item ->
            if (idx > 0) HorizontalDivider(color = LineColor)
            val amount = item.grams?.let { "${it.foodNumber()}${item.food.foodUnit()}" } ?: "待补重量"
            val detail = "${item.count} ${item.unit} · $amount"
            val kcalValue = item.knownNutrient("kcal")?.foodNumber(0)
            val kcalDisplay: @Composable () -> Unit = {
                if (kcalValue != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Num(kcalValue, size = 14, color = Ink)
                        Label("大卡", size = 11, color = Muted)
                    }
                } else {
                    Label("待补重量", size = 12, color = Accent, bold = true)
                }
            }
            if (compact) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Label(item.name, size = 14, bold = true)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Label(detail, Modifier.weight(1f), size = 12, color = Muted)
                        kcalDisplay()
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Label(item.name, size = 14, bold = true)
                        Label(detail, size = 12, color = Muted)
                    }
                    kcalDisplay()
                }
            }
        }
        if (counted.isNotEmpty()) HorizontalDivider(color = LineColor)
        CounterSummary(counted)
    }
}

@Composable
private fun CountStep(name: String, add: Boolean, enabled: Boolean, hueFg: Color, click: () -> Unit) {
    Box(
        Modifier.size(44.dp)
            .semantics { contentDescription = name + if (add) "加一" else "减一" }
            .clip(RoundedCornerShape(12.dp))
            .background(if (add) hueFg else Tint)
            .clickable(enabled = enabled, role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (add) Icons.Rounded.Add else Icons.Rounded.Remove,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (add) Surface else if (enabled) Muted else Muted.copy(alpha = 0.35f)
        )
    }
}

@Composable
private fun CounterSummary(counted: List<CountFood>) {
    val missingCount = counted.count { it.grams == null }
    if (missingCount > 0) {
        val known = counted.filter { it.grams != null }
        DisplayNum("待补重量", size = 22, color = Muted)
        val detail = if (known.isEmpty()) {
            "仅合计已核对重量的食物"
        } else {
            val partialKcal = known.sumOf { it.nutrient("kcal") }.foodNumber(1)
            "仍有 $missingCount 项未填重量 · 已称部分约 $partialKcal 大卡"
        }
        Label(detail, size = 11, color = Muted)
        return
    }
    val energy by animateFloatAsState(counted.sumOf { it.nutrient("kcal") }.toFloat(),
        animationSpec = tween(220), label = "总热量")
    DisplayNum("${energy.toDouble().foodNumber(1)} 大卡", size = 22, color = Ink)
    Label(listOf("protein" to "蛋白", "carb" to "碳水", "fat" to "脂肪").joinToString(" · ") { (key, label) ->
        "$label ${counted.sumOf { it.nutrient(key) }.foodNumber(1)}g"
    }, size = 11, color = Muted)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CountDots(count: Int, hueFg: Color = Accent, hueBg: Color = Tint) {
    var previous by remember { mutableIntStateOf(count) }
    var merging by remember { mutableStateOf(false) }
    LaunchedEffect(count) {
        merging = ValueAnimator.areAnimatorsEnabled() && count > previous && count % 10 == 0
        previous = count
        if (merging) {
            delay(440)
            merging = false
        }
    }
    val scale by animateFloatAsState(if (merging) 1.3f else 1f, tween(180), label = "满十")
    val tens = (count / 10 - if (merging) 1 else 0).coerceAtLeast(0)
    val ones = if (merging) 10 else count % 10
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (tens > 0) {
            if (tens > 6) {
                Box(
                    Modifier.clip(CircleShape).background(hueBg).padding(horizontal = 7.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Label("× $tens 组", size = 11, color = hueFg, bold = true)
                }
            } else repeat(tens) {
                Box(
                    Modifier.size(22.dp).background(hueFg, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Label("10", size = 10, color = Surface, bold = true)
                }
            }
        }
        Row(
            Modifier.height(22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            repeat(10) { n ->
                val filled = n < ones
                Box(
                    Modifier.size(11.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                        .then(
                            if (filled) Modifier.background(hueFg, CircleShape)
                            else Modifier.border(1.5.dp, Muted.copy(alpha = 0.35f), CircleShape)
                        )
                )
            }
        }
        if (merging) Label("$count！", size = 13, color = hueFg, bold = true)
    }
}
