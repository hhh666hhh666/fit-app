package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class TrainingHistoryTest {
    @Test fun integralApiWeightsOmitDecimalsWithoutRewritingEdits() {
        assertEquals("20 kg × 5", Lift.fromApi(json("weight" to 20.0, "reps" to 5)).display(false))
        assertEquals("22.75", Lift.fromApi(json("weight" to 22.75)).weight)
        assertEquals("", Lift.fromApi(Obj()).weight)
        val plan = Move.plan(json("exerciseId" to 1, "name" to "卧推", "targetWeight" to "20.00",
            "sets" to Arr().put(Obj()).put(json("weight" to "17.5"))))
        assertEquals(listOf("20", "17.5"), plan.sets.map { it.weight })
        for (raw in listOf("20.", "20.0", "0.00")) {
            assertEquals(raw, Lift.read(Lift(raw).snapshot()).weight)
        }
    }

    @Test fun displayedMinutesRoundAtHalfAMinuteWithoutChangingTheClock() {
        for ((seconds, expected) in listOf(0 to 0, 29 to 0, 30 to 1, 89 to 1, 90 to 2,
            215 to 4, 3569 to 59, 3570 to 60, 3600 to 60, 3630 to 61)) {
            assertEquals("seconds=$seconds", expected, workoutMinutes(seconds))
        }
        assertEquals("03:35", workoutClock(215))
        assertEquals("00:30", workoutClock(30))
    }

    @Test fun editableClockKeepsZeroAndClearDistinct() {
        assertNull(parseSetDuration(""))
        assertEquals(0, parseSetDuration("00:00"))
        assertEquals(102, parseSetDuration("01：42"))
        assertEquals(3723, parseSetDuration("1:02:03"))
        assertEquals(65, parseSetDuration("1:5"))
        assertEquals(65, parseSetDuration("1:05"))
        assertEquals(3600, parseSetDuration("60:00"))
        assertEquals(3600, parseSetDuration("1：00：00"))
        for (v in listOf("1:", "00:60", "-1:00", "999999999:00", "1:60:00", "1:005")) {
            assertTrue(runCatching { parseSetDuration(v) }.isFailure)
        }
    }

    @Test fun noComparisonWithoutPositiveBase() {
        assertTrue(monthComparison(json("prevCount" to 3, "prevTotalVolume" to 0)).isEmpty())
        assertEquals("比上月 +25%（+50 kg）", monthComparison(json("prevCount" to 1,
            "prevTotalVolume" to 200, "totalVolume" to 250)))
    }

    @Test fun personalRecordsUseWeightThenReps() {
        val lift = Lift("30", "8", done = true)
        val move = Move(1L, "卧推", "chest", sets = listOf(
            lift, lift.copy(reps = "9"), lift.copy(weight = "35", reps = "1"), lift.copy(reps = "99")))
        assertEquals(setOf(1, 2), move.records(lift))
        assertTrue(move.copy(muscle = "cardio").records(null).isEmpty())
        assertTrue(move.copy(id = null).records(null).isEmpty())
    }

    @Test fun summaryComparisonPersistsForConfirmedTraining() {
        val move = Move(1L, "深蹲", "leg", sets = listOf(Lift("20", "5")))
        val w = Workout("腿", 100L, listOf(move), previousVolume = 85.0).complete(0, 1000)
        val state = TrainingState.decode(TrainingState(active = w).freeze(2000).settle(15L).encode())
        assertEquals(85.0, state.comparison!!, 0.0)
        assertEquals(15L, state.result)
    }
}
