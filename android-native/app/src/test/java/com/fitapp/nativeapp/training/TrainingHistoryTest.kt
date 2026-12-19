package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class TrainingHistoryTest {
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
