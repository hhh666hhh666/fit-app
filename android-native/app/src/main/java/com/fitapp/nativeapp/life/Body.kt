package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*
import java.math.BigDecimal
import java.math.RoundingMode

private val girths = linkedMapOf("chest" to "胸围", "waist" to "腰围", "hip" to "臀围", "arm" to "臂围")
private val activity = mapOf("sedentary" to "久坐", "light" to "经常走动", "active" to "体力工作")

internal fun displayMass(kg: String, jin: Boolean): String {
    val n = kg.toBigDecimalOrNull() ?: return ""
    return (if (jin) n * BigDecimal(2) else n)
        .setScale(if (jin) 1 else 2, RoundingMode.HALF_UP).toPlainString()
}

internal fun measurement(data: Map<String, String>, jin: Boolean, at: LocalDateTime): Obj {
    val payload = json("measuredAt" to at.format(minuteFormat), "note" to data["note"].orEmpty().trim())
    val fields = girths + mapOf("weight" to "体重", "bodyFat" to "体脂率")
    var any = false
    fields.forEach { (key, label) ->
        val text = data[key].orEmpty().trim()
        if (text.isEmpty()) return@forEach
        var n = text.toBigDecimalOrNull()
        require(n != null && text.matches(Regex("""\d+(\.\d+)?"""))) { "请检查${label}数值" }
        when (key) {
            "weight" -> {
                require(n.scale() <= (if (jin) 1 else 2)) { "斤最多一位小数，千克最多两位" }
                if (jin) n = n.divide(BigDecimal(2))
                require(n.toDouble() in 20.0..400.0) { "体重应在 20–400 kg 之间" }
            }
            "bodyFat" -> require(n.scale() <= 1 && n.toDouble() in 3.0..75.0) { "体脂率 3–75，最多一位小数" }
            else -> require(n.toDouble() in 10.0..250.0) { "$label 应在 10–250 cm 之间" }
        }
        payload.put(key, n)
        any = true
    }
    require(any) { "至少填写一项测量值" }
    return payload
}

