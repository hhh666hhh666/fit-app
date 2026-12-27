package com.fitapp.nativeapp

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import java.time.LocalDate

@Composable
fun Home(app:FitApp) {
    val state=dashboard(app)
    val day=app.day
    val overview=app.pref("homeStyle","overview")!="classic"
    val days=state.read(app,"schedule") { (app.get("/schedule") as Arr).objects() }
    val plans=state.read(app,"plans") { (app.get("/plans") as Arr).objects() }
    val diet=state.read(app,"diet") { app.get("/diet?date=$day") as Obj }
    val stats=state.read(app,"stats") { app.get("/workouts/month-summary") as Obj }
    val limit=if(overview) 20 else 1
    val records=state.read(app,"recent:$limit") {
        (app.get("/workouts?limit=$limit&offset=0") as Arr).objects()
    }
    val latest=records?.firstOrNull()
    val detail=latest?.let { row ->
        val id=row.getLong("id")
        state.read(app,"workout:$id") { app.get("/workouts/$id") as Obj }
    }
    val body=if(overview) state.read(app,"body") { app.get("/body") as Obj } else null
    val week=if(overview && records!=null) key(records) {
        state.read(app,"week") {
            weekLog(day,records,limit) { offset ->
                (app.get("/workouts?limit=$limit&offset=$offset") as Arr).objects()
            }
        }
    } else null

    Refreshable(app) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tight=overview && (maxHeight<675.dp || maxWidth<360.dp)
            val roomyClassic = !overview && maxHeight >= 675.dp && maxWidth >= 360.dp
            val gap=if (overview) 6.dp else 14.dp
            val top=if (overview) 1.dp else 20.dp
            val padding=when { tight -> 8.dp; overview -> 12.dp; else -> 16.dp }
            val height=constraints.maxHeight
            var before by remember { mutableIntStateOf(0) }
            var after by remember(overview) { mutableIntStateOf(0) }
            Column(Modifier.fillMaxSize().tabScroll(rememberScrollState())
                .padding(horizontal=20.dp),Arrangement.spacedBy(gap)) {
                Column(Modifier.fillMaxWidth().onSizeChanged { before=it.height }.padding(top=top),
                    Arrangement.spacedBy(gap)) {
                    Header(app,day,todayPlan(day,days,plans))
                    CountBar(app)
                    TodayDiet(app,day,diet,padding,tight,classic = roomyClassic)
                    if(overview) Overview(app,day,stats,week,body)
                    state.Feedback()
                }
                when {
                    records?.isEmpty()==true -> Glass {
                        Label("上次训练",bold=true)
                        Label("还没有训练记录。点底栏中间的按钮，从今天开始。",color=Muted)
                    }
                    latest!=null && detail!=null -> {
                        val room=with(LocalDensity.current) {
                            height-before-after-(if(overview)2 else 3)*gap.roundToPx()-2*padding.roundToPx()
                        }
                        LastSession(latest,detail,room,overview,tight,padding)
                    }
                }
                if(!overview) ClassicCounts(stats,Modifier.onSizeChanged { after=it.height })
            }
        }
    }
}

@Composable
private fun Header(app:FitApp,day:LocalDate,hint:String) {
    Row(Modifier.fillMaxWidth().padding(start=4.dp,end=4.dp,top=6.dp,bottom=2.dp),
        verticalAlignment=Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Label(hint,size=14,color=Muted)
            DisplayNum(day.calendarLabel(),size=30)
        }
        Label("日记",Modifier.glassFrame(CircleShape).clickable { app.go("diary") }
            .padding(horizontal=15.dp,vertical=8.dp),14,Ink,true)
    }
}

