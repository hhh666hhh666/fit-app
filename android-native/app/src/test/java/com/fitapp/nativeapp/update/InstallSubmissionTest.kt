package com.fitapp.nativeapp.update

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class InstallSubmissionTest {
    private enum class Event { CANCEL, PAUSE }

    private class FakeInstaller {
        val job = Job()
        val attempt = InstallSubmission(job)
        val commits = AtomicInteger()
        private val original = InstalledApk(2, "0.1.2", "a".repeat(64), "b".repeat(64))
        private val task = InstallTask(
            UUID.randomUUID().toString(), UUID.randomUUID().toString(), "https://example.invalid/api",
            "e".repeat(64), "example.app",
            original, original.copy(versionCode = 3, versionName = "0.1.3", sha256 = "c".repeat(64)),
            "d".repeat(64), 3, 1000, 9,
        )
        var record = InstallRecord(1, InstallStage.PREPARING, task)
        val blocked get() = attempt.writing || protectsWrites(record)

        fun interrupt(event: Event) {
            when (event) {
                Event.CANCEL -> attempt.cancel()
                Event.PAUSE -> assertTrue(attempt.pause())
            }
        }

        suspend fun authorize(afterReview: () -> Unit = {}, afterMarker: () -> Unit = {}) {
            attempt.authorize(
                checkpoint = { job.ensureActive() },
                revalidate = { afterReview() },
                markCommitting = {
                    val marker = record.copy(stage = InstallStage.COMMITTING)
                    record = InstallCodec.decode(InstallCodec.encode(marker))
                    afterMarker()
                },
                canConfirm = { true },
            )
        }

        fun commit(duringCall: () -> Unit = {}) {
            attempt.commit {
                commits.incrementAndGet()
                duringCall()
            }
        }

        fun assertProtectedUntilSettled() {
            assertTrue(blocked)
            assertTrue(attempt.cancelRequested)
            assertNull(attempt.takePermission())
            val recovery = InstallRecovery()
            val own = OwnedSession(9, true, commits.get() != 0)
            val active = SessionSnapshot(listOf(own), own, null, false)
            val gone = SessionSnapshot(emptyList(), null, original, true)
            assertEquals(InstallDecision.WAIT, recovery.decide(record, null, 0, cancel = true, restarted = false))
            assertEquals(InstallDecision.ABANDON, recovery.decide(record, active, 1, cancel = true, restarted = false))
            assertEquals(InstallDecision.WAIT, recovery.decide(record, active, 2, terminalFailure = true))
            assertTrue(blocked)
            assertEquals(InstallDecision.FINISH, recovery.decide(record, gone, 3, terminalFailure = true))
            record = InstallRecord(record.generation, InstallStage.IDLE, null)
            assertFalse(blocked)
        }
    }

    @Test fun interruptionAfterReviewPreventsMarkerAndSubmit() = runBlocking {
        for (event in Event.entries) with(FakeInstaller()) {
            try {
                authorize(afterReview = { interrupt(event) })
                fail("Cancelled approval should stop")
            } catch (_: CancellationException) {
                attempt.writerFinished(false)
            }
            assertEquals(InstallStage.PREPARING, record.stage)
            assertFalse(blocked)
            assertThrows(CancellationException::class.java) { commit() }
            assertEquals(0, commits.get())
        }
    }

    @Test fun interruptionDuringDurableMarkerPreventsSubmitButKeepsProtection() = runBlocking {
        for (event in Event.entries) with(FakeInstaller()) {
            try {
                authorize(afterMarker = { interrupt(event) })
                fail("The marker does not authorize commit")
            } catch (_: CancellationException) {
                attempt.writerFinished(false)
            }
            assertThrows(CancellationException::class.java) { commit() }
            assertEquals(0, commits.get())
            assertProtectedUntilSettled()
        }
    }

    @Test fun cancellationAfterLastIoCheckpointStillWinsBeforeCommit() = runBlocking {
        for (event in Event.entries) with(FakeInstaller()) {
            authorize()
            val checked = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            // An already-running IO continuation can still execute its next line
            // even after Main cancels the writer. Exercise precisely that gap.
            val io = async(Dispatchers.IO) {
                job.ensureActive()
                checked.complete(Unit)
                proceed.await()
                assertThrows(CancellationException::class.java) { commit() }
            }
            try {
                withTimeout(5_000) { checked.await() }
                interrupt(event)
            } finally {
                proceed.complete(Unit)
            }
            io.await()
            attempt.writerFinished(false)
            assertTrue(job.isCancelled)
            assertEquals(0, commits.get())
            assertProtectedUntilSettled()
        }
    }

    @Test fun mainNeverWaitsOnBinderAndLaterCancellationCannotResubmit() = runBlocking {
        for (event in Event.entries) with(FakeInstaller()) {
            authorize()
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val io = async(Dispatchers.IO) {
                commit {
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                withTimeout(5_000) { entered.await() }
                interrupt(event)
                assertTrue(job.isActive)
                assertTrue(blocked)
                assertThrows(CancellationException::class.java) { commit() }
            } finally {
                release.countDown()
            }
            io.await()
            attempt.writerFinished(true)
            assertEquals(1, commits.get())
            assertProtectedUntilSettled()
        }
    }

    @Test fun cancellationAfterReturnSuppressesConfirmationUntilReconciled() = runBlocking {
        for (event in Event.entries) with(FakeInstaller()) {
            authorize()
            commit()
            attempt.writerFinished(true)
            interrupt(event)
            assertThrows(CancellationException::class.java) { commit() }
            assertEquals(1, commits.get())
            assertProtectedUntilSettled()
        }
    }

    @Test fun failureAfterBinderEntryDoesNotGiveBackTheRightToSubmit() = runBlocking {
        with(FakeInstaller()) {
            authorize()
            assertThrows(IllegalStateException::class.java) { commit { error("Binder failed") } }
            attempt.writerFinished(false)
            assertThrows(CancellationException::class.java) { commit() }
            assertEquals(1, commits.get())
            assertProtectedUntilSettled()
        }
    }

    @Test fun systemPagePauseDoesNotCancelAndRestoredSessionCannotSubmit() = runBlocking {
        with(FakeInstaller()) {
            authorize()
            commit()
            attempt.writerFinished(true)
            assertTrue(attempt.takePermission()?.invoke() == true)
            assertNull(attempt.takePermission())
            assertFalse(attempt.pause())
            assertFalse(attempt.cancelRequested)
            assertTrue(blocked)
            assertThrows(CancellationException::class.java) { InstallSubmission().commit { commits.incrementAndGet() } }
            assertEquals(1, commits.get())
        }
    }
}
