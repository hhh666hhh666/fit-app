package com.fitapp.nativeapp

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

internal const val MAX_PORTION_UNIT_LENGTH = 8

internal fun mealByClock(time: LocalTime): String = when (time.hour * 60 + time.minute) {
    in 300 until 630 -> "breakfast"
    in 630 until 870 -> "lunch"
    in 1020 until 1260 -> "dinner"
    else -> "snack"
}

internal fun elapsedEatingLabel(
    startDate: String,
    startTime: String,
    now: LocalDateTime = LocalDateTime.now()
): String? {
    val minutes = eatingMinutes(startDate, startTime, now) ?: return null
    return when {
        minutes == 0L -> "刚开吃"
        minutes < 60L -> "已吃 $minutes 分钟"
        else -> {
            val hours = minutes / 60L
            val mins = minutes % 60L
            if (mins == 0L) "已吃 $hours 小时" else "已吃 $hours 小时 $mins 分钟"
        }
    }
}

internal fun eatingClock(date: String, time: String, now: LocalDateTime): String {
    val start = if (date == now.toLocalDate().toString()) "$time 开始" else "$date $time 开始"
    val minutes = eatingMinutes(date, time, now) ?: return start
    return when {
        minutes == 0L -> start
        minutes < 60L -> "$start · 吃了 $minutes 分钟"
        else -> "$start · 吃了 ${minutes / 60} 小时 ${minutes % 60} 分"
    }
}

private fun eatingMinutes(startDate: String, startTime: String, now: LocalDateTime): Long? {
    val start = runCatching {
        LocalDateTime.of(LocalDate.parse(startDate), LocalTime.parse(startTime))
    }.getOrNull() ?: return null
    if (now.isBefore(start)) return null
    return Duration.between(start, now).toMinutes()
}

internal data class PieceInputState(
    val cleanUnit: String,
    val piece: Double?,
    val valid: Boolean,
    val message: String?
)

internal fun validatePieceInput(
    unit: String,
    rawWeight: String,
    count: Int,
    unitSuffix: String,
    requireWeight: Boolean
): PieceInputState {
    val cleanUnit = unit.trim()
    if (cleanUnit.isEmpty() || cleanUnit.length > MAX_PORTION_UNIT_LENGTH) {
        return PieceInputState(cleanUnit, null, false, "请填写 1–${MAX_PORTION_UNIT_LENGTH} 个字的单位")
    }
    if (rawWeight.isBlank()) {
        return if (requireWeight) {
            PieceInputState(cleanUnit, null, false, "结束前先补齐一${cleanUnit}的重量（$unitSuffix）")
        } else {
            PieceInputState(cleanUnit, null, true, null)
        }
    }
    val number = rawWeight.trim()
    val piece = number.toDoubleOrNull()
    if (!number.matches(Regex("""(?:\d+(?:\.\d{0,2})?|\.\d{1,2})""")) || piece == null ||
        piece !in 0.01..9999.99 || portionWeight(maxOf(1, count).toString(), true, piece) == null) {
        return PieceInputState(cleanUnit, null, false, "请核对用量，最多两位小数，总量不超过 9999.99$unitSuffix")
    }
    return PieceInputState(cleanUnit, piece, true, null)
}

internal enum class PortionSync { SKIP, UPDATE, CONFLICT }

internal data class CountFood(
    val food: Obj,
    val count: Int = 0,
    val unit: String = if (food.optDouble("portionGrams") > 0) food.portionName() else "个",
    val piece: Double? = food.optDouble("portionGrams").takeIf { it.isFinite() && it > 0 },
    val savePortion: Boolean = false
) {
    val name get() = food.str("name")
    val id get() = food.optLong("id")
    val canSave get() = id > 0 && !food.optBoolean("preset")
    val grams get() = piece?.let { portionWeight(count.toString(), true, it) }
    fun nutrient(key: String) = food.optDouble(key, 0.0) * (grams ?: 0.0) / 100.0
    fun knownNutrient(key: String): Double? = grams?.let { food.optDouble(key, 0.0) * it / 100.0 }

    /** A second device may have edited the serving while this count was in progress. */
    fun portionSync(latest: Obj): PortionSync {
        if (!canSave || !savePortion || piece == null || count <= 0) return PortionSync.SKIP
        if (id != latest.optLong("id") || latest.optBoolean("preset") || latest.foodUnit() != food.foodUnit()) {
            return PortionSync.CONFLICT
        }
        val weight = latest.optDouble("portionGrams").takeIf { it > 0 }
        val old = food.optDouble("portionGrams").takeIf { it > 0 }
        return when {
            weight == piece && latest.portionName() == unit.trim() -> PortionSync.SKIP
            old != weight || old != null && latest.portionName() != food.portionName() -> PortionSync.CONFLICT
            else -> PortionSync.UPDATE
        }
    }

    fun sameFood(other: CountFood): Boolean =
        if (id > 0 || other.id > 0) id == other.id
        else name == other.name && nutrientLabels.keys.all { food.str(it).foodValue() == other.food.str(it).foodValue() }

    fun snapshot() = json("food" to food, "count" to count, "unit" to unit, "piece" to piece, "save" to savePortion)

    fun request(): Obj {
        val cleanUnit = unit.trim()
        require(cleanUnit.isNotEmpty() && cleanUnit.length <= MAX_PORTION_UNIT_LENGTH && piece != null && piece in 0.01..99999.99) {
            "请补齐每份重量"
        }
        val total = requireNotNull(grams) { "请核对总份量，最多 9999.99${food.foodUnit()}" }
        val item = if (id > 0) json("foodId" to id) else food.nutritionCopy().put("name", name)
        return item.put("grams", total).put("portionUnit", cleanUnit).put("portionGrams", piece)
    }
}

internal data class Eating(
    val date: String,
    val time: String,
    val meal: String,
    val foods: List<CountFood> = emptyList(),
    val pending: Boolean = false
) {
    val counted get() = foods.filter { it.count > 0 }
    val missingWeightCount get() = counted.count { it.grams == null }
    val hasIncompleteWeights get() = missingWeightCount > 0
    fun knownTotal(key: String): Double? {
        val known = counted.filter { it.grams != null }
        return if (known.isEmpty()) null else known.sumOf { it.nutrient(key) }
    }
    fun completeNutrient(key: String): Double? =
        if (counted.isEmpty() || hasIncompleteWeights) null else counted.sumOf { it.nutrient(key) }

    fun replace(index: Int, item: CountFood) =
        copy(foods = foods.toMutableList().apply { set(index, item) })

    // An unstarted choice must never leave an empty session on home.
    fun draft(): String? = if (foods.isEmpty()) null else snapshot()

    fun snapshot(): String = json(
        "date" to date, "time" to time, "meal" to meal,
        "foods" to Arr(foods.map { it.snapshot() }), "pending" to pending
    ).toString()

    fun request(): Obj {
        require(!pending && counted.isNotEmpty()) { "请选择需要记录的食物" }
        return json("date" to date, "time" to time, "meal" to meal,
            "items" to Arr(counted.map { it.request() }))
    }

    companion object {
        fun restore(raw: String): Eating {
            val data = Obj(raw)
            val foods = data.getJSONArray("foods").objects().map {
                val piece = it.optDouble("piece").takeIf { value -> value.isFinite() && value > 0 }
                CountFood(
                    it.getJSONObject("food"),
                    it.getInt("count"),
                    it.getString("unit"),
                    piece,
                    it.optBoolean("save", false)
                )
            }
            return Eating(data.getString("date"), data.getString("time"), data.getString("meal"),
                foods, data.optBoolean("pending"))
        }
    }
}
