package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class TrainingStateTest {
    private val old = Workout("力量", 100L, listOf(Move(11, "深蹲", "leg", sets = listOf(Lift("30","8")))))
    private val completed = old.complete(0, 1100L)

    @Test fun pendingCannotBeReplayedOrAbandonedAfterRestart() {
        val state = TrainingState(active = completed).freeze(2100)
        val restored = TrainingState.decode(state.encode())
        assertEquals(state.pending!!.toString(), restored.pending!!.toString())
        assertTrue(runCatching { restored.freeze(5000) }.isFailure)
        assertTrue(runCatching { restored.update(old) }.isFailure)
        assertTrue(runCatching { restored.start(old, 5000, completed.startedAt) }.isFailure)
        val confirmed = TrainingState.decode(restored.settle(23).encode())
        assertEquals(23L, confirmed.result)
        assertNull(confirmed.active)
        assertNull(confirmed.pending)
        assertTrue(runCatching { confirmed.update(completed) }.isFailure)
    }

    @Test fun abandonmentAndReplacementAreOneStateChange() {
        val new = old.copy(startedAt = 9000L)
        val next = TrainingState(active = completed).start(new, 9000, old.startedAt)
        val reopened = TrainingState.decode(next.encode())
        assertEquals(new, reopened.active)
        assertEquals(completed, Workout.read(reopened.abandoned.single().getJSONObject("session")))
        assertTrue(runCatching { reopened.start(old, 10000, old.startedAt) }.isFailure)
    }
}
