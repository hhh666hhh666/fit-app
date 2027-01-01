package com.fitapp.nativeapp.update

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class UpdateChecksTest {
    @Test fun concurrentForegroundEventsCannotDoubleReplayOrCrossSessions() = runBlocking {
        val replay = ForegroundReplay()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val starting = launch(start = CoroutineStart.UNDISPATCHED) {
            replay.resume(1, recover = { events.add("restore-1"); release.await() }, flush = { fail() })
        }
        replay.resume(1, recover = { fail() }, flush = { fail() })
        replay.resume(2, recover = { events.add("restore-2") }, flush = { fail() })
        release.complete(Unit)
        starting.join()
        replay.resume(2, recover = { fail() }, flush = { events.add("flush-2") })
        assertEquals(listOf("restore-1", "restore-2", "flush-2"), events)
    }

    @Test fun failedReadDoesNotMarkSessionRecovered() = runBlocking {
        val replay = ForegroundReplay()
        val failure = runCatching { replay.resume(5, recover = { error("missing database") }, flush = { fail() }) }
        assertTrue(failure.isFailure)
        replay.resume(5, recover = {}, flush = { fail() })
        replay.resume(5, recover = { fail() }, flush = {})
    }

    private val entries = mutableMapOf<String, String>()
    private var owner = "https://first/100"
    private fun store(trustEpoch: Int = 1) = UpdateChecks({ entries["$owner/$it"].orEmpty() }, { key, value ->
        entries["$owner/$key"] = value
    }, trustEpoch)
    private val checks = store()
    private val now = 1_800_000_000_000L

    @Test fun repairIsolatesAnomalousPromptCodeWithoutResettingAccountThrottle() {
        entries["$owner/native.updates.shown"] = "2100000000"
        assertFalse(store().unseen(5))
        val success = requireNotNull(checks.begin(1, false, now))
        assertTrue(checks.finish(success, 1, true, now))

        val repaired = store(2)
        assertNull(repaired.begin(1, false, now + DAY_MS - 1))
        assertNotNull(repaired.begin(1, false, now + DAY_MS))
        assertTrue(repaired.unseen(5))
        repaired.shown(5)
        assertFalse(store(2).unseen(5))
        assertTrue(store(2).unseen(6))
        assertFalse(store().unseen(6))
        assertTrue(store(3).unseen(5))
        owner = "https://first/101"
        assertTrue(store(2).unseen(5))
    }

    @Test fun successAndFailureWindowsSurviveRestartAndDoNotBlockManualCheck() {
        val automatic = requireNotNull(checks.begin(1, false, now))
        assertTrue(checks.finish(automatic, 1, true, now))
        val reopened = store()
        assertNull(reopened.begin(1, false, now + DAY_MS - 1))
        val manual = requireNotNull(reopened.begin(1, true, now + 1))
        assertTrue(reopened.finish(manual, 1, false, now + 2))
        assertNull(reopened.begin(1, false, now + DAY_MS - 1))
        val retry = requireNotNull(reopened.begin(1, false, now + DAY_MS))
        assertTrue(reopened.finish(retry, 1, false, now + DAY_MS))
        assertNull(reopened.begin(1, false, now + DAY_MS + 1_799_999))
        assertNotNull(reopened.begin(1, false, now + DAY_MS + 1_800_000))
    }

    @Test fun manualJoinsAutomaticAndLateCompletionCannotClaimNewRequest() {
        val automatic = requireNotNull(checks.begin(1, false, now))
        assertFalse(automatic.manual)
        assertNull(checks.begin(1, true, now))
        assertTrue(automatic.manual)
        checks.cancel()
        val retry = requireNotNull(checks.begin(1, true, now))
        assertFalse(checks.finish(automatic, 1, true, now))
        assertTrue(entries.isEmpty())
        assertTrue(checks.finish(retry, 1, true, now))
        assertFalse(checks.finish(retry, 1, false, now))
    }

    @Test fun serviceAndAccountOwnIndependentPromptsAndThrottleWindows() {
        val current = requireNotNull(checks.begin(1, false, now))
        assertTrue(checks.finish(current, 1, true, now))
        checks.shown(30)
        checks.shown(29)
        assertFalse(store().unseen(30))
        assertTrue(store().unseen(31))
        for (another in listOf("https://first/101", "https://second/100")) {
            owner = another
            assertTrue(checks.unseen(30))
            val request = requireNotNull(checks.begin(2, false, now))
            assertFalse(checks.finish(request, 3, true, now))
            checks.cancel()
            assertNotNull(store().begin(3, false, now))
        }
        owner = "https://first/100"
        assertFalse(store().unseen(30))
        assertNull(store().begin(4, false, now + 1000))
    }
}
