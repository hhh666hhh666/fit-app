package com.fitapp.nativeapp.update

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
internal class InstallGuardTimeoutTest : InstallGuardFixture() {
    private val middle = original.copy(versionCode = 2, versionName = "0.1.2", sha256 = "c".repeat(64))

    // The IO call outlives cancellation, as a blocking package-manager call can.
    // Both session reads have finished before the installed identity is delayed.
    private inner class DelayedPackage(val late: InstalledApk?) : TestDevice(preparing) {
        var reliable = false
        var query: Job? = null
        var calls = 0

        override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
            val sessions = sessions(record, terminalFailure)
            calls++
            if (calls == 1) {
                query = currentCoroutineContext().job
                withContext(NonCancellable) { delay(3_250) }
                return sessions.copy(installed = late ?: throw IOException("package unavailable"))
            }
            if (!reliable) throw IOException("lookup failed")
            return sessions.copy(installed = original, trustedSource = true)
        }
    }

    private fun lateLookup(scope: TestScope, late: InstalledApk?) = GuardRun(scope, DelayedPackage(late))

    private suspend fun GuardRun<DelayedPackage>.timeout() {
        checkAgain()
        tick(2_999)
        val job = requireNotNull(device.query)
        assertTrue(job.isActive)
        tick(1)
        assertTrue(job.isCancelled)
        assertFalse(job.isCompleted)
        assertTrue(device.writes.isEmpty())
        assertState(InstallStage.PREPARING, false)
        val denied = runCatching {
            guard.install(folder.newFile(), SignedVectors.first, task.source, task.session, { true }) {
                fail("must not revalidate a second install")
            }
        }.exceptionOrNull()
        assertTrue(denied is UpdateException && denied.message.orEmpty().contains("核对上次安装"))
    }

    private suspend fun GuardRun<DelayedPackage>.assertProtected() {
        assertState(InstallStage.CONFLICT, true)
        flush()
        assertEquals(0, requests)
        assertEquals(0, changes)
        assertSame(item, queue.abandoned.single())
    }

    @Test fun lateContradictionPersistsAcrossFaultsAndFlushesOnlyAfterStableRecovery() = runTest {
        val f = lateLookup(this, middle)
        f.timeout()
        f.tick(250)
        assertTrue(requireNotNull(f.device.query).isCompleted)
        f.assertProtected()
        assertEquals(preparing.copy(stage = InstallStage.CONFLICT), f.device.readRecord())
        assertEquals(2, f.device.calls) // automatic recheck threw
        f.checkAgain()
        assertEquals(3, f.device.calls)
        f.assertProtected()

        f.device.reliable = true
        f.checkAgain()
        f.assertProtected()
        f.tick(999)
        f.checkAgain()
        f.assertProtected()
        f.tick(1)
        f.checkAgain()
        f.assertState(InstallStage.IDLE, false)
        assertEquals(InstallRecord(preparing.generation, InstallStage.IDLE, null), f.device.readRecord())
        repeat(2) { f.flush() }
        assertEquals(1, f.requests)
        assertEquals(1, f.changes)
        assertTrue(f.queue.abandoned.isEmpty())
    }

    @Test fun acknowledgementDuringProtectionIsDequeuedAfterRecoveryWithoutAnotherPost() = runTest {
        val f = lateLookup(this, middle)
        f.timeout()
        val response = CompletableDeferred<Unit>()
        val inFlight = launch { f.flush { response.await() } }
        runCurrent()
        assertEquals(1, f.requests)
        f.tick(250)
        f.assertState(InstallStage.CONFLICT, true)
        response.complete(Unit)
        inFlight.join()
        assertEquals(0, f.changes)
        assertSame(f.item, f.queue.abandoned.single())
        f.device.reliable = true
        f.checkAgain()
        f.tick(1_000)
        f.checkAgain()
        f.assertState(InstallStage.IDLE, false)
        f.flush()
        assertEquals(1, f.requests)
        assertEquals(1, f.changes)
        assertTrue(f.queue.abandoned.isEmpty())
    }

    @Test fun lateOriginalCannotCountAsTheFirstStableSample() = runTest {
        val f = lateLookup(this, original)
        f.timeout()
        f.tick(250)
        f.assertState(InstallStage.PREPARING, false)
        f.device.reliable = true
        f.tick(1_000)
        f.checkAgain()
        f.assertState(InstallStage.PREPARING, false)
        assertTrue(f.device.writes.isEmpty())
        f.tick(1_000)
        f.checkAgain()
        f.assertState(InstallStage.IDLE, false)
    }

    @Test fun lateTargetAndFailedLookupLeaveAnUnsubmittedTaskWritableButPending() = runTest {
        for (late in listOf(target, null)) {
            val f = lateLookup(this, late)
            f.timeout()
            f.tick(250)
            f.checkAgain()
            f.assertState(InstallStage.PREPARING, false)
            assertTrue(f.device.writes.isEmpty())
            f.flush()
            assertEquals(1, f.requests)
        }
    }

    @Test fun aLateConflictCannotProtectAReplacementRecord() = runTest {
        val newer = preparing.copy(generation = 5, task = task.copy(id = UUID.randomUUID().toString()))
        for (next in listOf(newer, preparing.copy())) {
            val f = lateLookup(this, middle)
            f.timeout()
            // Replace both copies, including an equal reloaded record. Never add a production setter.
            f.device.writeRecord(next)
            InstallGuard::class.java.getDeclaredField("record").apply {
                isAccessible = true
                set(f.guard, next)
            }
            f.tick(250)
            assertEquals(listOf(next), f.device.writes)
            assertEquals(next, f.device.readRecord())
            f.assertState(InstallStage.PREPARING, false)
        }
    }
}
