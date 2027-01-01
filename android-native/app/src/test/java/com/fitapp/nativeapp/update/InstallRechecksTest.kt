package com.fitapp.nativeapp.update

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Test

class InstallRechecksTest {
    @Test fun resumeQueuedDuringLegacyAbandonCannotRunBeforeTheNextPoll() = runBlocking {
        for (sdk in 26..28) {
            var now = 100L
            val queue = InstallRechecks(this) { now }
            queue.request()
            queue.awaitRequest { true }
            // The first lookup is in flight when the app leaves and resumes.
            queue.pause()
            queue.request()
            queue.abandoned(InstallStage.PREPARING, sdk)
            queue.schedule(30_000)
            val next = async(start = CoroutineStart.UNDISPATCHED) { queue.awaitRequest { true } }
            assertFalse(next.isCompleted)
            now += 200L
            queue.pause()
            queue.request()
            yield()
            assertFalse(next.isCompleted)
            now += 1_800L
            queue.request()
            withTimeout(1_000) { next.await() }
        }
    }

    @Test fun legacyPollFiresWithoutAnotherUserRequestAfterCoalescing() = runBlocking {
        var now = 0L
        val queue = InstallRechecks(this) { now }
        queue.request()
        queue.abandoned(InstallStage.PREPARING, 28)
        now = 1_990
        val next = async(start = CoroutineStart.UNDISPATCHED) { queue.awaitRequest { true } }
        assertFalse(next.isCompleted)
        now = 2_000
        withTimeout(1_000) { next.await() }
    }

    @Test fun modernAndPossiblySubmittedTasksAlwaysRecheckImmediately() = runBlocking {
        for (sdk in listOf(26, 28, 29, 34)) {
            for (stage in listOf(InstallStage.PREPARING, InstallStage.COMMITTING, InstallStage.PRESENTED)) {
                if (stage == InstallStage.PREPARING && sdk < 29) continue
                val queue = InstallRechecks(this) { 0L }
                queue.abandoned(stage, sdk)
                withTimeout(1_000) { queue.awaitRequest { true } }
            }
        }
    }
}
