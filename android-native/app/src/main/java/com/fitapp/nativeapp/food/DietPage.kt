package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import android.app.DatePickerDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import kotlin.math.abs

@Composable
internal fun DietPage(app: FitApp, arg: String) {
    var trend by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable {
        mutableStateOf(runCatching { LocalDate.parse(arg).takeIf { !it.isAfter(app.day) }?.toString() }.getOrNull())
    }
    var entry by rememberSaveable { mutableStateOf(arg.takeIf { it in mealNames || it == "water" }) }
    val date = picked?.let { LocalDate.parse(it) } ?: app.day
    val context = LocalContext.current
    var targets by remember(app, date) { mutableStateOf<Obj?>(null) }
    Page(app, "饮食", actions = {
        Segments(listOf("记录","趋势"),if(trend)1 else 0) { trend=it==1 }
    }) {
        if (!trend) {
            CountBar(app)
            Line {
                Chip("‹") { picked = date.minusDays(1).toString() }
                val label = if (date == app.day) "今天" else "周${"一二三四五六日"[date.dayOfWeek.value - 1]}"
                Label("${date.monthValue}月${date.dayOfMonth}日 · $label", Modifier.weight(1f).clickable {
                    DatePickerDialog(context, { _, y, m, d ->
                        picked = LocalDate.of(y, m + 1, d).takeIf { it != app.day }?.toString()
                    }, date.year, date.monthValue - 1, date.dayOfMonth).apply {
                        datePicker.maxDate = System.currentTimeMillis()
                        show()
                    }
                }, bold = true)
                if (date < app.day) {
                    Chip("今天") { picked = null }
                    Chip("›") { picked = date.plusDays(1).takeIf { it != app.day }?.toString() }
                }
            }
        }
        // 切到趋势时保留当天目标。趋势单独加载，即使当天数据失败也能查看历史。
        NutritionLoad(app, date, request = { app.get("/diet?date=$date") as Obj }) { day ->
            SideEffect { targets = day.optJSONObject("targets") }
            if (!trend) {
                EnergyCard(app, day, date == app.day)
                MealsCard(app, day, date == app.day) { entry = it }
                Glass { WaterControls(app, date.toString(), day.obj("water")) }
                Chip("食物库") { app.go("foods") }
            }
        }
        if (trend) DietTrends(app, targets)
    }
    entry?.let { meal ->
        val fixedDate = rememberSaveable(meal) { date.toString() }
        DietEntry(app, fixedDate, meal) { entry = null }
    }
}

@Composable
fun DietEntry(app: FitApp, date: String, meal: String, onDismiss: () -> Unit) {
    var summary by remember(app.epoch, date, meal) { mutableStateOf<String?>(null) }
    Sheet(mealNames[meal] ?: "饮水", onDismiss, footer = if (meal == "water") null else {
        {
            Line(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Column(Modifier.weight(1f)) {
                    Label("本餐合计", color = Muted, size = 13)
                    Num(summary ?: "—", size = 19)
                }
                Action("完成", onClick = onDismiss)
            }
        }
    }) {
        NutritionLoad(app, date, request = { app.get("/diet?date=$date") as Obj }) { day ->
            if (meal == "water") {
                WaterControls(app, date, day.obj("water"), true)
            } else {
                val items = day.dayMeal(meal).arr("items").objects()
                val calories = items.sumOf { it.optDouble("kcal", 0.0) }.foodNumber(0)
                SideEffect { summary = "$calories 大卡" }
                MealSheetContent(app, date, meal, items, onDismiss)
            }
        }
    }
}

@Composable
private fun IntakeBar(fraction: Double, color: Color, modifier: Modifier) {
    Box(modifier.height(7.dp).clip(CircleShape).background(LineColor)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.0, 1.0).toFloat()).clip(CircleShape).background(color))
    }
}

@Composable
fun NutrientRows(day: Obj) {
    val totals = day.obj("totals")
    val targets = day.obj("targets")
    val nutrients = listOf(Triple("protein","蛋白",Protein), Triple("carb","碳水",Carb),
        Triple("fat","脂肪",Fat), Triple("water","饮水",Water))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        nutrients.chunked(if (compactForm()) 2 else 4).forEach { row ->
            Line(Modifier.fillMaxWidth()) {
                row.forEach { (key, label, tone) ->
                    val water = key == "water"
                    val value = if (water) day.obj("water").optDouble("ml", 0.0) / 1000 else totals.optDouble(key, 0.0)
                    val target = if (water) day.obj("water").optDouble("target") / 1000 else targets.optDouble(key)
                    val decimals = if (water) 1 else 0
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label(label, size = 12, color = Muted)
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(tone.copy(alpha = .2f))) {
                            if (target > 0) Box(Modifier.fillMaxHeight()
                                .fillMaxWidth((value / target).toFloat().coerceIn(0f,1f)).clip(CircleShape).background(tone))
                        }
                        Num("${value.foodNumber(decimals)}/${if (target > 0) target.foodNumber(decimals) else "--"}${if (water) "L" else "g"}", size = 13)
                    }
                }
            }
        }
    }
}

