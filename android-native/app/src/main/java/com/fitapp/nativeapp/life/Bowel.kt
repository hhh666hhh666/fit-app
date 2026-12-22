package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private val bowelKinds = mapOf("stool" to "大便", "urine" to "小便")
private val bristol = listOf("一颗颗的硬球","结块的香肠状","有裂纹的香肠状","光滑的香肠状","边缘清楚的软团","糊状","水样")
private val colors = listOf("无色透明","浅黄","黄","深黄","琥珀","茶褐","红／粉")

@Composable
internal fun BowelPage(app: FitApp, arg: String) {
    var adding by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Obj?>(null) }
    var ask by rememberSaveable { mutableStateOf(arg == "new") }
    var period by rememberSaveable { mutableIntStateOf(30) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var fresh by remember { mutableStateOf(false) }
    val quick: (String) -> Unit = { kind ->
        if (!adding) {
            adding = true
            ask = false
            app.run {
                try {
                    val row = app.post("/bowel", json("kind" to kind)) as Obj
                    page = 0
                    fresh = true
                    edit = row
                    app.toast("已记一次${bowelKinds[kind]}")
                } finally { adding = false }
            }
        }
    }
    Page(app, "排便记录") {
        Line {
            bowelKinds.forEach { (key, name) ->
                val type = if (key == "stool") 0 else 1
                Column(Modifier.weight(1f).glassFrame(FitRound, MealTints[type])
                    .clickable(enabled = !adding) { quick(key) }.padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(name, size = 18, color = MealInks[type], bold = true)
                    Label("按现在记一次", size = 13, color = MealInks[type])
                }
            }
        }
        Glass {
            val periods = listOf(7, 30, 90)
            @Composable fun PeriodPicker() {
                Segments(periods.map { "$it 天" }, periods.indexOf(period)) { period = periods[it] }
            }
            if (compactForm()) {
                Label("统计", bold = true)
                Row(Modifier.horizontalScroll(rememberScrollState())) { PeriodPicker() }
            } else Line {
                Label("统计", Modifier.weight(1f), bold = true)
                PeriodPicker()
            }
            LoadLife(app, period to app.day, { app.get("/bowel/stats?days=$period") as Obj }) {
                BowelStats(it)
            }
        }
        Glass {
            Label("全部记录", bold = true)
            LoadLife(app, page, { (app.get("/bowel?limit=31&offset=${page*30}") as Arr).objects() }) { rows ->
                if (rows.isEmpty()) Label(if(page==0)"还没有记录，点上面的按钮记第一次。" else "本页没有记录", color = Muted)
                rows.take(30).forEach { item ->
                    HorizontalDivider(color = LineColor)
                    val detail = listOfNotNull(
                        bristol.getOrNull(item.optInt("bristol")-1),
                        colors.getOrNull(item.optInt("color")-1),
                        item.str("note").takeIf { it.isNotBlank() }
                    )
                    Column(Modifier.fillMaxWidth().clickable { fresh = false; edit = item }.padding(vertical = 8.dp)) {
                        Line {
                            Label(bowelKinds[item.str("kind")].orEmpty(), Modifier.weight(1f), bold = true)
                            Label(item.str("occurredAt").replace('T',' ').take(16), size = 14, color = Muted)
                        }
                        if (detail.isNotEmpty()) Label(detail.joinToString(" · "), color = Muted, size = 14)
                    }
                }
                Pages(page, rows.size > 30) { page = it }
            }
        }
    }
    if (ask) Sheet("按现在记一次", { ask = false }) {
        bowelKinds.forEach { (k, v) -> Action(v,Modifier.fillMaxWidth()) { quick(k) } }
    }
    edit?.let { BowelEditor(app,it,fresh) { edit = null } }
}

