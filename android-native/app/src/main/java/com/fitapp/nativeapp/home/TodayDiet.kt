package com.fitapp.nativeapp

import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlin.math.roundToLong
import kotlinx.coroutines.Job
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
        Column(Modifier.fillMaxWidth().fitClick(press = PressStyle.Text) { app.go("diet") }) {
            val rowGap = when { tight -> 3.dp; classic -> 1.dp; roomyOverview -> 6.dp; else -> 5.dp }
            val kcal=data?.obj("totals")?.optDouble("kcal",0.0)?.roundToLong()
            val target=data?.obj("targets")?.optDouble("kcal")?.takeIf { it.isFinite() }?.roundToLong()?.takeIf { it>0 }
            Line {
                Label("今天吃了",Modifier.weight(1f),16,bold=true)
                if(target!=null && kcal!=null) {
                    val gap=if(kcal>target)"超出 ${(kcal-target).countLabel()}" else "还差 ${(target-kcal).countLabel()}"
                    Num("$gap 大卡",size=13,color=Muted)
                }
            }
            Row(Modifier.padding(top = rowGap), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                HomeMetric(kcal?.countLabel() ?: "—",Modifier.alignByBaseline(),when { tight -> 36; classic -> 42; else -> 41 })
                Num("/ ${target?.countLabel() ?: "--"} 大卡",Modifier.alignByBaseline(),15,Muted)
            }
            val barSpacing = when { classic -> 6.dp; roomyOverview -> 4.dp; else -> rowGap }
            Box(Modifier.fillMaxWidth().padding(top = barSpacing).height(10.dp).clip(CircleShape).background(Tint)) {
                if (target != null && kcal != null) {
                    val fill = rememberFillFraction((kcal.toFloat() / target).coerceIn(0f, 1f))
                    val gradient = remember { Brush.horizontalGradient(listOf(Protein, Accent)) }
                    Canvas(Modifier.fillMaxSize()) {
                        val remaining = size.width * (1f - fill.value.coerceIn(0f, 1f))
                        if (remaining < size.width) {
                            val rtl = layoutDirection == LayoutDirection.Rtl
                            inset(left = if (rtl) remaining else 0f, top = 0f,
                                right = if (rtl) 0f else remaining, bottom = 0f) {
                                drawRoundRect(gradient, cornerRadius = CornerRadius(size.minDimension / 2f))
                            }
                        }
                    }
                }
            }
            // Loading and loaded rows use identical typography, wrapping and spacing.
            val nutrientGap = when { classic -> 10.dp; roomyOverview -> 14.dp; else -> rowGap }
            Box(Modifier.padding(top = nutrientGap)) {
                NutrientRows(data, valueTopPadding = if (roomyOverview) 2.dp else 0.dp)
            }
        }
        val margin=when { tight -> 3.dp; classic -> 16.5.dp; else -> 6.dp }
        HorizontalDivider(Modifier.padding(top = if (roomyOverview) 12.dp else margin, bottom = margin),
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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 第二页只有两项。给四字标题留整行宽度，不改第一页六个入口的位置。
        // 大字号下 sp 非线性缩放，直接按实际字形算列宽。
        val secondPageStyle = FitType.caption.copy(fontSize = 12.5.sp)
        val measurer = rememberTextMeasurer()
        val labelWidth = choices.drop(6).maxOf { (_, label) ->
            measurer.measure(label, secondPageStyle, softWrap = false).size.width
        } + with(LocalDensity.current) { 2.dp.roundToPx() }
        val columns = (constraints.maxWidth / labelWidth).coerceIn(2, 6)
        HorizontalPager(state, Modifier.fillMaxWidth().heightIn(min = if (roomyOverview) 72.dp else 0.dp)) { page ->
            Row(Modifier.fillMaxWidth()) {
                repeat(if (page == 0) 6 else columns) { i ->
                    val index=page*6+i
                    if(index>=choices.size) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        val (key,label)=choices[index]
                        val tint = if (key == "bowel") 6 else index
                        val background = if (key == "count") CountIconTint else MealTints[tint]
                        val ink = if (key == "count") CountIconInk else MealInks[tint]
                        val source = remember { MutableInteractionSource() }
                        val press=if(key in mealNames) Modifier.combinedClickable(
                            interactionSource = source, indication = null,
                            onLongClickLabel="边吃边数",onLongClick={ app.go("eat-count",arg=key) },onClick={ onClick(key) }
                        ) else Modifier.clickable(source, indication = null) { onClick(key) }
                        Column(Modifier.weight(1f).then(press),Arrangement.spacedBy(5.dp),Alignment.CenterHorizontally) {
                            Box(Modifier.size(46.dp).pressFeedback(source, shrink = true)
                                .background(background, RoundedCornerShape(16.dp)),
                                contentAlignment=Alignment.Center) {
                                FitIcon(icons[index],ink,Modifier.size(22.dp))
                            }
                            if (page == 0) Label(label, size = 12)
                            else Text(label, style = secondPageStyle, color = Ink)
                        }
                    }
                }
            }
        }
    }
    ShortcutIndicator(state, roomyOverview)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShortcutIndicator(state: PagerState, roomyOverview: Boolean) {
    val motion = LocalMotionEnabled.current
    val scope = rememberCoroutineScope()
    var request by remember(state) { mutableStateOf<Job?>(null) }
    Row(Modifier.fillMaxWidth(), Arrangement.Center) {
        repeat(2) { i ->
            Box(Modifier.width(18.dp)
                .semantics { contentDescription = "第 ${i+1} 页入口"; selected = state.currentPage == i }
                .fitClick(press = PressStyle.Scale, role = Role.Tab) {
                    request?.cancel()
                    request = scope.launch {
                        if (motion) state.animateScrollToPage(i, animationSpec = tween(FitMotion.Tab, easing = TabEase))
                        else state.scrollToPage(i)
                    }
                }
                .padding(top = if (roomyOverview) 11.dp else 6.dp, bottom = if (roomyOverview) 1.dp else 6.dp)
                .height(6.dp).drawBehind {
                    // The two outer edges stay fixed. Reading offset only during draw keeps taps and layout stable.
                    val page = (state.currentPage + state.currentPageOffsetFraction).coerceIn(0f, 1f)
                    val amount = if (i == 0) 1f - page else page
                    val width = 6.dp.toPx() + 8.dp.toPx() * amount
                    val start = (i == 0) == (layoutDirection == LayoutDirection.Ltr)
                    val x = if (start) 4.dp.toPx() else size.width - 4.dp.toPx() - width
                    drawRoundRect(lerp(LineColor, Muted, amount), Offset(x, 0f), Size(width, size.height),
                        CornerRadius(size.height / 2f))
                })
        }
    }
}
