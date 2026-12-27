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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

@Composable
internal fun TodayDiet(
    app:FitApp,day:LocalDate,data:Obj?,padding:Dp,tight:Boolean,
    classic:Boolean=false, roomyOverview:Boolean=false
) {
    var meal by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal=CardInset)
        .padding(top = if (classic) padding + 5.dp else padding,
            bottom = if (classic) padding + 3.dp else padding)) {
        Column(Modifier.fillMaxWidth().clickable { app.go("diet") },
            Arrangement.spacedBy(when { tight -> 3.dp; classic -> 1.dp; roomyOverview -> 6.dp; else -> 5.dp })) {
            val kcal=data?.obj("totals")?.optDouble("kcal",0.0)?.roundToLong()
            val target=data?.obj("targets")?.optDouble("kcal")?.takeIf { it.isFinite() }?.roundToLong()?.takeIf { it>0 }
            Line {
                Label("今天吃了",Modifier.weight(1f),16,bold=true)
                if(target!=null && kcal!=null) {
                    val gap=if(kcal>target)"超出 ${(kcal-target).countLabel()}" else "还差 ${(target-kcal).countLabel()}"
                    Num("$gap 大卡",size=13,color=Muted)
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                DisplayNum(kcal?.countLabel() ?: "—",Modifier.alignByBaseline(),when { tight -> 36; classic -> 42; else -> 41 })
                Num("/ ${target?.countLabel() ?: "--"} 大卡",Modifier.alignByBaseline(),15,Muted)
            }
            val barSpacing = when { classic -> 5.dp; roomyOverview -> 4.dp; else -> 0.dp }
            Box(Modifier.fillMaxWidth().padding(top = barSpacing).height(10.dp).clip(CircleShape).background(Tint)) {
                if(target!=null && kcal!=null) Box(Modifier.fillMaxHeight()
                    .fillMaxWidth((kcal.toFloat()/target).coerceIn(0f,1f))
                    .background(Brush.horizontalGradient(listOf(Protein,Accent)),CircleShape))
            }
            if (data != null) {
                if (classic) Spacer(Modifier.height(8.dp))
                Box(Modifier.padding(top = if (roomyOverview) 6.dp else 0.dp)) { NutrientRows(data) }
            }
        }
        val margin=when { tight -> 3.dp; classic -> 16.5.dp; else -> 6.dp }
        HorizontalDivider(Modifier.padding(top = if (roomyOverview) 10.dp else margin, bottom = margin),
            color = LineColor.copy(alpha = .04f))
        Shortcuts(app, roomyOverview) { key ->
            when(key) {
                "water" -> if(!adding) {
                    adding=true
                    app.run {
                        try {
                            val step=app.quickDrink(day.toString())
                            app.toast("饮水 +$step ml")
                        } finally { adding=false }
                    }
                }
                "weight" -> app.go("body",arg="new")
                "count" -> scope.launch {
                    // Offer a meal only when no draft exists. CountingPage rechecks before starting.
                    try {
                        if (app.loadCounter() == null) choosing = true else app.go("eat-count")
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        app.go("eat-count")
                    }
                }
                "bowel" -> app.go("bowel")
                else -> meal=key
            }
        }
    }
    if (choosing) ChooseCountMeal({ choosing = false }) {
        choosing = false
        app.go("eat-count", arg = it)
    }
    if(meal.isNotEmpty()) {
        val date=rememberSaveable(meal) { day.toString() }
        DietEntry(app,date,meal) { meal="" }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Shortcuts(app: FitApp, roomyOverview: Boolean, onClick: (String) -> Unit) {
    val icons=listOf(Glyph.Breakfast,Glyph.Lunch,Glyph.Dinner,Glyph.Snack,
        Glyph.Water,Glyph.Weight,Glyph.Tally,Glyph.Paper)
    val choices=mealNames.toList()+listOf("water" to "饮水","weight" to "记体重","count" to "边吃边数","bowel" to "排便")
    val state=rememberPagerState(pageCount={2})
    val scope=rememberCoroutineScope()
    HorizontalPager(state, Modifier.fillMaxWidth().heightIn(min = if (roomyOverview) 72.dp else 0.dp)) { page ->
        Row(Modifier.fillMaxWidth()) {
            repeat(6) { i ->
                val index=page*6+i
                if(index>=choices.size) {
                    Spacer(Modifier.weight(1f))
                } else {
                    val (key,label)=choices[index]
                    val tint = if (key == "bowel") 6 else index
                    val background = if (key == "count") Carb.copy(alpha = .21f).compositeOver(Surface) else MealTints[tint]
                    val ink = if (key == "count") Carb.copy(alpha = .45f).compositeOver(FrostShadow) else MealInks[tint]
                    val press=if(key in mealNames) Modifier.combinedClickable(
                        onLongClickLabel="边吃边数",onLongClick={ app.go("eat-count",arg=key) },onClick={ onClick(key) }
                    ) else Modifier.clickable { onClick(key) }
                    Column(Modifier.weight(1f).then(press),Arrangement.spacedBy(5.dp),Alignment.CenterHorizontally) {
                        Box(Modifier.size(46.dp).background(background,RoundedCornerShape(14.dp)),
                            contentAlignment=Alignment.Center) {
                            FitIcon(icons[index],ink,Modifier.size(22.dp))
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
