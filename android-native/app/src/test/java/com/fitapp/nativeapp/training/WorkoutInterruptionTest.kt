package com.fitapp.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WorkoutInterruptionTest {
    private val workout = Workout("力量", 1_000L,
        listOf(Move(11, "深蹲", "leg", sets = listOf(Lift("30", "8")))),
        planId = 9L, kcal = "0", previousVolume = 200.0).complete(0, 21_000L)
    private val initial = TrainingState(active = workout, version = 7L)
    private var disk = initial.encode()
    private fun reload() = TrainingState.decode(disk)
    private val requests = mutableListOf<Obj>()
    private val interrupted = CancellationException("冻结已落盘，发送前中断")
    private val settleFailure = IOException("本地结算失败")

    private suspend fun submit(
        state: TrainingState, now: Long? = 31_000L, matched: Long? = null,
        interruptAfterFreeze: Boolean = false, failSettlement: Boolean = false
    ) = submitWorkout(state, now, matched, write = { previous, next ->
        assertEquals(reload().version, previous)
        if (failSettlement && next.pending == null) {
            assertEquals(303L, next.result)
            throw settleFailure
        }
        if (state.pending != null && next.pending != null) {
            assertEquals(Json.parseToJsonElement(requireNotNull(reload().pending).toString()),
                Json.parseToJsonElement(next.pending.toString()))
        }
        disk = next.encode()
        if (interruptAfterFreeze && next.pending != null) throw interrupted
    }, create = { body ->
        requests.add(body)
        val frozen = requireNotNull(reload().pending)
        assertEquals(Json.parseToJsonElement(frozen.getJSONObject("body").toString()),
            Json.parseToJsonElement(body.toString()))
        json("id" to 303L)
    })

    private suspend fun checkRebuiltState(sent: Int): TrainingState {
        val state = reload()
        assertEquals(workout, state.active)
        assertNull(state.result)
        assertEquals(8L, state.version)
        val pending = requireNotNull(state.pending)
        assertTrue(pending.getString("id").isNotBlank())
        assertEquals(Json.parseToJsonElement(workout.payload(31_000L).toString()),
            Json.parseToJsonElement(pending.getJSONObject("body").toString()))
        val before = disk
        // 恢复后再次走普通结束流程，不能覆盖冻结内容或再次发送。
        val error = runCatching { submit(state, now = 91_000L) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(before, disk)
        assertEquals(sent, requests.size)
        return state
    }

    @Test fun interruptedAfterFreezeOnlyResendsFrozenBodyOnExplicitRetry() = runBlocking {
        assertSame(interrupted, runCatching { submit(initial, interruptAfterFreeze = true) }.exceptionOrNull())
        val restored = checkRebuiltState(sent = 0)
        assertEquals(303L, submit(restored, now = null))
        assertEquals(30, requests.single().getInt("durationSec"))
        assertEquals(303L, reload().result)
        assertNull(reload().pending)
    }

    @Test fun acceptedButNotSettledLinksExistingRecordWithoutAnotherCreate() = runBlocking {
        assertSame(settleFailure, runCatching { submit(initial, failSettlement = true) }.exceptionOrNull())
        val restored = checkRebuiltState(sent = 1)
        assertEquals(303L, submit(restored, now = null, matched = 303L))
        val settled = reload()
        assertEquals(9L, settled.version)
        assertNull(settled.active)
        assertNull(settled.pending)
        assertEquals(303L, settled.result)
        assertEquals(200.0, requireNotNull(settled.comparison), 0.0)
        assertEquals(1, requests.size)
    }
}
