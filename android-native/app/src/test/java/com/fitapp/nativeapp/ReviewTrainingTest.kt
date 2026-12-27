package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ReviewTrainingTest {
    @Test fun zeroResistanceDoesNotProveBodyweight() {
        assertEquals("0 kg × 12", Lift("0", "12").recordText())
    }

    @Test fun prefillDoesNotChangeTheOrderOrSkipTheEarlyFinishWarning() {
        val a = Move(null, "卧推", "chest", circuit = 1, sets = listOf(Lift("20", "5")))
        val b = Move(null, "划船", "back", circuit = 1, sets = listOf(Lift("18", "8")))
        val w = Workout("测试", 1000, listOf(a, b), current = 1)
        assertFalse(w.allSetsDone)
        assertTrue(runCatching { w.complete(0, 2000) }.isFailure)
        val next = w.copy(current = 0).complete(0, 3000)
        assertEquals("18", next.block.sets.single().weight)
        assertFalse(next.allSetsDone)
        assertTrue(next.complete(0, 4000).allSetsDone)
    }

    @Test fun undoKeepsRestoredNonSequentialSetsInTheirOriginalSlots() {
        val first = Lift("20", "5", done = true)
        val pending = Lift("21", "7")
        val last = Lift("18", "9", done = true)
        val move = Move(null, "卧推", "chest", sets = listOf(first, last))
        val deletion = RemovedSet(1, pending, completedBefore = 2)
        assertEquals(listOf(first, pending, last), deletion.restore(move).sets)
    }

    @Test fun undoDoesNotOverwriteChangesOrMoveACompletedSetBehindPendingInput() {
        val pending = Lift("21", "7")
        val done = Lift("20", "5", done = true, at = 2000L)
        val edited = Lift("23", "10")
        val move = Move(null, "卧推", "chest", sets = listOf(done, edited))
        val deletion = RemovedSet(0, pending, completedBefore = 0)
        val restored = deletion.restore(move)
        assertEquals(listOf(done, pending, edited), restored.sets)
        assertEquals(0 to 1, Workout("测试", 1000L, listOf(restored)).next())
    }
}
