package com.fitapp.nativeapp

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class CounterMidnightTest {
    private val midnight = LocalDateTime.of(2027, 1, 1, 0, 0)

    private fun start(at: LocalDateTime) = Eating(
        at.toLocalDate().toString(), mealClock(at.toLocalTime()), mealByClock(at.toLocalTime()),
        foods = listOf(
            CountFood(json("id" to 11, "name" to "燕麦饼"), count = 3, unit = "片"),
            CountFood(json("name" to "饭团", "kcal" to 180, "protein" to 4, "carb" to 34, "fat" to 3),
                count = 2, unit = "个")
        )
    )

    private fun Eating.reopen() = Eating.restore(requireNotNull(draft()))

    @Test fun unfinishedPortionsFromBeforeMidnightKeepOriginalTimestampThroughTwoRestores() {
        val started = start(midnight.minusMinutes(1))
        assertFalse(started.foods[0].savePortion)
        val partial = started.replace(0, started.foods[0].copy(piece = 25.0, savePortion = true)).reopen()
        assertTrue(partial.foods[0].savePortion)
        assertNull(partial.foods[1].piece)
        assertThrows(IllegalArgumentException::class.java) { partial.request() }

        val ready = partial.replace(1, partial.foods[1].copy(piece = 100.0)).copy(meal = "dinner").reopen()
        val batch = ready.request()
        assertEquals("2026-12-31", batch.getString("date"))
        assertEquals("23:59", batch.getString("time"))
        assertEquals("dinner", batch.getString("meal"))
        assertEquals(listOf(75.0, 200.0), batch.arr("items").objects().map { it.getDouble("grams") })
        assertEquals(listOf(11L), ready.counted.filter { it.canSave && it.savePortion }.map { it.id })
    }

    @Test fun newSessionAtMidnightRetainsItsOwnDayAndOptOutAfterPendingReview() {
        val started = start(midnight)
        val ready = started.replace(0, started.foods[0].copy(piece = 25.0, savePortion = false))
            .replace(1, started.foods[1].copy(piece = 100.0))
        val pending = ready.copy(pending = true).reopen()
        assertThrows(IllegalArgumentException::class.java) { pending.request() }

        // “确认还未记入”只解除待核对，不能重置用户取消的常用份选项。
        val resumed = pending.copy(pending = false).reopen()
        val batch = resumed.request()
        assertEquals("2027-01-01", batch.getString("date"))
        assertEquals("00:00", batch.getString("time"))
        assertEquals("snack", batch.getString("meal"))
        assertTrue(resumed.foods[0].canSave)
        assertFalse(resumed.foods[0].savePortion)
    }
}
