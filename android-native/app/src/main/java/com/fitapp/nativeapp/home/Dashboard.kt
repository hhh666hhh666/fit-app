package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException

internal fun Long.countLabel():String = String.format(Locale.US,"%,d",this)
internal fun Obj?.countLabel(key:String):String = this?.optLong(key)?.countLabel() ?: "—"
internal fun LocalDate.calendarLabel() = "${monthValue}月${dayOfMonth}日"
internal const val WEEKDAYS="一二三四五六日"

internal fun todayPlan(date:LocalDate,days:List<Obj>?,plans:List<Obj>?):String {
    val label="周${WEEKDAYS[date.dayOfWeek.value-1]}"
    if(days==null) return label
    val slot=days.find { it.optInt("day")==date.dayOfWeek.value-1 }
    val id=slot?.optLong("planId") ?: 0
    val plan=plans?.find { it.optLong("id")==id }
    return when {
        slot?.optBoolean("isRest")==true -> "$label · 今天休息"
        plan!=null -> "$label · 今天 · ${plan.str("name")}"
        id>0 && plans==null -> label
        else -> "$label · 今天没有安排"
    }
}

/** Load cards independently. A failed read must not hide actions or reset another card. */
internal class Dashboard {
    val failures=mutableStateListOf<String>()
    val loading=mutableStateListOf<String>()
    var attempt by mutableIntStateOf(0)
}

@Composable
internal fun dashboard(app:FitApp)=remember(app.epoch,app.day) { Dashboard() }

@Composable
internal fun <T:Any> Dashboard.read(app:FitApp,key:String,loader:suspend ()->T):T? {
    var data by remember(this,key) { mutableStateOf<T?>(null) }
    val revision=app.revision
    val epoch=app.epoch
    DisposableEffect(this,key) {
        onDispose { failures.remove(key); loading.remove(key) }
    }
    // The retained home is never a background fetcher. Re-entering the tab
    // revalidates each card while its last value remains available.
    val active = LocalHomeActive.current
    LaunchedEffect(this,key,revision,attempt,active) {
        if (!active) return@LaunchedEffect
        failures.remove(key)
        loading.add(key)
        try {
            val fresh=loader()
            if(epoch==app.epoch && revision==app.revision) data=fresh
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { if(key !in failures) failures.add(key) }
        finally { loading.remove(key) }
    }
    return data
}

@Composable
internal fun Dashboard.Feedback() {
    if(failures.isNotEmpty()) Line {
        Label("部分数据暂未更新",Modifier.weight(1f),13,Danger)
        Chip("重试") { attempt++ }
    }
}

internal fun byteLabel(bytes:Long?):String {
    if(bytes==null) return "—"
    val units=listOf("B","KB","MB","GB","TB")
    var n=bytes.toDouble()
    var i=0
    while(n>=1024 && i<units.lastIndex) { n/=1024; i++ }
    return "${n.foodNumber(1)} ${units[i]}"
}

internal fun volumeLabel(total:Double?):String {
    val kg=total?.takeIf { it.isFinite() }?.roundToLong() ?: 0
    return if(kg>0) kg.countLabel() else "—"
}

internal fun tokenLabel(status:Obj?):String {
    if(status==null) return "—"
    if(!status.optBoolean("exists")) return "未生成"
    val last=status.str("lastUsedAt")
    return if(last.isEmpty()) "尚未使用"
    else last.toMinute().let { "${it.toLocalDate().calendarLabel()} ${it.toLocalTime()} 用过" }
}
