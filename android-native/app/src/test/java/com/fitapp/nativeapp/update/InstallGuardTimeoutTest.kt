package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.AbandonedWorkoutUpload
import com.fitapp.nativeapp.TrainingState
import com.fitapp.nativeapp.flush
import com.fitapp.nativeapp.json
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class InstallGuardTimeoutTest {
    @get:Rule val folder = TemporaryFolder()
    private val original = InstalledApk(1, "0.1.1", "a".repeat(64), "b".repeat(64))
    private val middle = original.copy(versionCode = 2, versionName = "0.1.2", sha256 = "c".repeat(64))
    private val target = original.copy(versionCode = 4, versionName = "0.1.4", sha256 = "d".repeat(64))
    private val task = InstallTask(
        UUID.randomUUID().toString(), UUID.randomUUID().toString(), "https://example.invalid/api",
        "e".repeat(64), "example.app", original, target, "f".repeat(64), 3, 1000, 71,
    )
    private val preparing = InstallRecord(4, InstallStage.PREPARING, task)

    // The IO call outlives cancellation, as a blocking package-manager call can.
    // Both session reads have finished before the installed identity is delayed.
    private inner class Device(val late: InstalledApk?) : InstallDevice {
        private val file = folder.newFile().apply { writeBytes(InstallCodec.encode(preparing)) }
        var reliable = false
        var query: Job? = null
        var calls = 0
        val writes = mutableListOf<InstallRecord>()

        override val packageName = task.applicationId
        override fun readRecord() = InstallCodec.decode(file.readBytes())
        override fun writeRecord(record: InstallRecord) {
            file.writeBytes(InstallCodec.encode(record))
            writes.add(record)
        }

        override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
            val sessions = SessionSnapshot.read(record, terminalFailure, emptyList()) { id ->
                check(id == task.installerId)
                null
            }
            calls++
            if (calls == 1) {
                query = currentCoroutineContext().job
                withContext(NonCancellable) { delay(3_250) }
                return sessions.copy(installed = late ?: throw IOException("package unavailable"))
            }
            if (!reliable) throw IOException("lookup failed")
            return sessions.copy(installed = original, trustedSource = true)
        }

        override fun verifiedRepair(record: InstallRecord) = error("unexpected repair")
        override suspend fun abandon(record: InstallRecord, expected: OwnedSession) = error("unexpected abandon")
        override fun canInstall() = error("unexpected permission check")
        override fun settings() = error("unexpected settings")
        override fun verify(file: File, update: UpdateManifest) = error("unexpected verification")
        override fun installed() = error("unexpected install")
        override fun create(update: UpdateManifest) = error("unexpected create")
        override suspend fun submit(
            record: InstallRecord, file: File, update: UpdateManifest,
            submission: InstallSubmission, authorize: suspend () -> Unit,
        ) = error("unexpected submit")
    }

    private inner class Fixture(val test: TestScope, late: InstalledApk?) {
        val device = Device(late)
        val guard = InstallGuard(device, true, test.backgroundScope, StandardTestDispatcher(test.testScheduler)) {
            test.currentTime
        }
        val upload = AbandonedWorkoutUpload()
        val item = json("abandonedAt" to 2000L, "session" to json("startedAt" to 1000L))
        var queue = TrainingState(abandoned = listOf(item))
        var requests = 0
        var changes = 0

        suspend fun flush(onRequest: suspend () -> Unit = {}) = upload.flush(
            guard, isCurrent = { true }, read = { queue },
            post = {
                requests++
                assertSame(item, it)
                onRequest()
            },
            change = {
                changes++
                queue = it(queue)
            },
        )

        fun tick(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun checkAgain() {
            guard.recheck()
            test.runCurrent()
        }

        fun assertState(stage: InstallStage, blocked: Boolean) {
            assertEquals(stage, device.readRecord().stage)
            assertEquals(blocked, guard.blocked)
            assertEquals(stage != InstallStage.IDLE, guard.pending)
        }

        suspend fun timeout() {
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

        suspend fun assertProtected() {
            assertState(InstallStage.CONFLICT, true)
            flush()
            assertEquals(0, requests)
            assertEquals(0, changes)
            assertSame(item, queue.abandoned.single())
        }
    }

    @Test fun lateContradictionPersistsAcrossFaultsAndFlushesOnlyAfterStableRecovery() = runTest {
        val f = Fixture(this, middle)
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
        val f = Fixture(this, middle)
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
        val f = Fixture(this, original)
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
            val f = Fixture(this, late)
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
            val f = Fixture(this, middle)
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
