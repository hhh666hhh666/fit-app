package com.fitapp.nativeapp.update

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
internal class InstallGuardEvidenceTest(
    private val start: Start, private val fault: Fault,
) : InstallGuardFixture() {
    enum class Start(val blocked: Boolean) {
        FIRST_IDLE(false), SETTLED_IDLE(false), BEFORE_ID(false), PREPARING(false),
        COMMITTING(true), PRESENTED(true), CONFLICT(true), EMPTY(true), TRUNCATED(true),
    }

    enum class Fault { THROW, TIMEOUT }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} / {1}")
        fun inputs() = Start.entries.flatMap { start -> Fault.entries.map { arrayOf<Any>(start, it) } }
    }

    private val initial = when (start) {
        Start.FIRST_IDLE -> idle.copy(generation = 0)
        Start.SETTLED_IDLE -> idle
        Start.BEFORE_ID -> preparing.copy(task = task.copy(installerId = null))
        Start.PREPARING -> preparing
        Start.COMMITTING -> preparing.copy(stage = InstallStage.COMMITTING)
        Start.PRESENTED -> preparing.copy(stage = InstallStage.PRESENTED)
        Start.CONFLICT -> preparing.copy(stage = InstallStage.CONFLICT)
        Start.EMPTY, Start.TRUNCATED -> null
    }

    private inner class LookupDevice : TestDevice(initial, truncated = start == Start.TRUNCATED) {
        var failure: Fault? = null
        var trusted = true
        var job: Job? = null
        val calls = mutableListOf<Pair<Fault?, Boolean>>()
        var returned = 0

        override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
            calls += failure to terminalFailure
            job = currentCoroutineContext().job
            when (failure) {
                Fault.THROW -> throw IOException("system lookup failed")
                Fault.TIMEOUT -> withContext(NonCancellable) { delay(3_250) }
                null -> Unit
            }
            val view = sessions(record, terminalFailure)
            returned++
            return view.withOriginal(record, trusted)
        }
    }

    @Test fun queryFaultAndStableRecovery() = runTest {
        val device = LookupDevice()
        val f = GuardRun(this, device)
        fun query(failure: Fault? = null) {
            device.failure = failure
            f.checkAgain()
        }
        fun assertUnchanged() {
            f.assertState(initial?.stage, start.blocked)
            assertTrue(device.writes.isEmpty())
            assertEquals(initial, device.readRecord())
        }

        runCurrent()
        assertUnchanged()
        query(fault)
        assertEquals(listOf(fault to false), device.calls)
        if (fault == Fault.TIMEOUT) {
            f.tick(2_999)
            val job = requireNotNull(device.job)
            assertTrue(job.isActive)
            f.tick(1)
            assertTrue(job.isCancelled)
            assertFalse(job.isCompleted)
            assertUnchanged()
            query(fault)
            assertEquals(1, device.calls.size)
            f.tick(250)
            assertTrue(job.isCompleted)
            assertEquals(1, device.returned)
        } else {
            assertEquals(0, device.returned)
        }
        assertUnchanged()
        repeat(2) { f.flush() }
        assertEquals(if (start.blocked) 0 else 1, f.requests)
        assertEquals(f.requests, f.changes)
        assertEquals(if (start.blocked) 1 else 0, f.queue.abandoned.size)

        // Unknown evidence needs a trusted package even after two empty session reads.
        if (initial == null || initial.stage == InstallStage.CONFLICT) {
            device.trusted = false
            query()
            f.tick(1_001)
            query()
            assertUnchanged()
            device.trusted = true
        }
        f.tick(1_000)
        query()
        assertUnchanged()
        if (initial?.stage != InstallStage.IDLE) {
            // A failed query discards the previous sample. The next success starts a new interval.
            f.tick(750)
            query(Fault.THROW)
            f.tick(500)
            query()
            assertUnchanged()
            f.tick(999)
            query()
            assertUnchanged()
            f.flush()
            assertEquals(if (start.blocked) 0 else 1, f.requests)
            f.tick(1)
            query()
        }
        f.assertState(InstallStage.IDLE, false)
        val expected = idle.copy(generation = initial?.generation ?: 0)
        assertEquals(expected, device.readRecord())
        f.flush()
        query()
        f.flush()
        assertEquals(1, f.requests)
        assertEquals(1, f.changes)
        assertTrue(f.queue.abandoned.isEmpty())
        assertEquals(if (initial?.stage == InstallStage.IDLE) emptyList() else listOf(expected), device.writes)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class InstallGuardRetiringSessionTest : InstallGuardFixture() {
    private val openSession = OwnedSession(71, owned = true, sealed = false, committed = false)
    private val retiring = openSession.copy(sealed = true)

    private inner class RetiringDevice : TestDevice(preparing) {
        val failureFlags = mutableListOf<Boolean>()
        val returned = mutableListOf<SessionSnapshot>()
        val abandoned = mutableListOf<Pair<InstallRecord, OwnedSession>>()

        override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
            failureFlags += terminalFailure
            val view = when (failureFlags.size) {
                1 -> sessions(record, terminalFailure, listOf(openSession), openSession)
                2 -> sessions(record, terminalFailure, listOf(retiring), null)
                else -> sessions(record, terminalFailure)
            }
            return view.withOriginal(record).also { returned += it }
        }

        override suspend fun abandon(record: InstallRecord, expected: OwnedSession): AbandonResult {
            abandoned += record to expected
            return AbandonResult.ABANDONED
        }
    }

    @Test fun aSuccessfullyAbandonedSessionVanishesBeforeIdLookup() = runTest {
        val device = RetiringDevice()
        val f = GuardRun(this, device)
        f.checkAgain()
        assertEquals(listOf(preparing to openSession), device.abandoned)

        // JVM Android stubs take the pre-29 recheck path. Advance past its delay.
        f.tick(2_000)
        f.checkAgain()
        assertEquals(listOf(false, true), device.failureFlags)
        assertEquals(listOf(71, 71), device.lookups)
        assertEquals(listOf(retiring), device.returned.last().all)
        assertNull(device.returned.last().byId)
        device.returned.forEach {
            assertNull(it.installed)
            assertFalse(it.trustedSource)
        }
        f.assertState(InstallStage.PREPARING, false)
        assertTrue(device.writes.isEmpty())
        assertEquals(preparing, device.readRecord())

        f.checkAgain()
        f.assertState(InstallStage.IDLE, false)
        assertEquals(original, device.returned.last().installed)
        assertEquals(listOf(preparing to openSession), device.abandoned)
        assertEquals(listOf(idle), device.writes)
        assertEquals(idle, device.readRecord())
    }
}
