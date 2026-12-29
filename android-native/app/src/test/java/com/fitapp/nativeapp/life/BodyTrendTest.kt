package com.fitapp.nativeapp

import java.time.LocalDate
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Test

class BodyTrendTest {
    private val history = List(90) { LocalDate.of(2026, 12, 25).minusDays(89L - it).toString() }

    @Test fun monthViewIncludesBothEndsOfThirtyIntervals() {
        val days = history.takeLast(BodyTrendInitialDays)
        assertEquals(listOf("11.25", "12.5", "12.15", "12.25"), bodyTrendDates(days, 261f, false))
        assertEquals(listOf("11.25", "12.25"), bodyTrendDates(days, 115f, false))
        assertEquals(listOf("12.24", "12.25"), bodyTrendDates(days.takeLast(2), 960f, true))
        assertEquals(6, bodyTrendDates(days, 960f, false).size)
        assertEquals(12, bodyTrendDates(days, 960f, true).size)
    }

    @Test fun paddedScalePreservesUnroundedPositionsAndKeepsConstantValuesCentered() {
        val scale = bodyTrendScale(139.8f, 144.2f)
        assertEquals(138.92f, scale.start, .0001f)
        assertEquals(145.08f, scale.endInclusive, .0001f)
        assertEquals(142, ((scale.start + scale.endInclusive) / 2).roundToInt())
        assertEquals(16.3f..18.3f, bodyTrendScale(17.3f, 17.3f))
    }

    @Test fun smallRangesKeepThreeDistinctLabels() {
        assertEquals(listOf("145", "142", "139"), bodyTicks(bodyTrendScale(139.8f, 144.2f)))
        assertEquals(listOf("71.2", "70.5", "69.8"), bodyTicks(bodyTrendScale(70f, 71f)))
        assertEquals(3, bodyTicks(bodyTrendScale(69.99f, 70f)).distinct().size)
    }
}
