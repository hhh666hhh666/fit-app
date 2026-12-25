package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class WorkoutClockRestoreTest {
    private val start = 10_000L
    private val press = Move(1, "卧推", "chest", sets = listOf(Lift("20", "5"), Lift("20", "5")))
    private val row = Move(2, "划船", "back", sets = listOf(Lift("30", "8")))
    private val initial = TrainingState(active = Workout("推拉", start, listOf(press, row)))

    private fun TrainingState.reopenAfter(change: Workout.() -> Workout): TrainingState =
        TrainingState.decode(update(requireNotNull(active).change()).encode())

    @Test fun pausesAcrossSetsAndMovesSurviveRebuildAndAreExcludedFromSubmission() {
        val first = initial.reopenAfter { complete(0, start + 20_000).pauseAt(start + 30_000) }
        val paused = requireNotNull(first.active)
        assertTrue(paused.paused)
        assertEquals(30, paused.seconds(start + 75_000))
        val second = first.reopenAfter {
            pauseAt(start + 80_000).complete(1, start + 100_000).pauseAt(start + 105_000)
        }
        assertEquals(1, requireNotNull(second.active).current)
        val third = second.reopenAfter {
            pauseAt(start + 165_000).complete(0, start + 180_000).pauseAt(start + 190_000)
        }
        val resumed = third.reopenAfter { pauseAt(start + 220_000) }
        val body = requireNotNull(resumed.freeze(start + 230_000).pending).getJSONObject("body")
        // 总计 230 秒，暂停 50、60、30 秒。最后一次暂停只影响总时长。
        assertEquals(90, body.getInt("durationSec"))
        val durations = body.arr("blocks").objects().map { block ->
            block.arr("sets").objects().map { it.getInt("durationSec") }
        }
        assertEquals(listOf(listOf(20, 30), listOf(20)), durations)
    }

    @Test fun rollbackDuringPauseNeverAddsTimeOrProducesNegativeDurations() {
        val paused = initial.reopenAfter { complete(0, start + 20_000).pauseAt(start + 40_000) }
        val resumed = paused.reopenAfter { pauseAt(start + 25_000) }
        val workout = requireNotNull(resumed.active)
        assertFalse(workout.paused)
        assertEquals(60, workout.seconds(start + 60_000))
        val completed = resumed.reopenAfter { complete(1, start + 10_000) }
        val body = requireNotNull(completed.freeze(start - 1_000).pending).getJSONObject("body")
        assertEquals(0, body.getInt("durationSec"))
        val sets = body.arr("blocks").objects().single().arr("sets").objects()
        assertEquals(listOf(20, 0), sets.map { it.getInt("durationSec") })
    }
}
