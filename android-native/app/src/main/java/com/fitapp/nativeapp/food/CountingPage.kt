package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime

private const val EATING_KEY = "meal-counter"
private val countWrites = Mutex()

internal suspend fun FitApp.loadCounter() = countWrites.withLock { load(EATING_KEY)?.let(Eating::restore) }

private fun Modifier.dashedFrame(radius: Dp, color: Color = CountDash) = drawBehind {
    val stroke = 2.dp.toPx()
    val half = stroke / 2f
    val r = radius.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(half, half),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(r, r),
        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))
    )
}

@Composable
internal fun ChooseCountMeal(dismiss: () -> Unit, choose: (String) -> Unit) {
    val guessed = remember { mealByClock(LocalDateTime.now().toLocalTime()) }
    MealChoiceSheet(guessed, dismiss, choose)
}

@Composable
internal fun MealChoiceSheet(activeMeal: String, dismiss: () -> Unit, choose: (String) -> Unit) {
    val ordered = mealNames.keys.sortedByDescending { it == activeMeal }
    FoodChoiceSheet(dismiss, ordered.map { key ->
        val name = mealNames.getValue(key)
        val label = if (key == activeMeal) "$name（现在）" else name
        label to { choose(key) }
    })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FoodChoiceSheet(dismiss: () -> Unit, choices: List<Pair<String, () -> Unit>>) {
    ModalBottomSheet(
        onDismissRequest = dismiss,
        modifier = Modifier.limitSheetHeight(WindowInsets.safeDrawing),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).union(WindowInsets.ime),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        scrimColor = Ink.copy(alpha = .32f),
        dragHandle = null
    ) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().clip(FitRound).background(CanvasBottom)) {
                choices.forEachIndexed { index, (label, select) ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline, color = LineColor)
                    Box(Modifier.fillMaxWidth().heightIn(min = 51.dp)
                        .fitClick(PressStyle.Card, role = Role.Button, onClick = select).padding(10.dp),
                        contentAlignment = Alignment.Center) {
                        Label(label, size = 17)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 51.dp)
                .fitClick(PressStyle.Card, role = Role.Button, onClick = dismiss)
                .clip(FitRound).background(CanvasBottom),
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
    val owner = remember(app) { app.stack.lastOrNull() }
    fun closeIfCurrent() {
        // The route can stay composed for a few frames after Back.
        if (active.value && owner != null && app.stack.lastOrNull() === owner) app.back()
    }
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
                closeIfCurrent()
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
                closeIfCurrent()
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
    Page(app, "边吃边数", insetBack = true, headerGap = 3.dp, actions = {
        if (editable != null) {
            val mealIdx = mealNames.keys.indexOf(editable.meal)
            val tint = if (mealIdx >= 0) MealInks[mealIdx] else Accent
            Row(
                Modifier.fitClick(PressStyle.Scale, role = Role.Button, onClickLabel = "切换餐次") { dialog = "meal" }
                    .glassFrame(CircleShape, FloatFrost)
                    .heightIn(min = 37.dp)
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
                Num(eatingClock(current.date, current.time, now), Modifier.weight(1f), size = 13, color = Muted)
                Row(
                    Modifier.clip(CircleShape).background(Tint)
                        .semantics { stateDescription = if (haptic) "已开启" else "已关闭" }
                        .fitToggleable(haptic, role = Role.Switch) {
                            app.setPref("count-haptic", if (it) "1" else "0")
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(6.dp).background(if (haptic) MealInks[5] else CountDash, CircleShape))
                    Label(if (haptic) "震动开" else "震动关", size = 12, color = if (haptic) DietLinkInk else Muted)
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
                    fun increment(delta: Int): Int? {
                        val latest = state ?: return null
                        val selected = latest.foods.getOrNull(i) ?: return null
                        if (selected.food !== item.food) return null
                        val count = selected.count + delta
                        if (count < 0 || latest.pending || saving) return null
                        val piece = latest.foods[i].piece
                        if (delta > 0 && piece != null && portionWeight(count.toString(), true, piece) == null) {
                            app.toast("总量最多 9999.99${latest.foods[i].food.foodUnit()}，请先调整每份用量")
                            return null
                        }
                        change(latest.replace(i, latest.foods[i].copy(count = count)), true)
                        if (haptic) view.performHapticFeedback(
                            if (delta > 0 && count % 10 == 0) HapticFeedbackConstants.LONG_PRESS
                            else HapticFeedbackConstants.CLOCK_TICK
                        )
                        return count
                    }
                    key(item.food) {
                        CountCard(
                            item = item,
                            hueIndex = i,
                            thumb = if (item.id > 0 && item.food.str("imageKey").isNotBlank()) ({
                                Photo(app, "/foods/${item.id}/image?kind=thumb&v=${Uri.encode(item.food.str("imageKey"))}",
                                    Modifier.size(46.dp).clip(FormRound))
                            }) else null,
                            onIncrement = ::increment,
                            onEditPiece = { index = i; finishFlow = false; dialog = "piece" },
                            onLongClick = { index = i; finishFlow = false; dialog = "manage" }
                        )
                    }
                }
                CountAddRow(
                    undoLabel = undo?.takeIf { it.foods.size > current.foods.size }?.let { "撤销" },
                    onAdd = { dialog = "add" },
                    onUndo = { undo?.let { change(it) } }
                )
                Label("长按卡片可以改单位、清零或不数这一种",
                    Modifier.align(Alignment.CenterHorizontally), size = 12, color = Muted)
            }
            Label("放弃这次计数", Modifier.align(Alignment.CenterHorizontally)
                .fitClick(press = PressStyle.Text, role = Role.Button) { dialog = "discard" }.padding(horizontal = 14.dp, vertical = 9.dp), size = 13, color = Danger)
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
                undo?.let { previous ->
                    Chip("撤销") { change(previous); close() }
                }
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
                        .fitToggleable(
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
        Modifier.fillMaxWidth().fitClick(PressStyle.Card, role = Role.Button, onClick = onAdd)
            .clip(FitRound).dashedFrame(25.dp)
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
                mod.heightIn(min = 58.dp).fitClick(PressStyle.Card, role = Role.Button, onClick = onAdd)
                    .clip(FormRound).dashedFrame(16.dp)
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
