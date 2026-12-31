package com.fitapp.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CircuitHintTest {
    private fun move(name: String, circuit: Int?, vararg done: Boolean) = Move(
        id = null,
        name = name,
        muscle = "chest",
        circuit = circuit,
        sets = done.map { Lift(done = it) }
    )

    private fun workout(blocks: List<Move>, current: Int = 0) = Workout(
        title = "测试训练",
        startedAt = 1_000L,
        blocks = blocks,
        current = current
    )

    @Test
    fun plainMoveReturnsNull() {
        val state = workout(listOf(move("普通", null, false), move("甲", 1, false)), current = 0)
        assertNull(state.circuitHint())
    }

    @Test
    fun roundFirstAndActionOrderWithinSameRound() {
        val state = workout(
            listOf(
                move("甲", 1, false, false, false),
                move("乙", 1, false, false, false),
                move("丙", 1, false, false)
            ),
            current = 0
        )
        assertEquals("循环 A · 第 1/3 轮 · 下一组 乙 第 1 组", state.circuitHint())

        val wrapped = workout(
            listOf(
                move("甲", 1, true, false, false),
                move("乙", 1, true, false, false),
                move("丙", 1, false, false)
            ),
            current = 2
        )
        assertEquals("循环 A · 第 1/3 轮 · 下一组 甲 第 2 组", wrapped.circuitHint())
    }

    @Test
    fun skipsDoneMissingAndIsolatesOtherCircuits() {
        val state = workout(
            listOf(
                move("甲", 1, false),
                move("普", null, false, false, false, false),
                move("他", 2, false, false, false, false, false),
                move("乙", 1, true),
                move("丙", 1, true, false, false)
            ),
            current = 0
        )
        assertEquals("循环 A · 第 1/3 轮 · 下一组 丙 第 2 组", state.circuitHint())
        assertEquals("循环 B · 第 1/5 轮 · 下一组 他 第 2 组", state.copy(current = 2).circuitHint())
    }

    @Test
    fun otherMovePendingShowsTurnPrompt() {
        val state = workout(
            listOf(
                move("甲", 1, true, false, false),
                move("乙", 1, false, false, false)
            ),
            current = 0
        )
        assertEquals("循环 A · 轮到 乙 第 1 组", state.circuitHint())
        assertEquals(1 to 0, state.next())
        assertEquals("循环 A · 第 1/3 轮 · 下一组 甲 第 2 组", state.circuitHint(1))
    }

    @Test
    fun lastPendingAndAllDoneShowCompletedTail() {
        val lastPending = workout(
            listOf(
                move("甲", 1, true, true, false),
                move("乙", 1, true, true)
            ),
            current = 0
        )
        assertEquals("循环 A · 第 3/3 轮 · 循环已走完", lastPending.circuitHint())

        val allDone = workout(
            listOf(
                move("甲", 1, true, true, true),
                move("乙", 1, true, true)
            ),
            current = 1
        )
        assertEquals("循环 A · 第 2/3 轮 · 循环已走完", allDone.circuitHint())
    }

    @Test
    fun pausedWorkoutKeepsSameHint() {
        val active = workout(
            listOf(move("甲", 1, false, false), move("乙", 1, false, false)),
            current = 0
        ).pauseAt(2_000L)
        assertEquals("循环 A · 第 1/2 轮 · 下一组 乙 第 1 组", active.circuitHint())

        val waiting = workout(
            listOf(move("甲", 1, true, false), move("乙", 1, false, false)),
            current = 0
        ).pauseAt(2_000L)
        assertEquals("循环 A · 轮到 乙 第 1 组", waiting.circuitHint())
    }
}
