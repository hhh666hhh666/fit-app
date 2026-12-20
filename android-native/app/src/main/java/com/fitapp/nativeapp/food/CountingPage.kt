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
import androidx.compose.ui.unit.dp
import android.animation.ValueAnimator
import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalView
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

@Composable
internal fun ChooseCountMeal(dismiss: () -> Unit, choose: (String) -> Unit) {
    val guessed = remember { mealByClock(LocalDateTime.now().toLocalTime()) }
    Sheet("记进哪一餐？", dismiss) {
        mealNames.forEach { (key, name) ->
            Box(Modifier.fillMaxWidth().clickable { choose(key) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Label(if (key == guessed) "$name（现在）" else name)
            }
        }
        Chip("取消", modifier = Modifier.fillMaxWidth(), onClick = dismiss)
    }
}

@Composable
internal fun CountingPage(app: FitApp, arg: String) {
    var state by remember { mutableStateOf<Eating?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var index by remember { mutableIntStateOf(0) }
    var undo by remember { mutableStateOf<Eating?>(null) }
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
                        if (!food.optBoolean("preset") && !(food.optDouble("portionGrams") > 0)) {
                            val values = food.foodFields() + mapOf(
                                "portionLabel" to item.unit, "portionGrams" to item.piece!!.foodNumber()
                            )
                            app.put(path, foodWritePayload(values))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        app.toast("${item.name}已记下，常用份未保存")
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
    if (loaded && !readError && current == null) {
        ChooseCountMeal(app::back, ::start)
        return
    }
    Page(app, "边吃边数", actions = {
        Chip("触感" + if (haptic) "开" else "关", haptic) { app.setPref("count-haptic", if (haptic) "0" else "1") }
    }) {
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
            FoodStrip {
                mealNames.forEach { (key, name) ->
                    Chip(name, key == current.meal) { change(current.copy(meal = key)) }
                }
            }
            Label("${current.date}  ${current.time} 开始 · 吃完前可返回稍后继续", color = Muted, size = 13)
            current.foods.forEachIndexed { i, item ->
                fun increment(delta: Int) {
                    val latest = state ?: return
                    val count = (latest.foods.getOrNull(i)?.count ?: return) + delta
                    if (count < 0 || latest.pending || saving) return
                    change(latest.replace(i, item.copy(count = count)), true)
                    if (haptic) view.performHapticFeedback(
                        if (delta > 0 && count % 10 == 0) HapticFeedbackConstants.LONG_PRESS
                        else HapticFeedbackConstants.CLOCK_TICK
                    )
                }
                Glass(onClick = { increment(1) }) {
                    Line {
                        if (item.id > 0 && item.food.str("imageKey").isNotBlank()) {
                            Photo(app, "/foods/${item.id}/image?kind=thumb&v=${Uri.encode(item.food.str("imageKey"))}",
                                Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                        }
                        Label(item.name, Modifier.weight(1f), bold = true)
                        if (item.count > 0) Chip("清零") { index = i; dialog = "reset" }
                        Chip("移除") { index = i; dialog = "remove" }
                    }
                    Line {
                        Chip("−") { increment(-1) }
                        AnimatedContent(item.count, Modifier.weight(1f), label = "食物个数",
                            transitionSpec = {
                                val direction = if (targetState > initialState) 1 else -1
                                (slideInVertically(tween(180)) { it * direction } + fadeIn()) togetherWith
                                    (slideOutVertically(tween(180)) { -it * direction } + fadeOut())
                            }) { n -> Num("$n ${item.unit}", size = 34) }
                        Action("＋ 1") { increment(1) }
                    }
                    if (ValueAnimator.areAnimatorsEnabled()) key(item.food) { CountDots(item.count) }
                    Line {
                        val amount = item.grams?.let { "共 ${it.foodNumber()}${item.food.foodUnit()}" }
                        Label(if (item.count == 0) "吃一个，点一下" else amount ?: "请核对重量",
                            Modifier.weight(1f), color = Muted, size = 13)
                        Chip(item.piece?.let { "1${item.unit} ${it.foodNumber()}${item.food.foodUnit()}" }
                            ?: "补重量", item.piece == null) { index = i; dialog = "piece" }
                    }
                }
            }
            Line {
                Chip("＋ 添加食物", true) { dialog = "add" }
                undo?.let { previous -> Chip("撤销") { change(previous) } }
            }
            if (current.counted.isNotEmpty()) Glass { CountTotals(current) }
            PageAction("吃完了", current.counted.isNotEmpty()) {
                index = current.foods.indexOfFirst { it.count > 0 && it.grams == null }
                dialog = if (index >= 0) "piece" else "finish"
            }
            Chip("放弃这次计数") { dialog = "discard" }
        }
    }
    if (mismatch) Confirm("正在数${mealNames[current?.meal]}", "同一时间只能数一场，继续已有的计数？",
        { app.back() }) { mismatch = false }
    val close = { dialog = "" }
    if (dialog == "discard") Confirm("结束这次计数？", "本机计数将清除，已记入的饮食不受影响。", close) {
        close()
        clear()
    }
    if (current == null || saving) return
    when (dialog) {
        "resume" -> Confirm("确认还未记入？", "恢复后再次提交可能产生重复记录。", close) {
            change(current.copy(pending = false))
            close()
        }
        "add" -> Sheet("要数什么？", close) {
            MealCandidates(app) { food ->
                val add = CountFood(food)
                if (current.foods.any { it.sameFood(add) }) app.toast("已经在数${add.name}")
                else change(current.copy(foods = current.foods + add))
                close()
            }
        }
        "reset" -> Confirm("把${current.foods[index].name}清零？", "保留单位和每份重量。", close) {
            change(current.replace(index, current.foods[index].copy(count = 0)), true)
            close()
        }
        "remove" -> Confirm("移除${current.foods[index].name}？", "这一项的计数会清零。", close) {
            change(current.copy(foods = current.foods.filterIndexed { i, _ -> i != index }), true)
            close()
        }
        "piece" -> PieceEditor(current.foods[index], close) {
            change(current.replace(index, it))
            close()
        }
        "finish" -> Sheet("记进${mealNames[current.meal]}", close) {
            Label("${current.date}  ${current.time} 开始")
            CountTotals(current)
            Action("确认记下", Modifier.fillMaxWidth()) { submit(current) }
        }
    }
}

@Composable
private fun PieceEditor(item: CountFood, close: () -> Unit, save: (CountFood) -> Unit) {
    var unit by rememberSaveable { mutableStateOf(item.unit) }
    var raw by rememberSaveable { mutableStateOf(item.piece?.foodNumber().orEmpty()) }
    var write by rememberSaveable { mutableStateOf(item.savePortion) }
    val piece = raw.positiveFoodValue()?.foodNumber()?.toDoubleOrNull()
    val valid = unit.isNotBlank() && piece != null && piece in 0.01..99999.99 &&
        (item.count == 0 || portionWeight(item.count.toString(), true, piece) != null)
    Sheet(item.name, close) {
        PortionUnitField(unit) { unit = it }
        Field(raw, { raw = it }, "一${unit}多少 ${item.food.foodUnit()}", numeric = true)
        if (!valid && raw.isNotBlank()) Label("请核对单位和重量，总量最多 9999.99${item.food.foodUnit()}", color = Danger)
        if (item.canSave) Chip("存为常用份", write) { write = !write }
        Action("确定", Modifier.fillMaxWidth(), valid) {
            save(item.copy(unit = unit.trim(), piece = piece, savePortion = write))
        }
    }
}

@Composable
private fun CountTotals(current: Eating) {
    val counted = current.counted
    counted.forEach { item ->
        val amount = item.grams?.let { "${it.foodNumber()}${item.food.foodUnit()}" } ?: "待核对"
        Label("${item.name}  ${item.count} ${item.unit} · $amount")
    }
    if (counted.any { it.grams == null }) Label("以下合计仅包含已核对重量的食物", size = 12, color = Muted)
    val energy by animateFloatAsState(counted.sumOf { it.nutrient("kcal") }.toFloat(),
        animationSpec = tween(220), label = "总热量")
    Num("${energy.toDouble().foodNumber(1)} 大卡", color = Accent)
    Label(listOf("protein" to "蛋白", "carb" to "碳水", "fat" to "脂肪").joinToString("   ") { (key, label) ->
        "$label ${counted.sumOf { it.nutrient(key) }.foodNumber(1)}g"
    }, size = 13)
}

@Composable
private fun CountDots(count: Int) {
    var previous by remember { mutableIntStateOf(count) }
    var merging by remember { mutableStateOf(false) }
    LaunchedEffect(count) {
        merging = count > previous && count % 10 == 0
        previous = count
        if (merging) {
            delay(440)
            merging = false
        }
    }
    val scale by animateFloatAsState(if (merging) 1.45f else 1f, tween(180), label = "满十")
    val tens = count / 10 - if (merging) 1 else 0
    val ones = if (merging) 10 else count % 10
    Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(10) { n ->
            Box(Modifier.size(8.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                .background(if (n < ones) Accent else LineColor, CircleShape))
        }
        if (merging) Label("$count！", size = 13, color = Accent, bold = true)
        else if (tens > 0) {
            if (tens > 6) Label("× $tens 组", size = 12, color = Accent)
            else repeat(tens) { Box(Modifier.size(13.dp).background(Accent, CircleShape)) }
        }
    }
}
