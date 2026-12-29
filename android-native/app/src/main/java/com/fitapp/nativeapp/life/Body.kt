package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import java.time.*
import java.math.BigDecimal
import java.math.RoundingMode

private val girths = linkedMapOf("chest" to "胸围", "waist" to "腰围", "hip" to "臀围", "arm" to "臂围")
private val activity = mapOf("sedentary" to "久坐", "light" to "经常走动", "active" to "体力工作")

private val bodyFieldNames = mapOf("weight" to "体重", "bodyFat" to "体脂率") + girths

/** The source is a single measurement. Unit changes do not make a prefilled value manual. */
internal fun bodyPrefillHint(date: String, data: Map<String, String>, edited: Set<String>): String? {
    if (date.isBlank()) return null
    val remaining = bodyFieldNames.filterKeys { it !in edited && !data[it].isNullOrBlank() }.values
    if (remaining.isEmpty()) return null
    return "已预填 $date 的${remaining.joinToString("、")}，没量的项目请清空"
}

internal fun bodyPageLabel(page: Int, rows: Int, total: Int): String {
    val more = rows > 20
    val end = page * 20 + minOf(rows, 20)
    return when {
        page == 0 && !more -> "共 $rows 条"
        rows == 0 -> "第 ${page + 1} 页"
        !more -> "第 ${page + 1} / ${page + 1} 页"
        total > end -> "第 ${page + 1} / ${(total - 1) / 20 + 1} 页"
        else -> "第 ${page + 1} 页"
    }
}

internal fun energySubstitution(e: Obj): String? {
    val adjustment = when (e.str("sex")) {
        "male" -> "+ 5"
        "female" -> "− 161"
        else -> return null
    }
    if (listOf("weightKg", "heightCm", "age", "bmr").any { e.str(it).isBlank() }) return null
    return "10 × ${e.str("weightKg")} kg + 6.25 × ${e.str("heightCm")} cm − 5 × ${e.str("age")} 岁 $adjustment ≈ ${e.str("bmr")} 大卡"
}

internal fun displayMass(kg: String, jin: Boolean): String {
    val n = kg.toBigDecimalOrNull() ?: return ""
    return (if (jin) n * BigDecimal(2) else n)
        .setScale(if (jin) 1 else 2, RoundingMode.HALF_UP).toPlainString()
}

private fun weightKg(text: String, jin: Boolean): BigDecimal {
    val number = text.toBigDecimalOrNull()
    require(number != null && text.matches(Regex("""\d+(\.\d+)?"""))) { "请检查体重数值" }
    require(number.scale() <= (if (jin) 1 else 2)) { "斤最多一位小数，千克最多两位" }
    val kg = if (jin) number.divide(BigDecimal(2)) else number
    require(kg.toDouble() in 20.0..400.0) { "体重应在 20–400 kg 之间" }
    return kg
}

/** Only direct typing replaces the exact kg value. A display in 斤 is intentionally rounded. */
internal data class BodyWeightInput(val kg: String, val jin: Boolean, val typed: String? = null) {
    val text: String get() = typed ?: displayMass(kg, jin)

    private fun exactKg(): String = when {
        typed == null -> kg
        typed.isBlank() -> ""
        else -> weightKg(typed.trim(), jin).toPlainString()
    }

    fun switchTo(toJin: Boolean) = BodyWeightInput(exactKg(), toJin)

    fun payload(other: Map<String, String>, at: LocalDateTime) =
        measurement(other + ("weight" to exactKg()), false, at)
}

internal fun measurement(data: Map<String, String>, jin: Boolean, at: LocalDateTime): Obj {
    val payload = json("measuredAt" to at.format(minuteFormat), "note" to data["note"].orEmpty().trim())
    var any = false
    bodyFieldNames.forEach { (key, label) ->
        val text = data[key].orEmpty().trim()
        if (text.isEmpty()) return@forEach
        val n = if (key == "weight") weightKg(text, jin) else {
            val number = text.toBigDecimalOrNull()
            require(number != null && text.matches(Regex("""\d+(\.\d+)?"""))) { "请检查${label}数值" }
            if (key == "bodyFat") require(number.scale() <= 1 && number.toDouble() in 3.0..75.0) {
                "体脂率 3–75，最多一位小数"
            } else require(number.toDouble() in 10.0..250.0) { "$label 应在 10–250 cm 之间" }
            number
        }
        payload.put(key, n)
        any = true
    }
    require(any) { "至少填写一项测量值" }
    return payload
}

