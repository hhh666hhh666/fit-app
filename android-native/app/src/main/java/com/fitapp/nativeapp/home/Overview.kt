package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable
internal fun Overview(
    app:FitApp,
    day:LocalDate,
    stats:Obj?,
    weeks:Map<String,List<Obj>>?,
    body:Obj?,
    roomyOverview: Boolean = false
) {
    var open by remember { mutableStateOf(false) }
    val days=remember(day) { weekDates(day) }
    val jin=app.pref("weightUnit","jin")=="jin"
    val latest=body?.optJSONObject("latest")
    val trend=remember(body,day) { overviewMass(day,body?.arr("weightSeries")?.objects().orEmpty()) }
    val weekCount=stats.countLabel("weekCount")
    val monthCount=stats.countLabel("count")
    val metricPadding = if (roomyOverview) 4.dp else 0.dp
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight().fitClick(PressStyle.Card) { open=true }.glassFrame()
            .padding(horizontal=12.dp,vertical=10.dp),Arrangement.SpaceBetween) {
            TileTitle("本周训练","本月 $monthCount 次")
            Metric(weekCount,"次",metricPadding)
            Row(Modifier.fillMaxWidth().padding(top=6.dp),Arrangement.SpaceBetween) {
                days.forEachIndexed { i,date ->
                    val active=!weeks?.get(date.toString()).isNullOrEmpty()
                    val hint=when {
                        weeks==null -> "未读取"
                        active -> "有训练"
                        else -> "无训练"
                    }
                    Column(Modifier.semantics { contentDescription="$date $hint" },
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        val border=if(day==date) Modifier.border(1.dp,Accent,CircleShape) else Modifier
                        val dot = when {
                            active -> Accent
                            weeks == null -> LineColor
                            else -> LineColor.copy(alpha = .18f)
                        }
                        Box(Modifier.size(14.dp).then(border).padding(3.dp).background(dot, CircleShape))
                        Label(WEEKDAYS[i].toString(),size=11,color=Muted)
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().fitClick(PressStyle.Card) {
            app.go("body",arg=if(body!=null && latest==null)"new" else "")
        }.glassFrame().padding(horizontal=12.dp,vertical=10.dp),Arrangement.SpaceBetween) {
            TileTitle("最新体重",if(trend.points.size>1)"近 14 天" else "")
            when {
                body==null -> Label("查看身体档案",size=12,color=Muted)
                latest==null -> Label("＋ 记录体重",Modifier.padding(vertical=14.dp),15,Deep,true)
                else -> {
                    Metric(displayMass(latest.str("weight"),jin),if(jin)"斤" else "kg",metricPadding)
                    if(trend.points.size>1) Sparkline(trend.points)
                    Label(trend.caption(jin,latest.str("date")),size=11,color=Muted)
                }
            }
        }
    }
    if (open) Sheet("本周训练日历", { open = false }, compactClose = true, slideClose = true, header = {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label("本周训练日历", size = 20, bold = true)
            Label("本周 $weekCount 次 · 本月 $monthCount 次", size = 13, color = Muted)
        }
    }) {
        if (weeks == null) {
            Label("尚未读取训练明细", color = Muted)
            Chip("重新读取") { app.refresh() }
        } else Column(Modifier.padding(top = 14.dp)) {
            days.forEachIndexed { i, date ->
                val sessions = weeks[date.toString()].orEmpty()
                val today = date == day
                val whenText = if (today) "今天" else "周${WEEKDAYS[i]}"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label(date.toString().drop(5).replace('-', '/') + " $whenText",
                        Modifier.alignByBaseline(), 14, bold = today, color = if (today) Deep else Ink)
                    // The date shares the first session's baseline even on a multi-session day.
                    Column(Modifier.weight(1f).alignByBaseline()) {
                        if (sessions.isEmpty()) Label(if (date > day) "—" else "无训练记录",
                            Modifier.padding(vertical = 11.dp), 14, Muted)
                        for (item in sessions) {
                            Line(Modifier.fillMaxWidth().fitClick {
                                open = false
                                app.go("detail", item.getLong("id"))
                            }.padding(vertical = 11.dp)) {
                                Label("${item.str("createdAt").drop(11).take(5)} · ${item.str("title")}",
                                    Modifier.weight(1f), 14, bold = true)
                                FitIcon(Glyph.ChevronRight, Ink, Modifier.size(16.dp))
                            }
                        }
                    }
                }
                if (i != days.lastIndex) HorizontalDivider(thickness = .5.dp, color = LineColor)
            }
        }
    }
}

@Composable
private fun Metric(value:String,unit:String,verticalPadding:androidx.compose.ui.unit.Dp) {
    Row(Modifier.padding(vertical = verticalPadding),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        HomeMetric(value,Modifier.alignByBaseline(),24)
        Label(unit,Modifier.alignByBaseline(),13,Muted)
    }
}

@Composable
private fun TileTitle(title:String,detail:String) {
    if (compactForm()) {
        Column {
            Label(title, size=13, bold=true)
            if (detail.isNotEmpty()) Label(detail, size=11, color=Muted)
        }
    } else Row(Modifier.fillMaxWidth(),Arrangement.SpaceBetween,Alignment.CenterVertically) {
        Label(title,size=13,bold=true)
        Label(detail,size=11,color=Muted)
    }
}

@Composable
private fun Sparkline(points:List<WeighIn>) {
    val pigment=MealInks[2]
    val low=points.minOf { it.kg }
    val range=points.maxOf { it.kg }-low
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val line=Path()
        fun x(p:WeighIn)=p.offset*size.width/13f
        points.forEachIndexed { index,p ->
            val y=if(range==0.0) size.height/2 else
                (23-20*(p.kg-low)/range).toFloat()*size.height/26
            if(index==0) line.moveTo(x(p),y) else line.lineTo(x(p),y)
        }
        drawPath(line,pigment,style=Stroke(2.dp.toPx()))
        line.lineTo(x(points.last()),size.height)
        line.lineTo(x(points.first()),size.height)
        line.close()
        drawPath(line,Brush.verticalGradient(listOf(pigment.copy(.24f),pigment.copy(0f))))
    }
}
