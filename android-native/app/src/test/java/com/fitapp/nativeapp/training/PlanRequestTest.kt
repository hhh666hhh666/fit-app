package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class PlanRequestTest {
    @Test fun creatingAnExerciseKeepsTheCurrentFilterAndCopiesPreferTheirOwnMuscle() {
        assertEquals("chest", initialMuscle(null, ""))
        assertEquals("leg", initialMuscle(null, "leg"))
        assertEquals("arm", initialMuscle(json("muscle" to "arm"), "leg"))
    }

    @Test fun targetCountRetainsEnteredRowsAndKeepsCompletedOnesEvenWhenOutOfOrder() {
        val a = Lift("10", "8")
        val b = Lift("20", "6")
        val done = Lift("30", "2", done = true, seconds = 7, pr = true)
        val move = Move(1, "推举", "shoulder", sets = listOf(a, b, done))
        assertEquals(listOf(a, done), move.resizedTo(2).sets)
        assertEquals(listOf(done), move.resizedTo(1).sets)
        assertTrue(runCatching { move.resizedTo(0) }.isFailure)
        assertEquals(listOf(a, b, done, Lift("30", "2")), move.resizedTo(4).sets)
        assertTrue(runCatching { move.resizedTo(21) }.isFailure)
        assertEquals(21, move.copy(sets = List(22) { a }).resizedTo(21).sets.size)
        assertEquals(0, move.copy(sets = listOf(a, b)).resizedTo(0).sets.size)
    }

    @Test fun replacingAnExerciseRespectsUnitsWhenTransferringTargets() {
        val prior = Move(1, "蹲", "leg", sets = listOf(Lift("30", "6")), circuit = 2)
        val strength = Move(2, "举", "shoulder")
        val stairs = Move(3, "上楼", "cardio", metric = "floors", sets = listOf(Lift(floors = "5")))
        val cardio = Move(4, "跑", "cardio")
        val changed = prior.replacedWith(strength, live = false)
        assertEquals(strength.id, changed.id)
        assertEquals(prior.sets, changed.sets)
        assertEquals(prior.circuit, changed.circuit)
        assertFalse(stairs.compatibleWith(cardio))
        assertTrue(stairs.replacedWith(cardio, live = false).sets.isEmpty())
        assertNull(prior.replacedWith(stairs, live = false).circuit)
        assertEquals(listOf(Lift()), prior.replacedWith(strength, live = true).sets)
        assertTrue(runCatching {
            prior.copy(sets = listOf(Lift(done = true))).replacedWith(strength, live = true)
        }.isFailure)
    }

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