internal fun switchMass(input:String,toJin:Boolean):String {
    if(input.isBlank()) return ""
    val n=input.trim().toBigDecimalOrNull() ?: return input
    return displayMass((if(toJin) n else n.divide(BigDecimal(2))).toPlainString(),toJin)
}

internal fun measuredDays(rows:List<Obj>,key:String):List<Pair<String,Float>> {
    val records=sortedMapOf<LocalDate,Float>()
    for(row in rows) {
        val day=runCatching { LocalDate.parse(row.str("date").take(10)) }.getOrNull() ?: continue
        val value=row.optDouble(key).toFloat()
        if(value.isFinite()) records[day]=minOf(records[day] ?: value,value)
    }
    if(records.isEmpty()) return emptyList()
    val start=records.firstKey()
    val days=records.lastKey().toEpochDay()-start.toEpochDay()+1
    // An erroneous centuries-old date must not allocate millions of strings.
    if(days>73050) return records.map { it.key.toString() to it.value }
    return List(days.toInt()) { i ->
        val day=start.plusDays(i.toLong())
        day.toString() to (records[day] ?: Float.NaN)
    }
}

internal class BodyRecordEditor(adding: Boolean = false) {
    var pending by mutableStateOf(if (adding) Any() else null)
        private set
    var record by mutableStateOf<Obj?>(null)
        private set

    fun add() {
        if (pending == null && record == null) pending = Any()
    }

    fun dismiss() {
        pending = null
        record = null
    }

    fun edit(row: Obj) {
        pending = null
        record = row
    }

    fun prefill(request: Any, source: Obj) {
        // 切到已有记录或管理后，即使响应先于下一帧的协程取消到达，也不能再打开新增表单。
        if (pending !== request) return
        edit(Obj(source.toString()).apply {
            put("prefilled", source.str("date").take(10))
            remove("id")
            remove("date")
            remove("note")
        })
    }

