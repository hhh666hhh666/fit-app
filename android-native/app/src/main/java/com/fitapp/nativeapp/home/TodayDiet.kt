package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

@Composable
internal fun TodayDiet(app:FitApp,day:LocalDate,data:Obj?,padding:Dp,tight:Boolean) {
    var meal by rememberSaveable { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal=18.dp,vertical=padding)) {
        Column(Modifier.fillMaxWidth().clickable { app.go("diet") },
            Arrangement.spacedBy(if(tight) 4.dp else 8.dp)) {
            val kcal=data?.obj("totals")?.optDouble("kcal",0.0)?.roundToLong()
            val target=data?.obj("targets")?.optDouble("kcal")?.takeIf { it.isFinite() }?.roundToLong()?.takeIf { it>0 }
            Line {
                Label("今天吃了",Modifier.weight(1f),16,bold=true)
                if(target!=null && kcal!=null) {
                    val gap=if(kcal>target)"超出 ${(kcal-target).countLabel()}" else "还差 ${(target-kcal).countLabel()}"
                    Label("$gap 大卡",size=13,color=Muted)
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Num(kcal?.countLabel() ?: "—",Modifier.alignByBaseline(),if(tight) 34 else 40)
                Label("/ ${target?.countLabel() ?: "--"} 大卡",Modifier.alignByBaseline(),15,Muted)
            }
            Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Tint)) {
                if(target!=null && kcal!=null) Box(Modifier.fillMaxHeight()
                    .fillMaxWidth((kcal.toFloat()/target).coerceIn(0f,1f))
                    .background(Brush.horizontalGradient(listOf(Protein,Accent)),CircleShape))
            }
            if(data!=null) NutrientRows(data)
        }
        val margin=if(tight) 5.dp else 10.dp
        HorizontalDivider(Modifier.padding(vertical=margin),color=LineColor)
        Shortcuts(app) { key ->
            when(key) {
                "water" -> if(!adding) {
                    adding=true
                    app.run {
                        try {
                            val step=(app.get("/settings") as Obj).optInt("waterStepMl",250)
                            app.post("/diet/water",json("date" to day.toString(),"delta" to step))
                            app.toast("饮水 +$step ml")
                        } finally { adding=false }
                    }
                }
                "weight" -> app.go("body",arg="new")
                "count" -> app.go("eat-count")
                "bowel" -> app.go("bowel")
                else -> meal=key
            }
        }
    }
    if(meal.isNotEmpty()) {
        val date=rememberSaveable(meal) { day.toString() }
        DietEntry(app,date,meal) { meal="" }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Shortcuts(app:FitApp,onClick:(String)->Unit) {
    val icons=listOf(Icons.Rounded.FreeBreakfast,Icons.Rounded.LunchDining,Icons.Rounded.DinnerDining,
        Icons.Rounded.Cookie,Icons.Rounded.WaterDrop,Icons.Rounded.MonitorWeight,
        Icons.Rounded.FormatListNumbered,Icons.Rounded.Wc)
    val choices=mealNames.toList()+listOf("water" to "饮水","weight" to "记体重","count" to "边吃边数","bowel" to "排便")
    val state=rememberPagerState(pageCount={2})
    val scope=rememberCoroutineScope()
    HorizontalPager(state,Modifier.fillMaxWidth()) { page ->
        Row(Modifier.fillMaxWidth()) {
            repeat(6) { i ->
                val index=page*6+i
                if(index>=choices.size) {
                    Spacer(Modifier.weight(1f))
                } else {
                    val (key,label)=choices[index]
                    val tint=if(index==6) 7 else if(index==7) 6 else index
                    val press=if(key in mealNames) Modifier.combinedClickable(
                        onLongClickLabel="边吃边数",onLongClick={ app.go("eat-count",arg=key) },onClick={ onClick(key) }
                    ) else Modifier.clickable { onClick(key) }
                    Column(Modifier.weight(1f).then(press),Arrangement.spacedBy(5.dp),Alignment.CenterHorizontally) {
                        Box(Modifier.size(42.dp).background(MealTints[tint],RoundedCornerShape(14.dp)),
                            contentAlignment=Alignment.Center) {
                            Icon(icons[index],null,Modifier.size(22.dp),tint=MealInks[tint])
                        }
                        Label(label,size=if(index==6) 11 else 12)
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(),Arrangement.Center) {
        repeat(2) { i ->
            val active=state.currentPage==i
            Box(Modifier.semantics { contentDescription="第 ${i+1} 页入口" }
                .clickable { scope.launch { state.animateScrollToPage(i) } }
                .padding(horizontal=4.dp,vertical=6.dp)) {
                Box(Modifier.height(6.dp).width(if(active)14.dp else 6.dp)
                    .background(if(active)Muted else LineColor,CircleShape))
            }
        }
    }
}
