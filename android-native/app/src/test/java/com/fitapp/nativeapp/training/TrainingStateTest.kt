package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TrainingStateTest {
    private val old = Workout("力量", 100L, listOf(Move(11, "深蹲", "leg", sets = listOf(Lift("30","8")))))
    private val completed = old.complete(0, 1100L)

    @Test fun confirmedTrashCanBeDequeuedAfterProtectionWithoutAnotherPost() = runBlocking {
        val first = json("abandonedAt" to 2100L, "session" to completed.snapshot())
        val other = json("abandonedAt" to 2200L, "session" to completed.snapshot())
        val queue = TrainingState(abandoned = listOf(first, other))
        val upload = AbandonedWorkoutUpload()
        var calls = 0
        upload.send(first) { calls++ }
        // A successful response arrived while a local write was forbidden.
        val resumed = TrainingState.decode(queue.encode())
        upload.send(resumed.abandoned.first()) { calls++ }
        assertEquals(1, calls)
        val updated = upload.removeAccepted(resumed)
        assertEquals(1, updated.abandoned.size)
        assertEquals(2200L, updated.abandoned.single().getLong("abandonedAt"))
        assertEquals(2, queue.abandoned.size)
        upload.clear()
        assertSame(resumed, upload.removeAccepted(resumed))
    }

    @Test fun differentHeadLoginOrFailedPostCannotUseAnOldReceipt() = runBlocking {
        val first = json("abandonedAt" to 2100L, "session" to completed.snapshot())
        val changed = json("abandonedAt" to 2100L, "session" to old.snapshot())
        val queue = TrainingState(abandoned = listOf(first))
        val reordered = queue.copy(abandoned = listOf(changed, first))
        val upload = AbandonedWorkoutUpload()
        upload.send(first) {}
        assertSame(reordered, upload.removeAccepted(reordered))
        assertSame(queue, AbandonedWorkoutUpload().removeAccepted(queue))
        val failed = runCatching { upload.send(changed) { throw java.io.IOException() } }
        assertTrue(failed.isFailure)
        assertSame(reordered, upload.removeAccepted(reordered))
        assertSame(queue, upload.removeAccepted(queue))
        var calls = 0
        upload.send(changed) { calls++ }
        assertEquals(1, calls)
        assertSame(first, upload.removeAccepted(reordered).abandoned.single())
    }

    @Test fun restoreNeverOverwritesAnExistingWorkoutAndDeduplicatesLostAcknowledgements() {
        val raw = json("abandonedAt" to 2100L, "session" to completed.snapshot())
        val queued = TrainingState(abandoned = listOf(raw))
        val restored = queued.restore(raw, 102100L)
        assertEquals(3, restored.active!!.seconds(103100L))
        assertEquals(1, restored.active!!.doneCount)
        assertTrue(restored.abandoned.isEmpty())
        assertTrue(runCatching { restored.restore(raw, 104100L) }.isFailure)
        assertTrue(runCatching { restored.freeze(103100L).restore(raw, 104100L) }.isFailure)
        val paused = completed.pauseAt(1200)
        assertEquals(paused, queued.restore(raw.put("session", paused.snapshot()), 90000L).active)
    }

    @Test fun malformedRestoreIsRejectedBeforeAnyWrite() {
        fun rejects(breakSnapshot: (Obj) -> Unit) {
            val session = completed.snapshot()
            breakSnapshot(session)
            val raw = json("abandonedAt" to 2100L, "session" to session)
            assertTrue(runCatching { TrainingState().restore(raw, 9000L) }.isFailure)
        }
        rejects { it.put("v", 1.1) }
        rejects { it.put("current", 1) }
        rejects { it.put("current", "0") }
        rejects { it.put("startedAt", 0L) }
        rejects { it.arr("blocks").getJSONObject(0).put("sets", Arr()) }
        rejects { it.arr("blocks").getJSONObject(0).arr("sets").getJSONObject(0).put("done", "true") }
        rejects { it.arr("blocks").getJSONObject(0).arr("sets").getJSONObject(0).remove("w") }
    }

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
