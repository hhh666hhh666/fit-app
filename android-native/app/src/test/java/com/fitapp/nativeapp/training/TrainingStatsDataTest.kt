package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class TrainingStatsDataTest {
    private fun data() = json(
        "count" to 0, "durationSec" to 0,
        "weekly" to (1..4).map { json("label" to "W$it", "count" to 0) },
        "prs" to emptyList<Obj>()
    )

    private fun record() = json(
        "exerciseId" to 21L, "name" to "卧推", "weight" to 20.5, "reps" to 5,
        "performedAt" to "2026-12-03T08:15:00"
    )

    private fun rejected(value: Any?) {
        val error = assertThrows(ApiError::class.java) { readTrainingStats(value) }
        assertEquals(-2, error.code)
        assertEquals("训练统计数据异常，请重新加载", error.message)
    }

    @Test fun explicitZeroIsValidAndMissingCountCanBeRetried() {
        val response = data()
        response.remove("count")
        rejected(response)
        val zero = readTrainingStats(response.put("count", 0))
        assertEquals(0, zero.count)
        assertEquals(0, zero.durationSec)
        assertEquals(listOf(0, 0, 0, 0), zero.weekly)
        assertTrue(zero.records.isEmpty())
    }

    @Test fun incompleteOrMalformedSummaryNeverBecomesZero() {
        rejected(null)
        rejected(Arr())
        for (key in listOf("count", "durationSec", "weekly", "prs")) {
            rejected(data().apply { remove(key) })
            rejected(data().put(key, Obj.NULL))
        }
        for (bad in listOf(-1, 0.9, "0", false, Int.MAX_VALUE.toLong() + 1)) {
            rejected(data().put("count", bad))
            rejected(data().put("durationSec", bad))
            rejected(data().apply { getJSONArray("weekly").getJSONObject(1).put("count", bad) })
        }
        rejected(data().put("weekly", Arr()))
        rejected(data().apply { getJSONArray("weekly").put(1, Obj.NULL) })
        rejected(data().apply { getJSONArray("weekly").getJSONObject(3).remove("label") })
        rejected(data().put("prs", "unavailable"))
    }

    @Test fun validExtensionsAndBothServiceTimeFormatsSurviveWireDecoding() {
        val body = data().put("count", 12).put("durationSec", 4500).put("extra", 1)
        body.getJSONArray("weekly").getJSONObject(3).put("count", 12).put("extra", true)
        body.put("prs", Arr().put(record().put("extra", 2)).put(
            record().put("exerciseId", 22L).put("weight", 0).put("performedAt", "2026-12-04 08:15:00")
        ))
        val decoded = readTrainingStats(Protocol.decode(200, json("code" to 0, "data" to body).toString()))
        assertEquals(12, decoded.count)
        assertEquals(75, workoutMinutes(decoded.durationSec))
        assertEquals(listOf(0, 0, 0, 12), decoded.weekly)
        assertEquals(listOf(3, 4), decoded.records.map { it.date.dayOfMonth })
        assertEquals(listOf("20.5 kg × 5", "自重 × 5"), decoded.records.map { it.lift.display(false) })
    }

    @Test fun badRecordDoesNotLeaveClickableInvalidExerciseOrMisleadingResult() {
        for (key in listOf("exerciseId", "name", "weight", "reps", "performedAt")) {
            rejected(data().put("prs", Arr().put(record().apply { remove(key) })))
        }
        for ((key, value) in listOf("exerciseId" to 0, "weight" to -1, "name" to "  ",
            "reps" to 0, "performedAt" to "2026-02-30T10:00:00")) {
            rejected(data().put("prs", Arr().put(record().put(key, value))))
        }
    }
}
