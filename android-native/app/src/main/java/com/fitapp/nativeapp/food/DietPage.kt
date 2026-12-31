package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.app.DatePickerDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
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
    Page(app, "饮食", titleWeight = FontWeight.ExtraBold, actions = {
        Segments(listOf("记录","趋势"),if(trend)1 else 0, contrastSelection = true) { trend=it==1 }
    }) {
        if (!trend) {
            CountBar(app)
            val today = date == app.day
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.glassFrame(CircleShape).heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ChevronLeft, "前一天", Modifier.size(40.dp)
                        .fitClick(press = PressStyle.Scale) { picked = date.minusDays(1).toString() }.padding(10.dp), tint = Ink)
                    val week = "一二三四五六日"[date.dayOfWeek.value - 1]
                    Label("${date.monthValue}月${date.dayOfMonth}日 · 周$week", Modifier.fitClick(press = PressStyle.Text) {
                        DatePickerDialog(context, { _, y, m, d ->
                            picked = LocalDate.of(y, m + 1, d).takeIf { it != app.day }?.toString()
                        }, date.year, date.monthValue - 1, date.dayOfMonth).apply {
                            datePicker.maxDate = System.currentTimeMillis()
                            show()
                        }
                    }.padding(vertical = 8.dp), size = 14, bold = true)
                    Icon(Icons.Rounded.ChevronRight, "后一天", Modifier.size(40.dp)
                        .fitClick(press = PressStyle.Scale, enabled = !today) {
                            picked = date.plusDays(1).takeIf { it != app.day }?.toString()
                        }.padding(10.dp), tint = if (today) Muted.copy(alpha = .4f) else Ink)
                }
                if (!today) Label("回今天", Modifier.fitClick(press = PressStyle.Text) { picked = null }.padding(8.dp), 13, Accent)
            }
        }
        // 切到趋势时保留当天目标。趋势单独加载，即使当天数据失败也能查看历史。
        NutritionLoad(app, date, request = { app.get("/diet?date=$date") as Obj }) { day ->
            SideEffect { targets = day.optJSONObject("targets") }
            if (!trend) {
                EnergyCard(app, day, date == app.day)
                MealsCard(app, day, date == app.day) { entry = it }
                Glass(verticalInset = 18.dp) { WaterControls(app, date.toString(), day.obj("water")) }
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
    if (meal == "water") {
        Sheet("饮水", onDismiss) {
            NutritionLoad(app, date, request = { app.get("/diet?date=$date") as Obj }) { day ->
                WaterControls(app, date, day.obj("water"), true)
            }
        }
        return
    }
    key(app.epoch, date, meal) {
        val writer = remember { MealWriter(app, date, meal) }
        var inputTime by rememberSaveable { mutableStateOf(mealTime(date, meal, app.day)) }
        var lockedTime by remember { mutableStateOf<String?>(null) }
        MealPanel(date, meal, lockedTime ?: inputTime, lockedTime != null, onDismiss, changeTime = { chosen ->
            if (writer.busy) app.toast("请稍候再改时刻")
            else if (lockedTime == null) inputTime = chosen else writer.submit {
                app.put("/diet/meals/time", json("date" to date, "meal" to meal, "time" to chosen.ifEmpty { null }))
                if (chosen.isNotBlank()) inputTime = chosen
            }
        }) {
            NutritionLoad(app, date, request = { app.get("/diet?date=$date") as Obj }) { day ->
                val items = day.dayMeal(meal).arr("items").objects()
                val recordedTime = if (meal == "snack") null else items.firstOrNull()?.str("time")
                SideEffect { lockedTime = recordedTime }
                MealSheetContent(app, date, meal, items, recordedTime ?: inputTime)
            }
        }
    }
}

@Composable
private fun IntakeBar(fraction: Double, modifier: Modifier) {
    Spacer(modifier.height(10.dp).clip(CircleShape).background(Tint).progressFill(fraction, IntakeFill))
}

@Composable
private fun Modifier.progressFill(fraction: Double, brush: Brush): Modifier {
    val progress = rememberFillFraction(fraction.toFloat())
    return drawBehind {
        val w = size.width * progress.value
        if (w > 0f) drawRoundRect(brush,
            topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f, 0f),
            size = Size(w, size.height), cornerRadius = CornerRadius(minOf(w, size.height) / 2f))
    }
}

