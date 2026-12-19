package com.fitapp.nativeapp

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WeighIn(val offset:Int,val kg:Double)
internal data class OverviewMass(val points:List<WeighIn>,val change:Double?) {
    fun caption(jin:Boolean,latest:String):String {
        val difference=change ?: return "记录于 ${latest.take(10)}"
        val label=displayMass(abs(difference).toString(),jin)
        if(label.toDouble()==0.0) return "周均持平"
        return "周均 ${if(difference>0)"↑" else "↓"} $label ${if(jin)"斤" else "kg"}"
    }
}

internal fun overviewMass(day:LocalDate,series:List<Obj>):OverviewMass {
    val start=day.minusDays(13).toEpochDay()
    val values=sortedMapOf<Int,Double>()
    for(row in series) {
        val date=runCatching { LocalDate.parse(row.str("date").take(10)) }.getOrNull() ?: continue
        val position=(date.toEpochDay()-start).toInt()
        val kg=row.optDouble("weight")
        if(position in 0..13 && kg.isFinite() && kg>0) {
            values[position]=minOf(values[position] ?: kg,kg)
        }
    }
    val points=values.map { WeighIn(it.key,it.value) }
    val (previous,current)=points.partition { it.offset<7 }
    val change=if(previous.isEmpty() || current.isEmpty()) null
        else current.map { it.kg }.average()-previous.map { it.kg }.average()
    return OverviewMass(points,change)
}

internal data class LastMovement(val name:String,val value:String,val pr:Boolean)
internal fun lastMovement(block:Obj):LastMovement {
    val sets=block.arr("sets").objects()
    val last=sets.lastOrNull()
    val value=when {
        last==null -> "—"
        block.str("metric")=="floors" -> {
            val floors=sets.mapNotNull { it.str("floors").toLongOrNull() }
            if(floors.isEmpty()) "—" else "${floors.sum().countLabel()} 层"
        }
        else -> {
            val weight=last.str("weight").toBigDecimalOrNull()
            val label=when {
                weight==null -> "– kg"
                weight.signum()==0 -> "自重"
                else -> "${weight.stripTrailingZeros().toPlainString()} kg"
            }
            "$label × ${last.str("reps","–")}"
        }
    }
    return LastMovement(block.str("name"),value,sets.any { it.optBoolean("pr") })
}

internal fun sessionFooter(summary:Obj):String {
    val calories=if(summary.isNull("calories")) "—" else "${summary.str("calories")} 大卡"
    val minutes=(summary.optInt("durationSec")/60.0).roundToInt().coerceAtLeast(1)
    return "消耗 $calories · $minutes 分钟"
}

internal fun weekDates(day:LocalDate):List<LocalDate> {
    val monday=day.with(DayOfWeek.MONDAY)
    return List(7) { monday.plusDays(it.toLong()) }
}

/** /workouts is newest-first. A complete Monday can span multiple pages. */
internal suspend fun weekLog(
    day:LocalDate,
    first:List<Obj>,
    limit:Int,
    read:suspend (offset:Int)->List<Obj>
):Map<String,List<Obj>> {
    val start=weekDates(day).first().toString()
    val rows=linkedMapOf<Long,Obj>()
    var page=first
    var offset=0
    while(page.isNotEmpty()) {
        val size=rows.size
        for(row in page) {
            val date=row.str("createdAt").take(10)
            if(date>=start && date<=day.toString()) rows.putIfAbsent(row.getLong("id"),row)
        }
        if(page.size<limit || page.last().str("createdAt").take(10)<start) break
        check(rows.size>size) { "训练列表有变化，请刷新" }
        offset+=page.size
        page=read(offset)
    }
    return rows.values.groupBy { it.str("createdAt").take(10) }
}

internal fun rowsThatFit(available:Int,heights:List<Int>):Int {
    var left=available
    for((i,height) in heights.withIndex()) {
        left-=height
        if(i>=2 && left<0) return i
    }
    return heights.size
}
