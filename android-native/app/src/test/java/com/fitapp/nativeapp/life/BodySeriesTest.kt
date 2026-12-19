package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class BodySeriesTest {
    @Test fun aMeasurementGapCannotCreateAZero() {
        val rows=listOf(
            json("date" to "2026-12-01","weight" to 70),
            json("date" to "2026-12-01","weight" to 69),
            json("date" to "2026-12-02","waist" to 89),
            json("date" to "2026-12-04","weight" to 70)
        )
        val values=measuredDays(rows,"weight")
        assertEquals(4,values.size)
        assertEquals(69f,values.first().second,0f)
        assertTrue(values[1].second.isNaN())
        assertTrue(values[2].second.isNaN())
        assertEquals(70f,values.last().second,0f)
        assertEquals(1,measuredDays(rows,"waist").size)
        assertTrue(measuredDays(rows,"arm").isEmpty())
    }

    @Test fun inputUnitChangeUpdatesAnOpenForm() {
        assertEquals("139.5",switchMass("69.75",true))
        assertEquals("69.75",switchMass("139.5",false))
        assertEquals("",switchMass("",true))
    }
}
