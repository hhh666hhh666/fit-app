package com.fitapp.nativeapp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StatsPeriodTest {
    private fun stats(count: Int) = TrainingStatsData(count, count * 120, listOf(2, 4, 1, 3), emptyList())

    @Test fun switchingKeepsSharedCardsButNeverReusesAnotherPeriodsTotals() {
        val week = stats(3)
        val frame = StatsPeriodFrame("week", 7, week)
        val shown = requireNotNull(frame.preview(7, -1))
        assertSame(week, shown.data)
        assertSame(week, shown.totals("week"))
        assertNull(shown.totals("month"))
        assertNull(shown.totals("year"))
    }

    @Test fun onlyAnAdjacentPullCanRetainTheSamePeriodAfterFailure() {
        val year = stats(90)
        val frame = StatsPeriodFrame("year", 7, year)
        assertNull(frame.preview(8, -1))
        assertNull(frame.preview(9, 9))
        val refresh = requireNotNull(frame.preview(8, 8))
        assertSame(year, refresh.totals("year"))
        assertNull(refresh.totals("week"))
        assertSame(year, refresh.preview(9, 9)?.totals("year"))
        assertNull(refresh.preview(9, 8))
    }

    @Test(timeout = 5000) fun fastReturnJoinsThePendingReadAndLateRepliesStayInTheirPeriod() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val month = CompletableDeferred<TrainingStatsData>()
        val calls = mutableListOf<String>()
        val reads = StatsPeriodReads(this) { period ->
            calls += period
            when (period) {
                "month" -> {
                    started.complete(Unit)
                    month.await()
                }
                "year" -> stats(90)
                else -> stats(3)
            }
        }
        val week = reads.read("week")
        val first = async(start = CoroutineStart.UNDISPATCHED) { reads.read("month") }
        started.await()
        first.cancelAndJoin()
        val year = reads.read("year")
        assertNull(reads["month"])
        val again = async(start = CoroutineStart.UNDISPATCHED) { reads.read("month") }
        month.complete(stats(12))
        assertEquals(12, again.await().count)
        assertSame(year, reads["year"])
        assertSame(week, reads.read("week"))
        assertEquals(12, reads.read("month").count)
        assertEquals(listOf("week", "month", "year"), calls)
    }

    @Test fun failureDoesNotCacheZeroOrPreventRetry() = runBlocking {
        var attempts = 0
        val reads = StatsPeriodReads(this) { period ->
            if (period == "month" && ++attempts == 1) readTrainingStats(null) else stats(0)
        }
        val week = reads.read("week")
        val failure = runCatching { reads.read("month") }.exceptionOrNull()
        assertTrue(failure is ApiError)
        assertSame(week, reads["week"])
        assertNull(reads["month"])
        assertEquals(0, reads.read("month").count)
        assertSame(reads["month"], reads.read("month"))
        assertEquals(2, attempts)
    }

    @Test(timeout = 5000) fun closingThePageOrChangingRevisionCancelsPendingReads() = runBlocking {
        val lifetime = Job()
        val started = CompletableDeferred<Unit>()
        val old = StatsPeriodReads(CoroutineScope(coroutineContext + lifetime)) {
            started.complete(Unit)
            CompletableDeferred<TrainingStatsData>().await()
        }
        val wait = async(start = CoroutineStart.UNDISPATCHED) { old.read("year") }
        started.await()
        lifetime.cancelAndJoin()
        wait.join()
        assertTrue(wait.isCancelled)
        assertNull(old["year"])
        val fresh = StatsPeriodReads(this) { stats(100) }
        assertEquals(100, fresh.read("year").count)
    }
}