@Composable
internal fun BodyPage(app: FitApp, arg: String) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var selecting by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var new by rememberSaveable { mutableStateOf(arg == "new") }
    var editor by remember { mutableStateOf<Obj?>(null) }
    var profile by remember { mutableStateOf<Obj?>(null) }
    var energy by remember { mutableStateOf<Obj?>(null) }
    val jin = app.pref("weightUnit", "jin") == "jin"
    val unit = if (jin) "斤" else "kg"
    Page(app, "身体档案", actions = {
        Chip(if (selecting) "取消" else "管理") {
            selected = emptySet()
            selecting = !selecting
        }
    }) {
        LoadLife(app, "profile", { app.get("/profile") as Obj }) { person ->
            Glass {
                Line {
                    Label("个人档案", Modifier.weight(1f), bold = true)
                    Chip(if (person.optBoolean("complete")) "编辑" else "去填写") { profile = person }
                }
                if (person.optBoolean("complete")) {
                    val sex = if (person.str("sex") == "female") "女" else "男"
                    Label("$sex · ${person.str("age")} 岁 · ${person.str("heightCm")} cm · ${activity[person.str("activityLevel")].orEmpty()}")
                    val info = person.obj("energy")
                    if (info.optBoolean("complete")) {
                        Line {
                            Num("${info.str("totalKcal")} 大卡", Modifier.weight(1f))
                            Chip("今日消耗怎么算") { energy = info }
                        }
                    } else Label("记录体重后可估算每日消耗", color = Muted)
                } else Label("填写性别、生日、身高和活动量，就能算出每天消耗。", color = Muted)
            }
        }
        LoadLife(app, "body", { app.get("/body") as Obj }) { overview ->
            BodyCards(overview, jin) { app.setPref("weightUnit", if (jin) "kg" else "jin") }
            Action("＋  记录今天的数据", Modifier.fillMaxWidth()) { new = true }
            if (new) {
                LaunchedEffect(app.userId) {
                    val last = runCatching { (app.get("/body/records?limit=20&offset=0") as Arr)
                        .objects().firstOrNull { !it.isNull("weight") } }.getOrNull()
                    editor = last?.apply { remove("id"); remove("date"); remove("note") } ?: json("weight" to overview.obj("latest").str("weight"))
                    new = false
                }
            }
        }
        Glass {
            Line {
                Label("全部记录", Modifier.weight(1f), bold = true)
                if (selected.isNotEmpty()) Chip("删除 ${selected.size} 项") { delete = true }
            }
            LoadLife(app, page, {
                (app.get("/body/records?limit=21&offset=${page * 20}") as Arr).objects()
            }) { rows ->
                if (rows.isEmpty()) Label("还没有记录", color = Muted)
                rows.take(20).forEach { row ->
                    val id = row.getLong("id")
                    val fields = girths.mapNotNull { (k, l) ->
                        row.str(k).takeIf { it.isNotEmpty() }?.let { "$l $it" }
                    }
                    val weight = displayMass(row.str("weight"), jin)
                    val diff = displayMass(row.str("diff"), jin)
                    HorizontalDivider(color = LineColor)
                    @OptIn(ExperimentalFoundationApi::class)
                    Column(Modifier.fillMaxWidth().combinedClickable(onLongClick = {
                        selecting = true
                        selected = selected + id
                    }, onClick = {
                        if (selecting) selected = if (id in selected) selected - id else selected + id
                        else editor = row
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
                Pages(page, rows.size > 20) { page = it }
            }
        }
    }
    profile?.let { ProfileForm(app, it) { profile = null } }
    energy?.let { e ->
        Sheet("今日消耗怎么算的", { energy = null }) {
            Label("体重 ${e.str("weightKg")} kg · ${e.str("weightAt").replace("T", " ").take(16)}", color = Muted)
            Label("基础代谢 ${e.str("bmr")} × 活动系数 ${e.str("activityFactor")} = ${e.str("baseKcal")} 大卡")
            Label("日常活动不含专门训练。另加今天手填训练消耗 ${e.str("trainingKcal", "0")} 大卡。")
            Num("合计 ${e.str("totalKcal")} 大卡")
        }
    }
    editor?.let { row -> BodyForm(app, row, jin, { editor = null }) { page = 0 } }
    if (delete) Confirm("删除 ${selected.size} 条测量记录？", "移入回收站，30 天内可恢复。", { delete = false }) {
        delete = false
        val ids = selected.toList()
        app.run {
            app.post("/body/batch-delete", json("ids" to ids))
            page = 0
            selected = emptySet()
            selecting = false
        }
    }
}

@Composable
private fun BodyCards(overview: Obj, jin: Boolean, toggle: () -> Unit) {
    val unit = if (jin) "斤" else "kg"
    val latest = overview.obj("latest")
    Glass {
        Line {
            Label("当前体重", Modifier.weight(1f), bold = true)
            Chip("切换至" + if (jin) "千克" else "斤") { toggle() }
        }
        Line {
            Column(Modifier.weight(1f)) {
                Num("${displayMass(latest.str("weight"), jin).ifBlank { "–" }} $unit", size = 29)
                Label(latest.str("date").take(10).ifBlank { "暂无记录" }, color = Muted, size = 12)
            }
            Column {
                Num("${overview.obj("bodyFat").str("value", "–")}%")
                Label("体脂率", color = Muted, size = 12)
            }
        }
        if (!overview.isNull("weekDiff")) Label("较上周 ${displayMass(overview.str("weekDiff"), jin)} $unit", color = Muted)
        if (overview.optBoolean("isLowest")) Label("历史最低", color = Accent)
    }
    Glass {
        Label("基础围度 · cm", bold = true)
        Line {
            girths.forEach { (key,name) ->
                Column(Modifier.weight(1f)) {
                    Label(name, color = Muted)
                    Num(overview.obj("girth").str(key,"–"), size = 18)
                }
            }
        }
    }
    SeriesCard(overview, "身体趋势", mapOf("weight" to "体重", "bodyFat" to "体脂率"), jin)
    SeriesCard(overview, "围度趋势", girths, false)
}

@Composable
private fun SeriesCard(overview: Obj, title: String, fields: Map<String,String>, jin: Boolean) {
    var picked by rememberSaveable { mutableStateOf(fields.keys.first()) }
    Glass {
        Label(title, bold = true)
        LifeOptions {
            fields.forEach { (key, label) -> Chip(label, key == picked) { picked = key } }
        }
        val series = if (picked in girths) "girthSeries" else "${picked}Series"
        val points = overview.arr(series).objects().filter { !it.isNull(picked) }.sortedBy { it.str("date") }
        if (points.size < 2) Label("至少记录两天后显示趋势", color = Muted)
        else {
            Trend(points.map { it.getDouble(picked).toFloat() * if (jin && picked == "weight") 2f else 1f },
                Modifier.fillMaxWidth().height(180.dp), labels = points.map { it.str("date") })
            Label("每日取最低值", color = Muted, size = 12)
        }
    }
}


@Composable
private fun BodyForm(app: FitApp, row: Obj, jin: Boolean, dismiss: () -> Unit, saved: () -> Unit) {
    val id = row.optLong("id")
    val data = remember(row) {
        mutableStateMapOf<String,String>().apply {
            (girths.keys + "bodyFat").forEach { put(it, row.str(it)) }
            put("weight", displayMass(row.str("weight"), jin))
            put("note", row.str("note"))
        }
    }
    var at by remember { mutableStateOf(row.str("date").toMinute()) }
    var error by remember { mutableStateOf("") }
    Sheet(if (id > 0) "编辑记录" else "记录身体数据", dismiss) {
        DateLine(at) { at = it }
        if (id == 0L && data["weight"].orEmpty().isNotBlank()) {
            Label("已预填上次测量，没量的项目请清空", color = Muted, size = 13)
        }
        val fields = mapOf("weight" to ("体重 " + if (jin) "斤" else "kg"), "bodyFat" to "体脂率 %") +
            girths.mapValues { it.value + " cm" }
        fields.entries.chunked(2).forEach { entries ->
            Line {
                entries.forEach { (k, name) ->
                    Column(Modifier.weight(1f)) {
                        Label(name, size = 13, color = Muted)
                        Field(data[k].orEmpty(), { data[k] = it }, "未测", numeric = true)
                    }
                }
            }
        }
        Field(data["note"].orEmpty(), { data["note"] = it.take(64) }, "备注（选填）")
        if (error.isNotEmpty()) Label(error, color = Danger)
        SaveAction(app) {
            val payload = try { measurement(data, jin, at) } catch (e: IllegalArgumentException) {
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
