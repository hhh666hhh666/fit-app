package com.fitapp.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BodyRecordUpdatesTest {
    private val original = json("id" to 1, "date" to "2026-01-02T07:40:00", "weight" to 71,
        "bodyFat" to 18.4, "waist" to 80, "note" to "晨间")
    private val submitted = json("measuredAt" to "2026-01-03T08:15:00", "weight" to 72.53,
        "bodyFat" to 19.1, "waist" to 81, "note" to " 练后 ")
    private val confirmed = json("id" to 1, "date" to submitted.str("measuredAt"), "weight" to 72.53,
        "bodyFat" to 19.1, "waist" to 81, "note" to "练后")
    private val updates = BodyRecordUpdates()
    private val record = updates.open(original)

    private fun draft() = BodyEntryDraft(record.row, true, girths) { record.row }

    @Test fun editingOnlyDateOrTimeTakesTheOtherPartFromTheResponse() = runBlocking {
        val day = draft()
        val time = draft()
        day.at = day.at.withDayOfMonth(5)
        time.at = time.at.withHour(11)
        updates.save(record, submitted) { _, _ -> confirmed }
        assertEquals("2026-01-05T08:15:00", checkNotNull(day.payload()).str("measuredAt"))
        assertEquals("2026-01-03T11:40:00", checkNotNull(time.payload()).str("measuredAt"))
    }

    @Test fun switchingUnitsKeepsUntouchedWeightLiveAndTypedKilogramsExact() = runBlocking {
        val untouched = draft()
        untouched.switchUnit(false) {}
        val typed = draft()
        typed.switchUnit(false) {}
        typed.change("weight", "69.03")
        typed.switchUnit(true) {}
        updates.save(record, submitted) { _, _ -> confirmed }
        assertEquals("72.53", untouched.value("weight"))
        untouched.switchUnit(true) {}
        assertEquals("145.1", untouched.value("weight"))
        assertEquals(72.53, checkNotNull(untouched.payload()).getDouble("weight"), 0.0)
        assertEquals("138.1", typed.value("weight"))
        assertEquals(69.03, checkNotNull(typed.payload()).getDouble("weight"), 0.0)
    }

    @Test fun clearedAndEditedFieldsSurviveWhileOthersFollowTheSave() = runBlocking {
        val draft = draft()
        draft.change("weight", "")
        draft.switchUnit(false) {}
        draft.change("waist", "")
        draft.change("note", "本次备注")
        updates.save(record, submitted) { _, _ -> confirmed }
        val payload = checkNotNull(draft.payload())
        assertTrue(payload.isNull("weight"))
        assertTrue(payload.isNull("waist"))
        assertEquals("本次备注", payload.str("note"))
        assertEquals(19.1, payload.getDouble("bodyFat"), 0.0)
        assertEquals("2026-01-03T08:15:00", payload.str("measuredAt"))
    }

    @Test fun readStartedBeforeSaveCannotRollBackItsResult() = runBlocking {
        val draft = draft()
        updates.read {
            updates.save(record, submitted) { _, _ ->
                updates.read { listOf(original) }
                assertTrue(updates.open(original).writing)
                confirmed
            }
            listOf(original)
        }
        assertEquals(72.53, updates.open(original).row.getDouble("weight"), 0.0)
        assertEquals("练后", draft.value("note"))
    }

    private suspend fun uncertainSave(payload: Obj = submitted) {
        val failure = ApiError(-1, "写入结果未确认")
        val result = runCatching { updates.save(record, payload) { _, _ -> throw failure } }
        assertSame(failure, result.exceptionOrNull())
        assertTrue(record.uncertain)
    }

    @Test fun uncertainWriteNeedsAMatchingReadStartedAfterItFinished() = runBlocking {
        val draft = draft()
        draft.change("note", "保留草稿")
        updates.read {
            uncertainSave()
            listOf(original)
        }
        updates.read { listOf(json("id" to 2)) }
        assertTrue(updates.open(original).uncertain)
        val retry = runCatching { updates.save(record, submitted) { _, _ -> fail("不应再次提交") } }
        assertTrue(retry.exceptionOrNull() is IllegalStateException)
        updates.read { listOf(confirmed) }
        assertFalse(record.uncertain)
        val payload = checkNotNull(draft.payload())
        assertEquals(72.53, payload.getDouble("weight"), 0.0)
        assertEquals("保留草稿", payload.str("note"))
    }

    private val others = List(210) { json("id" to it + 2) }

    @Test fun recoveryFindsAnOlderMeasurementAcrossBatchesWithoutLosingTheNewNote() = runBlocking {
        val draft = draft()
        draft.change("note", "只改备注")
        val date = "2026-01-01T07:40:00"
        uncertainSave(json("measuredAt" to date, "weight" to 72.5))
        val rows = others + json("id" to 1, "date" to date, "weight" to 72.5)
        val offsets = mutableSetOf<Int>()
        assertTrue(updates.recover(record) { limit, offset ->
            assertTrue(offsets.add(offset))
            rows.drop(offset).take(limit)
        })
        assertTrue(offsets.size > 1)
        assertFalse(record.uncertain)
        assertEquals("145.0", draft.value("weight"))
        val payload = checkNotNull(draft.payload())
        assertEquals(date, payload.str("measuredAt"))
        assertEquals(72.5, payload.getDouble("weight"), 0.0)
        assertEquals("只改备注", payload.str("note"))
    }

    @Test fun recoveryStopsAtTheFirstBatchWhenTheDateMovesForward() = runBlocking {
        uncertainSave()
        val offsets = mutableListOf<Int>()
        assertTrue(updates.recover(record) { limit, offset ->
            offsets.add(offset)
            (listOf(confirmed) + others).drop(offset).take(limit)
        })
        assertEquals(listOf(0), offsets)
        assertEquals(confirmed.str("date"), record.row.str("date"))
    }

    @Test fun missingFailedAndCancelledLookupsKeepTheDraftAndAllowRetry() = runBlocking {
        val draft = draft()
        draft.change("note", "保留草稿")
        uncertainSave()
        assertFalse(updates.recover(record) { limit, offset -> others.drop(offset).take(limit) })
        assertTrue(record.uncertain)
        for (failure in listOf(ApiError(-2, "读取失败"), CancellationException())) {
            val result = runCatching { updates.recover(record) { _, _ -> throw failure } }
            assertSame(failure, result.exceptionOrNull())
            assertTrue(record.uncertain)
            assertSame(original, record.row)
        }
        assertTrue(updates.recover(record) { _, _ -> listOf(confirmed) })
        assertFalse(record.uncertain)
        assertEquals("保留草稿", draft.value("note"))
    }

    @Test fun lateRecoveryCannotResolveANewerUncertainWrite() = runBlocking {
        uncertainSave()
        assertFalse(updates.recover(record) { _, _ ->
            updates.read { listOf(confirmed) }
            uncertainSave()
            listOf(original)
        })
        assertTrue(record.uncertain)
        assertSame(confirmed, record.row)
    }
}
