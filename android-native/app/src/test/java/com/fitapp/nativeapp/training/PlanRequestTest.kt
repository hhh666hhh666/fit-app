package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class PlanRequestTest {
    @Test fun weeklySlotsAreDistinct() {
        assertEquals(0, scheduleRequest(null).length())
        assertTrue(scheduleRequest(0).getBoolean("isRest"))
        assertEquals(9L, scheduleRequest(9).getLong("planId"))
    }

    @Test fun planBySetKeepsUnspecifiedTargets() {
        val cardio = Move(11, "爬楼", "cardio", metric = "floors", sets = listOf(Lift(), Lift(floors = "9")))
        val target = planRequest("周末", listOf(cardio)).arr("exercises").getJSONObject(0).arr("sets")
        assertTrue(target.getJSONObject(0).isNull("floors"))
        assertEquals(9, target.getJSONObject(1).getInt("floors"))
        assertTrue(target.getJSONObject(1).isNull("weight"))
        assertTrue(runCatching { planRequest("周末", listOf(cardio.copy(circuit = 1))) }.isFailure)
        assertTrue(runCatching { planRequest("周末", listOf(cardio, cardio)) }.isFailure)
        assertTrue(runCatching { planRequest("周末", listOf(cardio.copy(sets = List(21) { Lift() }))) }.isFailure)
    }
}
