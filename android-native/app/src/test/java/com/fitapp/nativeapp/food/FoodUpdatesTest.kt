package com.fitapp.nativeapp

import com.fitapp.nativeapp.FoodUpdates.Phase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FoodUpdatesTest {
    private val food = json("id" to 7)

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
        val saving = async(start = UNDISPATCHED) { updates.save(7, food) }
        val during = async(start = UNDISPATCHED) { updates.read(7) }
        assertEquals(Phase.Saving, updates.phase(7))
        assertEquals(8L, updates.save(8, json("id" to 8)).getLong("id"))
        write.complete(Unit)
        saving.await()
        read.complete(Unit)
        before.await()
        during.await()
        assertEquals(Phase.Reading, updates.phase(7))
        updates.read(7)
        assertNull(updates.phase(7))
        assertEquals(Phase.Reading, updates.phase(8))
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
            updates.save(7, food)
            assertTrue(runCatching { updates.read(7) }.isFailure)
            assertEquals(Phase.Unconfirmed, updates.phase(7))
            assertTrue(runCatching { updates.save(7, food) }.exceptionOrNull() is IllegalStateException)
            retry = true
            updates.read(7)
            assertNull(updates.phase(7))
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
        suspend fun uncertainSave() {
            assertTrue(runCatching { updates.save(7, food) }.exceptionOrNull() is ApiError)
            assertEquals(Phase.Unconfirmed, updates.phase(7))
        }
        uncertainSave()
        val late = async(start = UNDISPATCHED) { updates.read(7) }
        updates.read(7)
        uncertainSave()
        release.complete(Unit)
        late.await()
        assertEquals(Phase.Unconfirmed, updates.phase(7))
    }

    @Test fun explicitRejectionAllowsRetryWithoutARead() = runBlocking {
        val rejected = ApiError(1000, "名称重复")
        var writes = 0
        val updates = FoodUpdates({ error("不应回读") }) { _, _ ->
            if (++writes == 1) throw rejected
            food
        }
        assertSame(rejected, runCatching { updates.save(7, food) }.exceptionOrNull())
        assertNull(updates.phase(7))
        updates.save(7, food)
        assertEquals(2, writes)
    }
}
