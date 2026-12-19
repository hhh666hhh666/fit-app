package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkoutSubmissionTest {
    private val blank = Workout("力量", 100L, listOf(Move(11, "深蹲", "leg", sets = listOf(Lift("30","8")))))
    private val initial = TrainingState(active = blank.complete(0, 1100L))
    private var disk = initial
    private var calls = 0

    private suspend fun send(
        state: TrainingState, now: Long? = 2100L, matched: Long? = null,
        response: () -> Obj = { json("id" to 101) }
    ): Long? = submitWorkout(state, now, matched, { version, next ->
        check(version == disk.version)
        disk = TrainingState.decode(next.encode())
    }) {
        assertNotNull(disk.pending)
        calls++
        response()
    }

    @Test fun staleSecondTapAndZeroSetNeverCreate() = runBlocking {
        assertEquals(101L, send(initial))
        assertTrue(runCatching { send(initial) }.isFailure)
        assertEquals(1, calls)
        disk = TrainingState(active = blank)
        assertNull(send(disk))
        assertNull(disk.active)
        assertEquals(1, calls)
    }

    @Test fun acceptanceThenLostResponseRequiresExplicitMatch() = runBlocking {
        assertTrue(runCatching { send(initial) { throw ApiError(-1, "写后断流") } }.isFailure)
        val restored = TrainingState.decode(disk.encode())
        assertTrue(runCatching { send(restored) }.isFailure)
        assertEquals(101L, send(restored, now = null, matched = 101))
        assertNull(disk.active)
        assertEquals(1, calls)
    }

    @Test fun invalidResponseStaysFrozenWhileValidationFailureCanBeEdited() = runBlocking {
        assertTrue(runCatching { send(initial) { json("id" to 1.5) } }.isFailure)
        assertNotNull(disk.pending)
        assertTrue(runCatching { send(disk, now = null) { throw ApiError(400, "参数有误") } }.isFailure)
        assertEquals(2, calls)
        assertNull(disk.pending)
        assertEquals(initial.active, disk.active)
    }
}
