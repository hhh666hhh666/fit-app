package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class WorkoutTest {
    private val lift = Lift("20", "5")
    private val press = Move(1, "卧推", "chest", sets = List(3) { lift })
    private val row = press.copy(id = 2, name = "划船", muscle = "back", sets = List(2) { lift })
    private val start = 1000L
    private val base = Workout("推拉", start, listOf(press, row))

    @Test fun pauseIntervalsSurviveRecreation() {
        val first = base.complete(0, start + 30_000).pauseAt(start + 40_000)
        val restored = Workout.read(Obj(first.snapshot().toString()))
        assertEquals(40, restored.seconds(start + 60_000))
        val result = restored.pauseAt(start + 70_000).complete(1, start + 100_000)
        assertEquals(30, result.block.sets[0].seconds)
        assertEquals(40, result.block.sets[1].seconds)
        assertEquals(70, result.seconds(start + 100_000))
        assertEquals(0, result.seconds(0))
        assertEquals(0, result.complete(2, 0).blocks[0].sets[2].seconds)
    }

    @Test fun circuitsBlockSkipping() {
        var w = base.copy(blocks = base.blocks.map { it.copy(circuit = 1) })
        val order = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1, 0 to 2)
        order.forEachIndexed { i, pair ->
            assertEquals(pair, w.next())
            assertEquals(pair.first, w.current)
            assertTrue(runCatching { w.complete(pair.second + 1, start) }.isFailure)
            w = w.complete(pair.second, start + i * 1000L)
        }
        assertNull(w.next())
        val undone = w.copy(current = 0).undo(1)
        assertEquals(1, undone.blocks[0].completed)
        assertEquals(2, undone.blocks[1].completed)
        assertEquals(0 to 1, undone.next())
    }

    @Test fun independentMovesAndServerPayload() {
        val stairs = Move(3, "爬楼", "cardio", "floors", sets = listOf(Lift(floors = "10")))
        val w = base.copy(blocks = listOf(row, stairs)).complete(0, 2000).complete(1, 3000)
        assertEquals(200.0, w.volume, 0.01)
        assertEquals(1, w.payload(4000).arr("blocks").length())
        val finished = w.complete(0, 5000)
        assertEquals(10, finished.floors)
        val submitted = finished.payload(5000)
        assertTrue(submitted.isNull("calories"))
        assertEquals(0, finished.copy(kcal = "0").payload(5000).getInt("calories"))
        val s = submitted.arr("blocks").getJSONObject(1).arr("sets").getJSONObject(0)
        assertEquals(10, s.getInt("floors"))
        assertEquals(0, s.getInt("weight"))
        assertEquals(1, s.getInt("reps"))
        assertEquals(2, s.getInt("durationSec"))
        assertTrue(runCatching { base.payload(2000) }.isFailure)
    }

    @Test fun editingKeepsCompletedInputAndCurrentIdentity() {
        val w = base.complete(0, 2000)
        val others = listOf(row.copy(sourceIndex = 1))
        assertTrue(runCatching { w.edit("新", others) }.isFailure)
        val changed = w.block.copy(sourceIndex = 0, sets = listOf(w.block.sets[0], Lift("6.", "")))
        val result = w.edit("新", others + changed)
        assertEquals(1, result.current)
        assertEquals("6.", result.block.sets[1].weight)
        assertEquals(1, result.block.sets[0].seconds)
        assertEquals(3, press.sets.size)
        val sparse = listOf(7, null, 4, 7).map { press.copy(circuit = it) }.renumber()
        assertEquals(listOf(1, null, 2, 1), sparse.map { it.circuit })
    }

    @Test fun historySnapshotAcceptsOmittedOptionalFieldsOnly() {
        val snap = base.snapshot().apply { remove("calories"); remove("pauses") }
        val b = snap.getJSONArray("blocks").getJSONObject(0)
        b.remove("metric")
        b.remove("circuitNo")
        b.getJSONArray("sets").getJSONObject(0).remove("f")
        assertEquals(base, Workout.read(snap))
        assertTrue(runCatching { Workout.read(snap.put("v", 2)) }.isFailure)
    }
}