@Composable
private fun EnergyCard(app: FitApp, day: Obj, today: Boolean) {
    val kcal = day.obj("totals").optDouble("kcal", 0.0)
    val target = day.obj("targets").optDouble("kcal")
    val energy = day.obj("energy")
    var detail by remember { mutableStateOf(false) }
    Glass {
        Line {
            Label(if (today) "今天吃了" else "这天吃了", Modifier.weight(1f), size = 18, bold = true)
            if (target > 0) Label(if (target >= kcal) "还差 ${(target - kcal).foodNumber(0)}" else "超出 ${(kcal - target).foodNumber(0)}", color = Muted)
        }
        Line {
            Num(kcal.foodNumber(0), size = 36)
            Label("/ ${target.foodNumber(0)} 大卡", Modifier.weight(1f), color = Muted)
            Chip("目标") { app.go("settings") }
        }
        IntakeBar(if (target > 0) kcal / target else 0.0, Accent, Modifier.fillMaxWidth())
        if (energy.optBoolean("complete")) {
            val gap = day.optDouble("gap")
            val description = when {
                gap > 0 -> "缺口 ${gap.foodNumber(0)}"
                gap < 0 -> "盈余 ${abs(gap).foodNumber(0)}"
                else -> "收支平衡"
            }
            Line {
                Label("消耗 ${energy.amount("totalKcal", 0)} · $description", Modifier.weight(1f), size = 13)
                Label("怎么算的", Modifier.clickable { detail = true }, size = 13, color = Accent)
            }
        } else {
            Label(if (energy.str("missing") == "weight") "缺少当日或更早的体重，去记录 ›" else "补全身体档案后计算消耗 ›",
                Modifier.clickable { app.go("body") }, size = 13, color = Muted)
        }
        NutrientRows(day)
    }
    if (detail) Sheet("每日消耗怎么算", { detail = false }) {
        Label("按 Mifflin-St Jeor 公式估算基础代谢。体重取当日结束前最后一次记录。")
        Label("${energy.amount("weightKg")} kg · ${energy.amount("heightCm")} cm · ${energy.str("age")} 岁", color = Muted)
        Label("基础代谢 ${energy.amount("bmr")} × 活动系数 ${energy.amount("activityFactor")} = ${energy.amount("baseKcal")} 大卡")
        Label("加上当天训练手填消耗 ${energy.amount("trainingKcal")} 大卡")
        Num("总消耗 ${energy.amount("totalKcal")} 大卡")
        Label("总消耗减去实际摄入，正值为缺口，负值为盈余。", color = Muted)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MealsCard(app: FitApp, day: Obj, today: Boolean, open: (String) -> Unit) {
    val photos = day.arr("photoMeals").texts()
    Glass {
        mealNames.entries.forEachIndexed { index, (key, name) ->
            if (index > 0) FoodRule()
            val meal = day.dayMeal(key)
            val items = meal.arr("items").objects()
            val time = meal.str("firstTime").takeIf(String::isNotEmpty)?.plus(" · ").orEmpty()
            val amount = items.sumOf { it.optDouble("kcal", 0.0) }.foodNumber(0)
            Line(Modifier.fillMaxWidth().combinedClickable(
                onClick = { open(key) },
                onLongClick = { if (today) app.go("eat-count", arg = key) else app.toast("边吃边数只记今天") }
            ).padding(vertical = 6.dp)) {
                FitIcon(Glyph.entries[index+6],MealInks[index],Modifier.size(38.dp)
                    .background(MealTints[index],androidx.compose.foundation.shape.RoundedCornerShape(11.dp)).padding(8.dp))
                Label(name,Modifier.weight(1f),bold=true)
                if (key in photos) Icon(Icons.Rounded.Photo, "照片", Modifier.size(15.dp), tint = Muted)
                Label(if (items.isEmpty()) "未记录" else "$time${items.size} 项 · $amount 大卡", size = 13, color = Muted)
                Label("›", size = 20, color = Muted)
            }
        }
        if (today) Chip("边吃边数") { app.go("eat-count") }
    }
}

internal suspend fun FitApp.quickDrink(date:String):Int {
    val step=actionSettings().optInt("waterStepMl",250)
    post("/diet/water",json("date" to date,"delta" to step))
    return step
}

internal suspend fun FitApp.saveWaterStep(step:Int) {
    put("/settings",actionSettings().put("waterStepMl",step))
}

@Composable
private fun WaterControls(app: FitApp, date: String, water: Obj, show: Boolean = false) {
    var expanded by rememberSaveable(date) { mutableStateOf(show) }
    var editing by remember(date) { mutableStateOf<Obj?>(null) }
    var amount by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var newStep by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val drinks = water.arr("drinks").objects()
    val last = drinks.maxByOrNull { it.optLong("id") }
    fun execute(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        app.run { try { block() } finally { busy = false } }
    }
    NutritionLoad(app, "waterSettings", request = { app.get("/settings") as Obj }) { settings ->
        val step = settings.optInt("waterStepMl", 250)
        Line {
            Column(Modifier.weight(1f).clickable { expanded = !expanded }) {
                Label("饮水   ${drinks.size} 笔  ${if (expanded) "⌄" else "›"}", bold = true)
                Num("${water.optInt("ml")} / ${water.amount("target", 0)} ml", size = 18)
            }
            Chip("−") { last?.let { execute { app.delete("/diet/water/drinks/${it.getLong("id")}") } } }
            Chip("＋", true) {
                execute { app.post("/diet/water/drinks", json("date" to date, "ml" to step, "time" to mealClock())) }
            }
        }
        if (newStep == null) {
            Label("每次 $step ml  ·  点此调整", Modifier.clickable { newStep = step.toString() }, 13, Water)
        } else Line {
            Field(newStep.orEmpty(), { newStep = it }, "10–2000 ml", Modifier.weight(1f), true)
            Action("保存", enabled = !busy && (newStep?.toIntOrNull() ?: 0) in 10..2000) {
                val n = newStep?.toIntOrNull() ?: return@Action
                execute {
                    app.saveWaterStep(n)
                    newStep = null
                }
            }
        }
    }
    if (expanded) {
        drinks.forEach { item ->
            FoodRule()
            Line {
                Label(item.str("time", "未设时刻"), Modifier.weight(1f), color = Muted)
                Num("${item.str("ml")} ml", size = 16)
                Chip("修改") {
                    amount = item.str("ml")
                    time = item.str("time")
                    editing = item
                }
            }
        }
    }
    editing?.let { item ->
        val path = "/diet/water/drinks/${item.getLong("id")}"
        Sheet("修改饮水记录", { editing = null }) {
            Field(amount, { amount = it }, "饮水量（ml）", numeric = true)
            TimeChoice(time) { time = it }
            Action("保存", enabled = !busy && (amount.toIntOrNull() ?: 0) in 1..5000) {
                execute {
                    val body = json("ml" to amount.toInt())
                    if (time.isBlank()) body.put("clearTime", true) else body.put("time", time)
                    app.put(path, body)
                    editing = null
                }
            }
            var confirming by remember { mutableStateOf(false) }
            Chip("删除这笔") { confirming = true }
            if (confirming) Confirm("删除饮水记录", "删除后不可恢复。", { confirming = false }) {
                execute { app.delete(path); editing = null }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DietTrends(app: FitApp, targets: Obj?) {
    val options = mapOf("kcal" to "热量", "protein" to "蛋白", "carb" to "碳水", "fat" to "脂肪", "water" to "饮水")
    var metric by rememberSaveable { mutableStateOf("kcal") }
    var expanded by remember { mutableStateOf(false) }
    NutritionLoad(app, app.day, request = { app.get("/diet/trend") as Obj }) { trend ->
        val points = remember(trend) { trend.arr("days").objects() }
        if (points.isEmpty()) Label("还没有饮食记录", color = Muted) else {
            val unit = when (metric) {
                "kcal" -> " 大卡"
                "water" -> " ml"
                else -> " g"
            }
            val goal = targets?.optDouble(metric)?.takeIf { it.isFinite() && it > 0 }
            val compact = compactForm()
            val title: @Composable RowScope.() -> Unit = {
                val targetLabel = goal?.let { "目标 ${it.foodNumber(0)}$unit" }
                Column(Modifier.weight(1f)) {
                    Label(options.getValue(metric), bold = true)
                    if (compact && targetLabel != null) Label(targetLabel, size = 13, color = Muted)
                }
                if (!compact && targetLabel != null) Label(targetLabel, size = 13, color = Muted)
            }
            val metrics: @Composable () -> Unit = {
                if (!compact) {
                    val keys = options.keys.toList()
                    Segments(options.values.toList(), keys.indexOf(metric), Modifier.fillMaxWidth()) { metric = keys[it] }
                } else FlowRow(
                    Modifier.fillMaxWidth(), maxItemsInEachRow = 3,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    options.forEach { (k, name) -> Chip(name, k == metric) { metric = k } }
                }
            }
            val chart: @Composable (Modifier) -> Unit = { modifier ->
                val color = when (metric) {
                    "carb" -> Carb
                    "protein" -> Protein
                    "fat" -> Fat
                    "water" -> Water
                    else -> Accent
                }
                Trend(points.map { it.optDouble(metric).toFloat() }, modifier, color,
                    points.map { it.str("date") }, unit, target = goal?.toFloat(), zeroBased = true, inlineHint = false)
                Label("单指按住看数值 · 双指捏合缩放 · 双指拖动平移", color = Muted, size = 12)
            }
            metrics()
            Glass(verticalInset = 13.dp) {
                Line {
                    title()
                    Chip("全屏") { expanded = true }
                }
                chart(Modifier.fillMaxWidth().height(180.dp))
            }
            if (expanded) Dialog({ expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Column(Modifier.fillMaxSize().background(Surface).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Line {
                        title()
                        Chip("关闭") { expanded = false }
                    }
                    metrics()
                    chart(Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}
