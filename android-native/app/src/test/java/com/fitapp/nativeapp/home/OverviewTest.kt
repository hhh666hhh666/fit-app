package com.fitapp.nativeapp

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OverviewTest {
    private val day=LocalDate.of(2026,1,2)
    private fun sample(daysAgo:Long,kg:Double)=json("date" to day.minusDays(daysAgo).toString(),"weight" to kg)
    private fun workout(id:Int,date:String)=json("id" to id,"createdAt" to "${date}T11:00:00")

    @Test fun dailyMinimumAndTwoRecordedMeansPreserveMissingDays() {
        val result=overviewMass(day,listOf(sample(14,99.0),sample(0,70.0),sample(0,69.0),
            sample(13,71.0),sample(7,73.0),sample(6,70.0),sample(-1,99.0)))
        assertEquals(listOf(0,6,7,13),result.points.map { it.offset })
        assertEquals(69.0,result.points.last().kg,0.001)
        assertEquals(-2.5,result.change!!,0.001)
        assertEquals("周均 ↓ 5.0 斤",result.caption(true,""))
        assertEquals("周均 ↓ 2.50 kg",result.caption(false,""))
    }

    @Test fun missingWeekNeverBecomesZero() {
        val result=overviewMass(day,listOf(sample(0,69.0)))
        assertEquals(1,result.points.size)
        assertNull(result.change)
        assertEquals("记录于 2026-01-02",result.caption(false,"2026-01-02T11:00"))
    }

    @Test fun weekPagesAcrossYearsAndIncludesWholeMonday()=runBlocking {
        val days=weekDates(day)
        assertEquals("2025-12-29",days.first().toString())
        assertEquals("2026-01-04",days.last().toString())
        val events=listOf(workout(6,"2026-01-02"),workout(5,"2025-12-31"),
            workout(4,"2025-12-29"),workout(3,"2025-12-29"),workout(2,"2025-12-29"),workout(1,"2025-12-28"))
        val offsets=mutableListOf<Int>()
        val result=weekLog(day,events.take(2),2) { offsets.add(it); events.drop(it).take(2) }
        assertEquals(listOf(2,4),offsets)
        assertEquals(3,result.size)
        assertEquals(3,result["2025-12-29"]!!.size)
    }

    @Test fun recommendedPlanReflectsRestAndMissingSlots() {
        val plans=listOf(json("id" to 18,"name" to "练腿"))
        fun hint(slot:Obj)=todayPlan(day,listOf(slot),plans)
        assertEquals("周五 · 今天 · 练腿",hint(json("day" to 4,"planId" to 18)))
        assertEquals("周五 · 今天休息",hint(json("day" to 4,"isRest" to true)))
        assertEquals("周五 · 今天没有安排",hint(json("day" to 3,"planId" to 18)))
    }

    @Test fun recordOnFirstSetButValueFromLastSet() {
        val movement=lastMovement(json("name" to "卧推","sets" to listOf(
            json("pr" to true,"weight" to 100,"reps" to 8),
            json("weight" to 75.50,"reps" to 12)
        )))
        assertTrue(movement.pr)
        assertEquals("75.5 kg × 12",movement.value)
        assertEquals("自重 × 10",lastMovement(json("sets" to listOf(json("weight" to 0,"reps" to 10)))).value)
    }

    @Test fun stairsAndCaloriesDistinguishMissingAndZero() {
        fun stairs(vararg values:Int?)=lastMovement(json("metric" to "floors","sets" to values.map { json("floors" to it) })).value
        assertEquals("—",stairs(null,null))
        assertEquals("15 层",stairs(7,null,8))
        assertEquals("消耗 0 大卡 · 1 分钟",sessionFooter(json("calories" to 0,"durationSec" to 5)))
        assertEquals("消耗 — · 2 分钟",sessionFooter(json("durationSec" to 92)))
    }

    @Test fun collapseRecalculatesWithMeasuredRowHeights() {
        val heights=listOf(18,27,35,40)
        assertEquals(2,rowsThatFit(-10,heights))
        assertEquals(3,rowsThatFit(80,heights))
        assertEquals(4,rowsThatFit(120,heights))
        assertEquals(1,rowsThatFit(0,listOf(16)))
    }
}
