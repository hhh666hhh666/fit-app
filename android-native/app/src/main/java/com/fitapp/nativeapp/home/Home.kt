package com.fitapp.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt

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
            // 约束已扣除系统栏和底栏。宽裕的概览先按常规留白排版；长标题、进行中的计数等
            // 若挤到训练摘要的前两行，只在本次布局收紧一次，避免反复改变卡片高度。
            var crowded by remember(constraints, LocalDensity.current.fontScale, overview, day, latest?.optLong("id"), detail?.arr("blocks")?.length()) {
                mutableStateOf(false)
            }
            val roomyOverview = overview && !tight && !compactForm() && !crowded
            val gap = when { !overview -> 14.dp; roomyOverview -> 10.dp; else -> 6.dp }
            // 训练摘要收紧时只调整卡片间距，保持星期和日期的位置稳定。
            val top = when { !overview -> 20.dp; tight -> 6.dp; else -> 12.dp }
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
                    TodayDiet(app,day,diet,padding,tight,classic = roomyClassic, roomyOverview = roomyOverview)
                    if(overview) Overview(app,day,stats,week,body, roomyOverview = roomyOverview)
                    state.Feedback()
                }
                when {
                    records?.isEmpty()==true -> Glass {
                        Label("上次训练",bold=true)
                        Label("还没有训练记录。点底栏中间的按钮，从今天开始。",color=Muted)
                    }
                    latest!=null && detail!=null -> {
                        val measuredTop = before
                        val room=with(LocalDensity.current) {
                            height-measuredTop-after-(if(overview)2 else 3)*gap.roundToPx()-2*padding.roundToPx()
                        }
                        LastSession(latest,detail,room,overview,tight,padding,
                            onCrowded = if (roomyOverview && measuredTop > 0 && state.loading.isEmpty()) {
                                // 各卡片读完后再决定是否收紧。同一条记录刷新不应切回宽松布局。
                                { if (before == measuredTop) crowded = true }
                            } else null)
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
        Label("日记", Modifier.fitClick(PressStyle.Scale) { app.go("diary") }
            .glassShadow(CircleShape, floating = false).clip(CircleShape)
            .background(Frost).border(.5.dp, FrostEdge.copy(alpha = .55f), CircleShape)
            .padding(horizontal = 15.dp, vertical = 10.dp), 14, Ink, true)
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
                HomeMetric(count, Modifier.alignByBaseline(), size = if (small) 20 else 27)
                Label("次", Modifier.alignByBaseline(), size = 13, color = Muted)
            }
        }
    }
}

@Composable
internal fun LastSession(
    last:Obj,detail:Obj,available:Int,overview:Boolean,tight:Boolean,padding:androidx.compose.ui.unit.Dp,
    onCrowded: (() -> Unit)? = null
) {
    val rows=remember(detail) { detail.arr("blocks").objects().map(::lastMovement) }
    var expanded by remember(last.optLong("id")) { mutableStateOf(false) }
    var collapsible by remember { mutableStateOf(false) }
    val change=if(collapsible) Modifier.fitClick(PressStyle.Card, onClickLabel=if(expanded)"收起" else "展开全部动作") {
        expanded=!expanded
    } else Modifier
    val date=last.str("createdAt").toMinute().toLocalDate()
    val target = if (expanded) 1f else 0f
    val progress = key(last.optLong("id")) {
        if (LocalMotionEnabled.current) animateFloatAsState(target,
            tween(if (expanded) FitMotion.Tab else FitMotion.State, easing = TabEase), label = "展开训练摘要")
        else rememberUpdatedState(target)
    }
    // 旧端的 72rpx 渐隐带从动作区底部起算，跨行时沿用同一条渐变。
    val fadeHeight = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() * 72f / 750f }
    val fadeEnds = remember(rows.size) { List(rows.size) { mutableIntStateOf(0) } }
    Layout(modifier=Modifier.fillMaxWidth().then(change).glassFrame()
        .padding(horizontal=if (overview) 18.dp else 20.dp, vertical=padding),
        content={
            Line(Modifier.fillMaxWidth().padding(top = if (overview) 0.dp else 2.dp, bottom = if (overview) 5.dp else 6.dp)) {
                Label("上次训练 · ${last.str("title")}",Modifier.weight(1f),16,bold=true)
                Num(date.calendarLabel(),size=12,color=Muted)
            }
            Num(sessionFooter(last),Modifier.padding(top=6.dp),13,Muted)
            for((index,row) in rows.withIndex()) {
                Column(Modifier.fillMaxWidth().movementFade(fadeEnds[index], fadeHeight, progress)) {
                    if(index>0) HorizontalDivider(color=LineColor)
                    Line(Modifier.padding(vertical=if(tight)4.dp else if(overview)6.dp else 10.25.dp)) {
                        Row(Modifier.weight(1f), verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Label(row.name,Modifier.weight(1f, fill=false),15)
                            if(overview && row.pr) Label("PR",Modifier.semantics { contentDescription="本次刷新个人纪录" }
                                .background(MealTints[1],CircleShape).padding(horizontal=6.dp,vertical=1.dp),11,HomeRecordInk,true)
                        }
                        Num(row.value,size=15)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(22.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.KeyboardArrowDown, if (expanded) "收起" else "展开",
                    Modifier.size(18.dp).graphicsLayer { rotationZ = progress.value * 180f }, tint = Muted)
            }
        }
    ) { elements,constraints ->
        val parts=elements.map { it.measure(constraints.copy(minWidth=0,minHeight=0)) }
        val title=parts[0]
        val foot=parts[1]
        val arrow=parts.last()
        val moves=parts.subList(2,parts.lastIndex)
        val movementRoom = available - title.height - foot.height
        if (!expanded && onCrowded != null && moves.take(2).sumOf { it.height } > movementRoom) {
            onCrowded()
        }
        val cut=rowsThatFit(movementRoom,moves.map { it.height })
        val more=cut<moves.size
        if(collapsible!=more) collapsible=more
        // Reserve space only for the visible portion. Keep the footer and grip attached to its bottom
        // even during a reversal. A data refresh or a change in available room never replays the reveal.
        val folded = title.height + moves.take(cut).sumOf { it.height }
        val full = title.height + moves.sumOf { it.height }
        val bottom = if (more) folded + ((full + arrow.height - folded) * progress.value).roundToInt() else full
        val visibleEnd = if (more) maxOf(folded, bottom - arrow.height) else full
        layout(constraints.maxWidth, bottom + foot.height) {
            title.placeRelative(0,0)
            var y=title.height
            for ((index, move) in moves.withIndex()) {
                val visible = visibleEnd - y
                if (visible <= 0) break
                fadeEnds[index].intValue = if (more && progress.value < 1f && visible - move.height < fadeHeight) visible else 0
                if (move.height <= visible) move.placeRelative(0, y)
                else move.placeRelativeWithLayer(0, y) {
                    clip = true
                    shape = VisibleMovement(visible)
                }
                y += move.height
            }
            if (more) arrow.placeRelative(0, bottom - arrow.height)
            foot.placeRelative(0, bottom)
        }
    }
}