@Composable
fun NutrientRows(day: Obj?, valueTopPadding: Dp = 0.dp) {
    val totals = day?.obj("totals")
    val targets = day?.obj("targets")
    val nutrients = listOf(Triple("protein","蛋白",Protein), Triple("carb","碳水",Carb),
        Triple("fat","脂肪",Fat), Triple("water","饮水",Water))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        nutrients.chunked(if (compactForm()) 2 else 4).forEach { row ->
            Line(Modifier.fillMaxWidth()) {
                row.forEach { (key, label, tone) ->
                    val water = key == "water"
                    val value = if (water) (day?.obj("water")?.optDouble("ml", 0.0) ?: 0.0) / 1000
                        else totals?.optDouble(key, 0.0) ?: 0.0
                    val target = if (water) (day?.obj("water")?.optDouble("target") ?: 0.0) / 1000
                        else targets?.optDouble(key) ?: 0.0
                    val decimals = if (water) 1 else 0
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label(label, size = 12, color = Muted)
                        val track = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(tone.copy(alpha = .2f))
                        Spacer(if (target > 0) track.progressFill(value / target, SolidColor(tone)) else track)
                        Num(if (day == null) "—" else "${value.foodNumber(decimals)}/${if (target > 0) target.foodNumber(decimals) else "--"}${if (water) "L" else "g"}",
                            Modifier.padding(top = valueTopPadding), size = 13)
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
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Line {
                Label(if (today) "今天吃了" else "这天吃了", Modifier.weight(1f), size = 16, bold = true)
                if (target > 0) Num(if (target >= kcal) "还差 ${(target - kcal).foodNumber(0)}" else "超出 ${(kcal - target).foodNumber(0)}", color = Muted)
            }
            Line {
                DisplayNum(kcal.foodNumber(0), Modifier.alignByBaseline(), size = if (compactForm()) 34 else 40)
                Num("/ ${if (target > 0) target.foodNumber(0) else "--"} 大卡",
                    Modifier.weight(1f).alignByBaseline(), color = Muted)
            }
        }
        IntakeBar(if (target > 0) kcal / target else 0.0, Modifier.fillMaxWidth())
        if (energy.optBoolean("complete")) {
            val gap = day.optDouble("gap")
            val description = when {
                gap > 0 -> "缺口 ${gap.foodNumber(0)}"
                gap < 0 -> "盈余 ${abs(gap).foodNumber(0)}"
                else -> "收支平衡"
            }
            Line(Modifier.heightIn(min = 24.dp)) {
                val period = if (today) "今日" else "当日"
                Num("${period}消耗 ${energy.amount("totalKcal", 0)} · $description", Modifier.weight(1f), size = 13)
                Text("怎么算的", Modifier.fitClick(press = PressStyle.Text) { detail = true }.padding(vertical = 3.dp),
                    style = FitType.body, fontSize = 13.sp, lineHeight = 18.sp,
                    color = DietLinkInk, textDecoration = TextDecoration.Underline)
            }
        } else {
            val beforeFirstWeight = !today && energy.str("missing") == "weight"
            val link = if (beforeFirstWeight) Modifier else Modifier.fitClick(PressStyle.Card) { app.go("body") }
            Line(Modifier.fillMaxWidth().then(link).clip(RoundedCornerShape(10.dp)).background(Frost)
                .heightIn(min = 40.dp).padding(horizontal = 11.dp, vertical = 7.dp)) {
                Label(if (beforeFirstWeight) "这天之前还没量过体重，算不出消耗" else "档案没填完，暂时算不出今日消耗",
                    Modifier.weight(1f), size = 13, color = Muted)
                if (!beforeFirstWeight) Label("去补全", size = 13)
            }
        }
        NutrientRows(day, valueTopPadding = 3.dp)
    }
    if (detail) Sheet("每日消耗怎么算", { detail = false }) {
        Label("按 Mifflin-St Jeor 公式估算基础代谢。体重取当日结束前最后一次记录。")
        Label("${energy.amount("weightKg")} kg · ${energy.amount("heightCm")} cm · ${energy.str("age")} 岁", color = Muted)
        Label("基础代谢 ${energy.amount("bmr")} × 活动系数 ${energy.amount("activityFactor")} = ${energy.amount("baseKcal")} 大卡")
        Label("加上当天训练手填消耗 ${energy.amount("trainingKcal")} 大卡")
        DisplayNum("总消耗 ${energy.amount("totalKcal")} 大卡")
        Label("总消耗减去实际摄入，正值为缺口，负值为盈余。", color = Muted)
    }
}

@Composable
private fun MealsCard(app: FitApp, day: Obj, today: Boolean, open: (String) -> Unit) {
    val photos = day.arr("photoMeals").texts()
    Glass(verticalInset = 11.dp) {
        mealNames.entries.forEachIndexed { index, (key, name) ->
            if (index > 0) HorizontalDivider(thickness = Dp.Hairline, color = LineColor)
            val meal = day.dayMeal(key)
            val items = meal.arr("items").objects()
            val time = meal.str("firstTime").takeIf(String::isNotEmpty)?.plus(" · ").orEmpty()
            val amount = items.sumOf { it.optDouble("kcal", 0.0) }.foodNumber(0)
            Line(Modifier.fillMaxWidth().fitCombinedClick(
                onClick = { open(key) },
                onLongClick = { if (today) app.go("eat-count", arg = key) else app.toast("边吃边数只记今天") }
            ).padding(vertical = 6.4.dp)) {
                FitIcon(Glyph.entries[index+6],MealInks[index],Modifier.size(38.dp)
                    .background(MealTints[index],androidx.compose.foundation.shape.RoundedCornerShape(11.dp)).padding(8.dp))
                MealRecordText(name, key in photos, if (items.isEmpty()) "未记录" else "$time${items.size} 项 · $amount 大卡")
                FitIcon(Glyph.ChevronRight, Muted.copy(alpha = .8f), Modifier.size(19.dp))
            }
        }
    }
}

@Composable
internal fun RowScope.MealRecordText(name: String, hasPhoto: Boolean, summary: String) {
    val compact = compactForm()
    @Composable fun heading() {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Label(name, size = 14, bold = true)
            if (hasPhoto) Label("照片", Modifier.background(Tint, CircleShape)
                .padding(horizontal = 5.dp, vertical = 1.dp), size = 11, color = Muted)
        }
    }
    if (compact) {
        Column(Modifier.weight(1f)) {
            heading()
            Num(summary, size = 13, color = Muted)
        }
    } else {
        heading()
        Text(summary, Modifier.weight(1f), style = FitType.number, fontSize = 13.sp, lineHeight = 18.sp,
            color = Muted, textAlign = TextAlign.End)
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
        val compact = compactForm()
        Line {
            if (!compact) {
                FitIcon(Glyph.Water, MealInks[4], Modifier.align(Alignment.Top).size(38.dp)
                    .background(MealTints[4], RoundedCornerShape(11.dp)).padding(8.dp))
            }
            Column(Modifier.weight(1f).padding(start = if (compact) 0.dp else 3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val toggle = if (drinks.isEmpty()) Modifier else Modifier.fitClick(press = PressStyle.Text) { expanded = !expanded }
                Column(toggle.fillMaxWidth()) {
                    Line {
                        Label("饮水", size = 13, color = Muted)
                        if (drinks.isNotEmpty()) Label("${drinks.size} 笔 ${if (expanded) "⌄" else "›"}", size = 13)
                    }
                    val goal = water.optInt("target").takeIf { it > 0 }?.toString() ?: "--"
                    Line {
                        DisplayNum(water.optInt("ml").toString(), Modifier.alignByBaseline(), size = 24)
                        Num("/ $goal ml", Modifier.alignByBaseline(), size = 13, color = Muted)
                    }
                }
                if (newStep == null) {
                    Num("每次 $step ml", Modifier.fitClick(press = PressStyle.Text) { newStep = step.toString() }.drawBehind {
                        val y = size.height - .5.dp.toPx()
                        drawLine(DietLinkInk, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))
                    }.padding(bottom = 1.dp), 13, DietLinkInk)
                }
            }
            Icon(Icons.Rounded.Remove, "撤销最后一笔饮水", Modifier.size(44.dp)
                .fitClick(PressStyle.Scale, enabled = !busy && last != null) {
                    last?.let { execute { app.delete("/diet/water/drinks/${it.getLong("id")}") } }
                }.clip(CircleShape).background(Tint).padding(11.dp), tint = if (last != null) Ink else Muted)
            Icon(Icons.Rounded.Add, "增加 $step ml 饮水", Modifier.size(44.dp)
                .fitClick(PressStyle.Scale, enabled = !busy) {
                    execute { app.post("/diet/water/drinks", json("date" to date, "ml" to step, "time" to mealClock())) }
                }.clip(CircleShape).background(MealTints[4]).padding(11.dp), tint = MealInks[4])
        }
        if (newStep != null) Line {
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
                Num(item.str("time", "未设时刻"), Modifier.weight(1f), color = Muted)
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
            if (confirming) Confirm("删除饮水记录", "删除后不可恢复。", { confirming = false }, "删除", true) {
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
                    if (compact && targetLabel != null) Num(targetLabel, size = 13, color = Muted)
                }
                if (!compact && targetLabel != null) Num(targetLabel, size = 13, color = Muted)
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
                    "kcal" -> Ink
                    "carb" -> Carb
                    "protein" -> Protein
                    "fat" -> Fat
                    "water" -> Water
                    else -> Accent
                }
                Trend(points.map { it.optDouble(metric).toFloat() }, modifier, color,
                    points.map { it.str("date") }, unit, target = goal?.toFloat(), zeroBased = true,
                    inlineHint = false, lineOnly = metric == "kcal", breakOnMissing = true)
                Label("单指按住看数值 · 双指捏合缩放 · 双指拖动平移", color = Muted, size = 12)
                Label("未记录的日期也会显示为 0。", color = Muted, size = 12)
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
                DialogUploads()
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