@Composable
private fun ClassicCounts(stats:Obj?,modifier:Modifier) {
    val compact = compactForm()
    Row(modifier.fillMaxWidth(),Arrangement.spacedBy(10.dp)) {
        for((label,key) in listOf("本周" to "weekCount","本月" to "count")) {
            val count = stats.countLabel(key)
            val small = compact || count.length > 3
            Row(Modifier.weight(1f).glassFrame().padding(horizontal = if (small) 8.dp else 17.dp, vertical = 17.dp),
                Arrangement.spacedBy(if (small) 4.dp else 6.dp)) {
                Label(label, Modifier.alignByBaseline(), size = 13, color = Muted)
                DisplayNum(count, Modifier.alignByBaseline(), size = if (small) 20 else 27)
                Label("次", Modifier.alignByBaseline(), size = 13, color = Muted)
            }
        }
    }
}

@Composable
internal fun LastSession(
    last:Obj,detail:Obj,available:Int,overview:Boolean,tight:Boolean,padding:androidx.compose.ui.unit.Dp
) {
    val rows=remember(detail) { detail.arr("blocks").objects().map(::lastMovement) }
    var expanded by remember(last.optLong("id")) { mutableStateOf(false) }
    var collapsible by remember { mutableStateOf(false) }
    val change=if(collapsible) Modifier.clickable(onClickLabel=if(expanded)"收起" else "展开全部动作") {
        expanded=!expanded
    } else Modifier
    val date=last.str("createdAt").toMinute().toLocalDate()
    Layout(modifier=Modifier.fillMaxWidth().glassFrame().then(change).animateContentSize()
        .padding(horizontal=if (overview) 18.dp else 20.dp, vertical=padding),
        content={
            Line(Modifier.fillMaxWidth().padding(top = if (overview) 0.dp else 2.dp, bottom = if (overview) 5.dp else 6.dp)) {
                Label("上次训练 · ${last.str("title")}",Modifier.weight(1f),16,bold=true)
                Num(date.calendarLabel(),size=12,color=Muted)
            }
            Num(sessionFooter(last),Modifier.padding(top=6.dp),13,Muted)
            for((index,row) in rows.withIndex()) {
                Column(Modifier.fillMaxWidth()) {
                    if(index>0) HorizontalDivider(color=LineColor)
                    Line(Modifier.padding(vertical=if(tight)4.dp else if(overview)6.dp else 10.25.dp)) {
                        Row(Modifier.weight(1f), verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Label(row.name,Modifier.weight(1f, fill=false),15)
                            if(overview && row.pr) Label("PR",Modifier.semantics { contentDescription="本次刷新个人纪录" }
                            .background(Sun.copy(.14f),CircleShape).padding(horizontal=6.dp,vertical=1.dp),11,Sun,true)
                        }
                        Num(row.value,size=15)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(22.dp).then(
                if(expanded)Modifier else Modifier.background(Brush.verticalGradient(
                    listOf(Sky.copy(0f),Sky.copy(.95f))))),contentAlignment=Alignment.Center) {
                Icon(if(expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    if(expanded)"收起" else "展开",Modifier.size(18.dp),tint=Muted)
            }
        }
    ) { elements,constraints ->
        val parts=elements.map { it.measure(constraints.copy(minWidth=0,minHeight=0)) }
        val title=parts[0]
        val foot=parts[1]
        val arrow=parts.last()
        val moves=parts.subList(2,parts.lastIndex)
        val cut=rowsThatFit(available-title.height-foot.height,moves.map { it.height })
        val more=cut<moves.size
        if(collapsible!=more) collapsible=more
        val shown=if(expanded) moves else moves.take(cut)
        val extra=if(more && expanded) arrow.height else 0
        val height=title.height+shown.sumOf { it.height }+foot.height+extra
        layout(constraints.maxWidth,height) {
            title.placeRelative(0,0)
            var y=title.height
            shown.forEach { it.placeRelative(0,y); y+=it.height }
            if(more) arrow.placeRelative(0,y+extra-arrow.height)
            foot.placeRelative(0,y+extra)
        }
    }
}
