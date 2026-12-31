package com.fitapp.nativeapp

import com.fitapp.nativeapp.FoodUpdates.Detail
import com.fitapp.nativeapp.FoodUpdates.Phase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FoodUpdatesTest {
    private val food = json("id" to 7)
    private val original = Detail(food)

    @Test fun readsStartedBeforeOrDuringTheWriteCannotUnlockIt() = runBlocking {
        val read = CompletableDeferred<Unit>()
        val write = CompletableDeferred<Unit>()
        val updates = FoodUpdates({
            read.await()
            food
        }) { path, body ->
            if (path == "/foods/7") write.await()
            body
        }
        val before = async(start = UNDISPATCHED) { updates.read(7) }
        val saving = async(start = UNDISPATCHED) { updates.save(original, food) }
        val during = async(start = UNDISPATCHED) { updates.read(7) }
        assertEquals(Phase.Saving, updates.phase(original))
        val other = Detail(json("id" to 8))
        assertEquals(8L, updates.save(other, other.food).getLong("id"))
        write.complete(Unit)
        saving.await()
        read.complete(Unit)
        val fresh = updates.read(7)
        assertNull(updates.phase(fresh))
        for (stale in listOf(before.await(), during.await(), original)) {
            assertEquals(Phase.Reading, updates.phase(stale))
            assertTrue(runCatching { updates.save(stale, food) }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(Phase.Reading, updates.phase(other))
    }

    @Test fun overlappingReadFailureOnlyBlocksTheEditorWithStaleValues() = runBlocking {
        for (failureFirst in listOf(true, false)) {
            var fail = false
            var writes = 0
            val updates = FoodUpdates({
                if (fail) throw ApiError(-2, "读取失败")
                food
            }) { _, _ -> writes++; food }
            updates.save(original, food)
            suspend fun failRead() {
                fail = true
                assertTrue(runCatching { updates.read(7) }.isFailure)
                fail = false
            }
            if (failureFirst) failRead()
            val fresh = updates.read(7)
            if (!failureFirst) failRead()
            assertEquals(Phase.Unconfirmed, updates.phase(original))
            assertTrue(runCatching { updates.save(original, food) }.exceptionOrNull() is IllegalStateException)
            assertNull(updates.phase(fresh))
            updates.save(fresh, food)
            assertEquals(2, writes)
            assertEquals(Phase.Reading, updates.phase(fresh))
        }
    }

    @Test fun failedOrMismatchedReadsKeepSavingBlockedUntilTheRightFoodReturns() = runBlocking {
        for (wrongId in listOf(false, true)) {
            var retry = false
            val updates = FoodUpdates({
                when {
                    retry -> food
                    wrongId -> json("id" to 8)
                    else -> throw ApiError(-2, "读取失败")
                }
            }) { _, _ -> food }
            updates.save(original, food)
            assertTrue(runCatching { updates.read(7) }.isFailure)
            assertEquals(Phase.Unconfirmed, updates.phase(original))
            assertTrue(runCatching { updates.save(original, food) }.exceptionOrNull() is IllegalStateException)
            retry = true
            assertNull(updates.phase(updates.read(7)))
        }
    }

    @Test fun lateRetryCannotResolveAnotherUnconfirmedWrite() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var first = true
        val updates = FoodUpdates({
            if (first) {
                first = false
                release.await()
            }
            food
        }) { _, _ -> throw ApiError(-1, "写入结果未确认") }
        suspend fun uncertainSave(detail: Detail) {
            assertTrue(runCatching { updates.save(detail, food) }.exceptionOrNull() is ApiError)
            assertEquals(Phase.Unconfirmed, updates.phase(detail))
        }
        uncertainSave(original)
        val late = async(start = UNDISPATCHED) { updates.read(7) }
        uncertainSave(updates.read(7))
        release.complete(Unit)
        assertEquals(Phase.Unconfirmed, updates.phase(late.await()))
    }

    @Test fun rejectionOfSecondWriteStillBlocksOlderForms() = runBlocking {
        var attempts = 0
        val updates = FoodUpdates({ food }) { _, _ ->
            if (++attempts == 2) throw ApiError(1000, "名称重复")
            food
        }
        updates.save(original, food)
        val current = updates.read(7)
        assertTrue(runCatching { updates.save(current, food) }.exceptionOrNull() is ApiError)
        assertNull(updates.phase(current))
        assertNotNull(updates.phase(original))
        updates.save(current, food)
        assertEquals(3, attempts)
    }

    @Test fun explicitRejectionAllowsRetryWithoutARead() = runBlocking {
        val rejected = ApiError(1000, "名称重复")
        var writes = 0
        val updates = FoodUpdates({ error("不应回读") }) { _, _ ->
            if (++writes == 1) throw rejected
            food
        }
        assertSame(rejected, runCatching { updates.save(original, food) }.exceptionOrNull())
        assertNull(updates.phase(original))
        updates.save(original, food)
        assertEquals(2, writes)
    }
}
