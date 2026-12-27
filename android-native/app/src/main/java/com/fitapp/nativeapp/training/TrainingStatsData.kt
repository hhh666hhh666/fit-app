package com.fitapp.nativeapp

import java.time.LocalDate
import java.time.format.DateTimeParseException

internal data class TrainingStatsData(
    val count: Int,
    val durationSec: Int,
    val weekly: List<Int>,
    val records: List<Record>
) {
    data class Record(val exerciseId: Long, val name: String, val lift: Lift, val date: LocalDate)
}

// 纪录接口只有重量与次数，没有自重动作标识。零负重不能推断训练方式。
internal fun Lift.recordText() = "$weight kg × $reps"

private fun invalidStats(): Nothing = throw ApiError(-2, "训练统计数据异常，请重新加载")

// JSONObject.optInt 会把缺失、非法值与实际零次混在一起，还会截断小数。
private fun Obj.statCount(key: String): Int =
    (opt(key) as? Number)?.toString()?.toIntOrNull()?.takeIf { it >= 0 } ?: invalidStats()

private fun Obj.statRows(key: String): List<Obj> {
    val rows = optJSONArray(key) ?: invalidStats()
    return List(rows.length()) { rows.optJSONObject(it) ?: invalidStats() }
}

internal fun readTrainingStats(response: Any?): TrainingStatsData {
    val data = response as? Obj ?: invalidStats()
    val count = data.statCount("count")
    val seconds = data.statCount("durationSec")
    val weeks = data.statRows("weekly")
    if (weeks.size != 4) invalidStats()
    val bars = weeks.map { week ->
        if ((week.opt("label") as? String).isNullOrBlank()) invalidStats()
        week.statCount("count")
    }
    val records = data.statRows("prs").map { row ->
        val id = (row.opt("exerciseId") as? Number)?.toString()?.toLongOrNull() ?: invalidStats()
        val name = row.opt("name") as? String ?: invalidStats()
        val weight = (row.opt("weight") as? Number)?.toDouble() ?: invalidStats()
        if (id <= 0 || name.isBlank() || !weight.isFinite() || weight < 0 || row.statCount("reps") == 0) {
            invalidStats()
        }
        val date = try {
            localTimestamp(row.opt("performedAt") as? String ?: invalidStats()).toLocalDate()
        } catch (_: DateTimeParseException) {
            invalidStats()
        }
        TrainingStatsData.Record(id, name, Lift.fromApi(row), date)
    }
    return TrainingStatsData(count, seconds, bars, records)
}