    companion object {
        val saver = Saver<BodyRecordEditor, Boolean>(
            save = { it.pending != null }, restore = { BodyRecordEditor(it) }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BodyPage(app: FitApp, arg: String) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember(app.userId) { mutableStateOf(setOf<Long>()) }
    var selecting by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val editor = rememberSaveable(app.userId, arg, saver = BodyRecordEditor.saver) {
        BodyRecordEditor(adding = arg == "new")
    }
    var profile by remember { mutableStateOf<Obj?>(null) }
    var energy by remember { mutableStateOf<Obj?>(null) }
    val jin = app.pref("weightUnit", "jin") == "jin"
    val unit = if (jin) "斤" else "kg"
    var deleting by remember { mutableStateOf(false) }
    var recordCount by remember(app.userId, app.revision) { mutableIntStateOf(-1) }
    fun leave() {
        if (deleting) return
        editor.dismiss()
        if (selecting) { selecting=false; selected=emptySet() }
        else app.back()
    }
    BackHandler(selecting) { leave() }
    FloatingListPage(app, "身体档案", selecting, "记录今天的数据", Icons.Rounded.Add,
        onAction = { if (!selecting) editor.add() }, onBack = ::leave, actions = {
        Chip(if (selecting) "取消" else "管理") {
            if (!deleting) {
                editor.dismiss()
                selected = emptySet()
                selecting = !selecting
            }
        }
    }) {
        LoadLife(app, "profile", { app.get("/profile") as Obj }) { person ->
            BodyProfileCard(person, onEdit = {
                editor.dismiss()
                profile = person
            }, onExplain = {
                editor.dismiss()
                energy = it
            })
        }
        LoadLife(app, "body", { app.get("/body") as Obj }) { overview ->
            SideEffect { recordCount = overview.optInt("recordCount", -1) }
            BodyCards(overview, jin) { app.setPref("weightUnit", if (jin) "kg" else "jin") }
            editor.pending?.let { request ->
                val owner = app.userId
                LaunchedEffect(owner, request) {
                    val last = try {
                        (app.get("/body/records?limit=20&offset=0") as Arr)
                            .objects().firstOrNull { !it.isNull("weight") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { null }
                    if (app.userId == owner) editor.prefill(request, last ?: overview.obj("latest"))
                }
            }
        }
        Glass {
            Line {
                Label("全部记录", Modifier.weight(1f), bold = true)
                if (deleting) Label("正在删除…",size=13,color=Muted)
            }
            LoadLife(app, page, {
                (app.get("/body/records?limit=21&offset=${page * 20}") as Arr).objects()
            }) { rows ->
                if (rows.isEmpty()) Label("还没有记录", color = Muted)
                val visible=rows.take(20).mapTo(mutableSetOf()) { it.getLong("id") }
                if (selecting) PageBottom {
                    MeasurementSelection(selected.size, visible.isNotEmpty(), selected.containsAll(visible), deleting,
                        { selected = selected.toggleScope(visible) }, { delete = true })
                }
                rows.take(20).forEach { row ->
                    val id = row.getLong("id")
                    val fields = girths.mapNotNull { (k, l) ->
                        row.str(k).takeIf { it.isNotEmpty() }?.let { "$l $it" }
                    }
                    val weight = displayMass(row.str("weight"), jin)
                    val diff = displayMass(row.str("diff"), jin)
                    HorizontalDivider(color = LineColor)
                    Column(Modifier.fillMaxWidth().fitCombinedClick(onLongClick = {
                        if (!deleting) {
                            editor.dismiss()
                            selecting = true
                            selected = selected + id
                        }
                    }, onClick = {
                        if (deleting) return@fitCombinedClick
                        if (selecting) selected = if (id in selected) selected - id else selected + id
                        else editor.edit(row)
                    }).padding(vertical = 8.dp)) {
                        Line {
                            if (selecting) Label(if (id in selected) "✓" else "○", color = Accent)
                            Label(row.str("date").replace('T', ' ').take(16), Modifier.weight(1f), size = 13)
                            if (weight.isNotBlank()) Num("$weight $unit", size = 17)
                        }
                        val info = buildList {
                            if (diff.isNotBlank()) add("较上次 $diff $unit")
                            if (!row.isNull("bodyFat")) add("体脂 ${row.str("bodyFat")}%")
                            addAll(fields)
                        }
                        if (info.isNotEmpty()) Label(info.joinToString(" · "), size = 13, color = Muted)
                        row.str("note").takeIf { it.isNotBlank() }?.let { Label(it, size = 14) }
                    }
                }
                if (rows.isNotEmpty() || page > 0) Line {
                    if (page > 0) Chip("上一页") { page-- }
                    Label(bodyPageLabel(page, rows.size, recordCount), Modifier.weight(1f), size = 13, color = Muted)
                    if (rows.size > 20) Chip("下一页") { page++ }
                }
            }
        }
    }
    profile?.let { ProfileForm(app, it) { profile = null } }
    energy?.let { e ->
        Sheet("今日消耗怎么算的", { energy = null }) {
            Label("体重 ${e.str("weightKg")} kg · ${e.str("weightAt").replace("T", " ").take(16)}", color = Muted)
            Label("基础代谢 ${e.str("bmr")} × 活动系数 ${e.str("activityFactor")} = ${e.str("baseKcal")} 大卡")
            Label("日常活动不含专门训练。另加今天手填训练消耗 ${e.str("trainingKcal", "0")} 大卡。")
            DisplayNum("合计 ${e.str("totalKcal")} 大卡")
            energySubstitution(e)?.let { formula ->
                var expanded by remember { mutableStateOf(false) }
                Chip(if (expanded) "收起计算步骤" else "查看计算步骤") { expanded = !expanded }
                if (expanded) {
                    Label("基础代谢 · Mifflin-St Jeor", bold = true)
                    Label(formula)
                    Label("基础代谢和乘以活动系数后的结果分步四舍五入，再加上训练消耗。", color = Muted, size = 13)
                    Label("${e.str("baseKcal")} + ${e.str("trainingKcal", "0")} = ${e.str("totalKcal")} 大卡")
                }
            }
        }
    }
    editor.record?.let { row -> BodyForm(app, row, jin, { editor.dismiss() }) { page = 0 } }
    if (delete) Confirm("删除 ${selected.size} 条测量记录？", "移入回收站，30 天内可恢复。", { delete = false }, "删除", true) {
        delete = false
        val ids = selected.toList()
        if(!deleting && ids.isNotEmpty()) {
            deleting=true
            app.run {
                try {
                    app.post("/body/batch-delete", json("ids" to ids))
                    page=0
                    selected=emptySet()
                    selecting=false
                } finally { deleting=false }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeasurementSelection(
    count: Int, hasRows: Boolean, all: Boolean, deleting: Boolean,
    toggle: () -> Unit, remove: () -> Unit
) {
    FlowRow(Modifier.fillMaxWidth().glassFrame(FitRound, FloatFrost).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label("已选 $count 项", Modifier.padding(vertical = 8.dp), size = 13, bold = true)
        if (!deleting && hasRows) Chip(if (all) "取消全选" else "全选本页", onClick = toggle)
        if (!deleting && count > 0) Chip("删除 $count 项", onClick = remove)
    }
}

private fun Obj.measurementDate(): String {
    val raw = str("date").take(10)
    val day = runCatching { LocalDate.parse(raw) }.getOrNull() ?: return raw
    return "${day.monthValue}月${day.dayOfMonth}日"
}

@Composable
internal fun EmptyBodyProfile(onEdit: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 21.dp)) {
        Label("还没填个人档案", bold = true)
        Spacer(Modifier.height(7.dp))
        Text("填一下性别、生日、身高和活动量，就能算出每天消耗。", color = Muted, fontSize = 13.sp, lineHeight = 21.sp)
        Spacer(Modifier.height(11.dp))
        Label("去填写", Modifier.fitClick(PressStyle.Scale, role = Role.Button, onClick = onEdit)
            .glassFrame(CircleShape, FloatFrost)
            .padding(horizontal = 15.dp, vertical = 10.dp), size = 14, bold = true)
    }
}

private class BodyMetric(val label: String, value: String?, cm: Boolean = false) {
    val text = buildAnnotatedString {
        if (value.isNullOrBlank()) append("—") else {
            append(value)
            if (cm) withStyle(SpanStyle(color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)) {
                append(" cm")
            }
        }
    }
}

@Composable
private fun BodyMetrics(metrics: List<BodyMetric>, large: Boolean = false) {
    val style = if (large) FitType.metric.copy(fontSize = 21.sp, lineHeight = 29.sp)
        else FitType.number.copy(fontSize = 15.sp, lineHeight = 22.sp)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 3.dp)) {
        // 一起测量数值和单位。任一列放不下时整行改成两列或单列，避免单独换行的 cm。
        val cell = metrics.maxOf {
            maxOf(measurer.measure(it.label, FitType.caption).size.width, measurer.measure(it.text, style).size.width)
        }
        val gap = with(LocalDensity.current) { 2 * 9.dp.roundToPx() + 0.5.dp.roundToPx() }
        val columns = when {
            !compactForm() && cell * 4 + gap * 3 <= constraints.maxWidth -> 4
            cell * 2 + gap <= constraints.maxWidth -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            metrics.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    group.forEachIndexed { index, metric ->
                        if (index > 0) VerticalDivider(Modifier.padding(horizontal = 9.dp), thickness = 0.5.dp, color = LineColor)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Label(metric.label, color = Muted, size = 12)
                            Text(metric.text, color = Ink, style = style)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BodyProfileCard(person: Obj, onEdit: () -> Unit, onExplain: (Obj) -> Unit) {
    val complete = person.optBoolean("complete")
    Glass {
        Line {
            Label("个人档案", Modifier.weight(1f), bold = true)
            if (complete) Chip("编辑", onClick = onEdit)
        }
        if (!complete) {
            EmptyBodyProfile(onEdit)
            return@Glass
        }
        val sex = when (person.str("sex")) {
            "female" -> "女"
            "male" -> "男"
            else -> null
        }
        val height = person.str("heightCm").toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()
        BodyMetrics(listOf(
            BodyMetric("性别", sex),
            BodyMetric("年龄", person.str("age")),
            BodyMetric("身高", height, cm = true),
            BodyMetric("活动量", activity[person.str("activityLevel")])
        ))
        HorizontalDivider(Modifier.padding(vertical = 4.dp), thickness = 0.5.dp, color = LineColor)
        val info = person.obj("energy")
        if (info.optBoolean("complete")) {
            @Composable fun calories(modifier: Modifier) {
                Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DisplayNum(info.str("totalKcal"), Modifier.alignByBaseline(), size = 24)
                    Label("大卡 · 今日消耗", Modifier.alignByBaseline(), size = 12, color = Muted)
                }
            }
            if (compactForm()) {
                calories(Modifier.fillMaxWidth())
                Chip("怎么算的") { onExplain(info) }
            } else Line {
                calories(Modifier.weight(1f))
                Chip("怎么算的") { onExplain(info) }
            }
        } else Label("记录体重后可估算每日消耗", color = Muted)
    }
}

@Composable
private fun BodyWeightReading(mass: String, unit: String, toggle: () -> Unit) {
    val measurer = rememberTextMeasurer()
    val action = if (unit == "斤") "切换至千克" else "切换至斤"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth - with(LocalDensity.current) { 28.dp.roundToPx() } -
            measurer.measure(unit, FitType.body.copy(fontSize = 16.sp)).size.width
        val size = (42 downTo 24 step 2).firstOrNull {
            measurer.measure(mass, FitType.metric.copy(fontSize = it.sp), softWrap = false).size.width <= available
        } ?: 24
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .fitClick(press = PressStyle.Text, role = Role.Button, onClick = toggle)
                .semantics {
                    contentDescription = action
                    stateDescription = if (mass.isEmpty()) "还没有体重记录，当前单位$unit" else "$mass $unit"
                },
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (mass.isEmpty()) Label("还没有体重记录", Modifier.weight(1f).alignByBaseline(), color = Muted, size = 13)
            else DisplayNum(mass, Modifier.weight(1f, fill = false).alignByBaseline(), size = size)
            Label(unit, Modifier.alignByBaseline(), size = 16, color = Muted)
            Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(16.dp).alignBy { it.measuredHeight }, tint = Muted)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BodyCards(overview: Obj, jin: Boolean, toggle: () -> Unit) {
    val unit = if (jin) "斤" else "kg"
    val latest = overview.obj("latest")
    val mass = displayMass(latest.str("weight"), jin)
    val fat = overview.obj("bodyFat")
    val girth = overview.obj("girth")
    Glass {
        Line {
            Label("当前体重", Modifier.weight(1f), bold = true)
            if (overview.optBoolean("isLowest")) Label("阶段最低 · PR", size = 12, color = Accent)
        }
        BodyWeightReading(mass, unit, toggle)
        if (mass.isNotEmpty()) {
            val date = latest.measurementDate()
            val difference = displayMass(overview.str("weekDiff"), jin)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                maxItemsInEachRow = if (compactForm()) 1 else 2
            ) {
                Num(if (date.isEmpty()) "最近一次" else "$date · 最近一次", color = Muted, size = 12)
                if (difference.isNotEmpty()) {
                    val sign = if (difference.toDouble() > 0) "+" else ""
                    Num("较上周 $sign$difference $unit", size = 12)
                }
            }
        }
        if (!fat.isNull("value")) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp), thickness = 0.5.dp, color = LineColor)
            val percent = fat.str("value").toBigDecimalOrNull()?.setScale(1, RoundingMode.HALF_UP)
            Line {
                Label("体脂", size = 13, color = Muted)
                Num(if (percent == null) "—" else "${percent.toPlainString()}%", Modifier.weight(1f), size = 17)
                Num(fat.measurementDate(), color = Muted, size = 12)
            }
        }
    }
    Glass {
        Line {
            Label("基础围度", Modifier.weight(1f), bold = true)
            val measured = girth.measurementDate()
            if (measured.isNotEmpty()) Num("$measured 测定", color = Muted, size = 12)
        }
        if (girths.keys.all { girth.isNull(it) }) {
            Label("还没有围度记录，「记录今天的数据」里可以一起量", color = Muted, size = 13)
        } else {
            BodyMetrics(girths.map { (key, name) ->
                val value = if (girth.isNull(key)) null else girth.amount(key, 1)
                BodyMetric(name, value, cm = true)
            }, large = true)
        }
    }
    SeriesCard(overview, mapOf("weight" to "体重", "bodyFat" to "体脂"), jin)
    SeriesCard(overview, girths, false)
}

@Composable
private fun SeriesCard(overview: Obj, fields: Map<String,String>, jin: Boolean) {
    var picked by rememberSaveable { mutableStateOf(fields.keys.first()) }
    val girth = picked in girths
    val series = if (girth) "girthSeries" else "${picked}Series"
    val points = remember(overview, picked) { measuredDays(overview.arr(series).objects(), picked) }
    val unit = when (picked) { "weight" -> if (jin) "斤" else "kg"; "bodyFat" -> "%"; else -> "cm" }
    val values = remember(points, unit) { points.map { it.second * if (unit == "斤") 2f else 1f } }
    val labels = remember(points) { points.map { it.first } }
    fun shown(i: Int): String {
        val value = values[i]
        if (!value.isFinite()) return "—"
        if (girth) return value.toString().removeSuffix(".0")
        return value.toString().toBigDecimal().setScale(if (unit == "kg") 2 else 1, RoundingMode.HALF_UP).toPlainString()
    }
    val range = if (values.size >= 2) "${shown(0)} → ${shown(values.lastIndex)} $unit" else ""
    val selected = fields.keys.indexOf(picked)
    val names = fields.values.toList()
    Glass {
        if (girth) {
            Line {
                Label("围度趋势", Modifier.weight(1f), bold = true)
                Label(range, size = 12, color = Muted)
            }
            if (compactForm()) LifeOptions {
                names.forEachIndexed { i, name -> Chip(name, i == selected) { picked = fields.keys.elementAt(i) } }
            } else Segments(names, selected, Modifier.fillMaxWidth()) { picked = fields.keys.elementAt(it) }
        } else {
            Line {
                Segments(names, selected, contrastSelection = true) { picked = fields.keys.elementAt(it) }
                Spacer(Modifier.weight(1f))
                if (!compactForm()) Num(range, size = 12, color = Muted)
            }
            if (compactForm() && range.isNotEmpty()) Num(range, size = 12, color = Muted)
        }
        if (values.size < 2) {
            Label(if (girth) "这个部位再量一次，就能看到趋势线" else "再记一次${fields[picked]}，就能看到趋势线",
                color = Muted, size = 13)
        } else key(picked) {
            val tips = remember(values, labels, unit) { android.util.LruCache<Int, String>(365) }
            // 图表和按钮右侧都对齐卡片外沿。留出圆钮加 6 dp 间距，滚动时不改变查值坐标。
            val actionSpace = 52.dp + 6.dp - CardInset
            Trend(values, Modifier.fillMaxWidth().padding(top = if (girth) 0.dp else 7.dp, end = actionSpace).height(180.dp),
                color = Ink, labels = labels, unit = unit, lineOnly = true, dottedGrid = !girth, tooltip = { i ->
                tips[i] ?: run {
                    val date = LocalDate.parse(labels[i])
                    "${date.monthValue}/${date.dayOfMonth} · ${shown(i)}".also { tips.put(i, it) }
                }
            })
            Label("同一天${if (girth) "量" else "记"}多次取最小值 · 单指按住看数值 · 双指捏合缩放",
                Modifier.padding(end = actionSpace), color = Muted, size = 12)
        }
    }
}

@Composable
private fun BodyForm(app: FitApp, row: Obj, jin: Boolean, dismiss: () -> Unit, saved: () -> Unit) {
    val id = row.optLong("id")
    val data = remember(row) {
        mutableStateMapOf<String,String>().apply {
            (girths.keys + "bodyFat").forEach { put(it, row.str(it)) }
            put("note", row.str("note"))
        }
    }
    var weight by remember(row) { mutableStateOf(BodyWeightInput(row.str("weight"), jin)) }
    var edited by remember(row) { mutableStateOf(emptySet<String>()) }
    var at by remember(row) { mutableStateOf(row.str("date").toMinute()) }
    var error by remember { mutableStateOf("") }
    Sheet(if (id > 0) "编辑记录" else "记录身体数据", dismiss) {
        DateLine(at) { at = it }
        if (id == 0L) bodyPrefillHint(row.str("prefilled"), data + ("weight" to weight.text), edited)?.let {
            Label(it, color = Muted, size = 13)
        }
        Line {
            Label("体重单位",Modifier.weight(1f),size=13,color=Muted)
            for ((n, u) in listOf("斤" to true, "千克" to false)) Chip(n, weight.jin == u) {
                if (weight.jin != u) {
                    try {
                        weight = weight.switchTo(u)
                        error = ""
                        app.setPref("weightUnit", if (u) "jin" else "kg")
                    } catch (e: IllegalArgumentException) {
                        error = e.message.orEmpty()
                    }
                }
            }
        }
        val fields = mapOf("weight" to ("体重 " + if (weight.jin) "斤" else "kg"), "bodyFat" to "体脂率 %") +
            girths.mapValues { it.value + " cm" }
        fields.entries.chunked(2).forEach { entries ->
            Line {
                entries.forEach { (k, name) ->
                    Column(Modifier.weight(1f)) {
                        Label(name, size = 13, color = Muted)
                        val shown = if (k == "weight") weight.text else data[k].orEmpty()
                        Field(shown, {
                            if (it != shown) {
                                edited = edited + k
                                if (k == "weight") weight = weight.copy(typed = it) else data[k] = it
                                error = ""
                            }
                        }, "未测", numeric = true)
                    }
                }
            }
        }
        Field(data["note"].orEmpty(), { data["note"] = it.take(64) }, "备注（选填）")
        if (error.isNotEmpty()) Label(error, color = Danger)
        SaveAction(app) {
            val payload = try { weight.payload(data, at) } catch (e: IllegalArgumentException) {
                error = e.message.orEmpty()
                return@SaveAction
            }
            if (id > 0) app.put("/body/$id", payload) else app.post("/body", payload)
            saved()
            dismiss()
        }
    }
}

@Composable
private fun ProfileForm(app: FitApp, profile: Obj, dismiss: () -> Unit) {
    var sex by remember { mutableStateOf(profile.str("sex")) }
    var birth by remember { mutableStateOf(profile.str("birthDate")) }
    var height by remember { mutableStateOf(profile.str("heightCm")) }
    var level by remember { mutableStateOf(profile.str("activityLevel")) }
    Sheet("个人档案", dismiss) {
        Line {
            Label("性别", Modifier.weight(1f))
            Chip("男", sex == "male") { sex = "male" }
            Chip("女", sex == "female") { sex = "female" }
        }
        Line {
            Label("出生日期", Modifier.weight(1f))
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Chip(birth.ifBlank { "选择日期" }) {
                val date = birth.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: app.day.minusYears(25)
                android.app.DatePickerDialog(ctx, { _, y, m, d -> birth = LocalDate.of(y, m+1, d).toString() },
                    date.year,date.monthValue-1,date.dayOfMonth).show()
            }
        }
        Field(height, { height = it }, "身高（cm）", numeric = true)
        Label("生活活动量 · 不含专门训练", size = 14, color = Muted)
        activity.forEach { (key,name) ->
            val hint = when (key) {
                "sedentary" -> "办公室、很少走动 ×1.2"
                "light" -> "通勤走路、时常起身 ×1.35"
                else -> "整天站立或搬运 ×1.5"
            }
            Chip("$name  ·  $hint", key == level) { level = key }
        }
        val h = height.toDoubleOrNull()
        SaveAction(app, enabled = sex.isNotBlank() && birth.isNotBlank() && level in activity &&
            h != null && h in 100.0..250.0) {
            app.put("/profile", json("sex" to sex, "birthDate" to birth, "heightCm" to h, "activityLevel" to level))
            dismiss()
        }
    }
}