@Composable
private fun BowelStats(s: Obj) {
    val days = s.arr("days").objects()
    Line {
        bowelKinds.forEach { (key, name) ->
            val info = s.obj(key)
            Column(Modifier.weight(1f)) {
                Label(name, color = if (key == "stool") MealInks[0] else MealInks[1])
                Num("${info.optInt("count")} 次")
                val hours = info.optDouble("avgIntervalHours")
                val interval = when {
                    !hours.isFinite() -> "—"
                    hours < 1 -> "${(hours * 60).roundToInt()} 分钟"
                    hours < 48 -> "${info.str("avgIntervalHours")} 小时"
                    else -> "${(hours / 2.4).roundToInt() / 10.0} 天"
                }
                Label("平均每天 ${info.optDouble("perDay", 0.0).toBigDecimal().stripTrailingZeros().toPlainString()} · 间隔 $interval",
                    color = Muted, size = 12)
            }
        }
    }
    Label("每天几次", bold = true)
    Stacked(days.map { it.optInt("stool") to it.optInt("urine") })
    Line {
        Label(s.str("from").takeLast(5), Modifier.weight(1f), color = Muted, size = 12)
        Label(s.str("to").takeLast(5), color = Muted, size = 12)
    }
    Label("一天里的钟点", bold = true)
    Stacked((0..23).map { h -> s.obj("stool").arr("hours").optInt(h) to s.obj("urine").arr("hours").optInt(h) })
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("0 时","6 时","12 时","18 时","23 时").forEach { Label(it, size = 12,color = Muted) }
    }
    listOf("bristol" to bristol, "color" to colors).forEach { (key, items) ->
        Label(if (key == "bristol") "大便形态" else "小便颜色",bold = true)
        val n = s.arr(key)
        val max = (0..6).maxOf { n.optInt(it) }
        if(max==0) {
            Label(if(key=="color") "还没填过颜色" else "还没填过形态",color=Muted)
            return@forEach
        }
        items.forEachIndexed { i, name ->
            Line {
                if(key=="color") UrineSwatch(i)
                Label("${i+1}  $name", Modifier.weight(1.3f), size = 13)
                Box(Modifier.weight(1f).height(6.dp).background(LineColor)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(n.optInt(i)/max.toFloat())
                        .background(if (key=="bristol") MealInks[0] else MealInks[1]))
                }
                Num(n.optInt(i).toString(),size = 14)
            }
        }
    }
}

@Composable
private fun Stacked(data: List<Pair<Int,Int>>) {
    val max = (data.maxOfOrNull { it.first + it.second } ?: 0).coerceAtLeast(1)
    val stoolColor = MealInks[0]
    val urineColor = MealInks[1]
    Canvas(Modifier.fillMaxWidth().height(85.dp).semantics {
        contentDescription = data.joinToString("，") { "大便${it.first}次 小便${it.second}次" }
    }) {
        drawLine(LineColor, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        val dx = size.width / data.size.coerceAtLeast(1)
        data.forEachIndexed { i, (a,b) ->
            val h = size.height / max
            val left = dx*(i+0.12f)
            drawRect(stoolColor,Offset(left,size.height - a*h), Size(dx*.76f,a*h))
            drawRect(urineColor,Offset(left,size.height - (a+b)*h), Size(dx*.76f,b*h))
        }
    }
}

@Composable
private fun UrineSwatch(index:Int) {
    Box(Modifier.size(19.dp).background(UrineSwatches[index],CircleShape).border(1.dp,LineColor,CircleShape))
}

@Composable
private fun BowelEditor(app: FitApp, row: Obj, fresh: Boolean, done: () -> Unit) {
    var at by remember { mutableStateOf(row.str("occurredAt").toMinute()) }
    val kind = row.getString("kind")
    val stool = kind == "stool"
    val field = if (stool) "bristol" else "color"
    var n by remember { mutableIntStateOf(row.optInt(field)) }
    var note by remember { mutableStateOf(row.str("note")) }
    var delete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val path = "/bowel/${row.getLong("id")}"
    Sheet((if (fresh) "已记录" else "编辑") + bowelKinds[kind], done) {
        DateLine(at) { at = it }
        Label(if (stool) "布里斯托形态 · 选填" else "小便颜色 · 选填",color = Muted)
        (if (stool) bristol else colors).forEachIndexed { i, desc ->
            Line(Modifier.fillMaxWidth().clickable { n=if(n==i+1)0 else i+1 }) {
                if(!stool) UrineSwatch(i)
                Label("${i+1}  $desc",Modifier.weight(1f),color=if(n==i+1) Deep else Ink,bold=n==i+1)
                RadioButton(n==i+1,onClick=null)
            }
        }
        Field(note, { note = it.take(200) }, "备注（选填）", singleLine = false)
        SaveAction(app,enabled=!busy) {
            if(at.isAfter(LocalDateTime.now())) { app.toast("时刻不能选未来"); return@SaveAction }
            busy=true
            try {
                app.put(path, json("occurredAt" to at.format(minuteFormat),"kind" to kind,
                    field to n.takeIf { it > 0 }, "note" to note.trim().ifBlank { null }))
                done()
            } finally { busy=false }
        }
        if(!busy) Chip("删除这条记录") { delete = true }
    }
    if (delete) Confirm("移到回收站？", "30 天内可以恢复。", { delete = false }, "移到回收站", true) {
        delete = false
        busy=true
        app.run { try { app.delete(path); done() } finally { busy=false } }
    }
}
