package com.fitapp.nativeapp

import java.math.BigDecimal
import java.math.RoundingMode.HALF_UP
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

internal val mealNames = linkedMapOf(
    "breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐", "snack" to "加餐"
)
internal val nutrientLabels = linkedMapOf(
    "kcal" to "热量（大卡）", "protein" to "蛋白质（g）", "carb" to "碳水（g）",
    "fat" to "脂肪（g）", "sodium" to "钠（mg）"
)
internal val foodUnits = listOf("份","个","只","颗","粒","片","块","根","条","串","张","碗","杯","盘","盒","袋","包","瓶","勺","口")

internal fun Double.foodNumber(digits: Int = 2): String =
    if (!isFinite()) "—" else BigDecimal.valueOf(this).setScale(digits, HALF_UP).stripTrailingZeros().toPlainString()

internal fun Obj.amount(key: String, digits: Int = 2): String = optDouble(key, Double.NaN).foodNumber(digits)
// 餐次快照可能不含单位。此时只能用同一来源的已知单位，不能从 grams 字段名推断为克。
internal fun Obj.knownFoodUnit(sourceUnit: String? = null): String? =
    str("unit").takeIf { it == "g" || it == "ml" } ?: sourceUnit?.takeIf { it == "g" || it == "ml" }

// 食物库（含精简数据）按 FoodService.normalizeUnit 缺省为 g；不能把此规则套到临时条目。
internal fun Obj.catalogUnit() = knownFoodUnit()
    ?: "g".takeIf { optLong("id") > 0 && !has("foodId") && !optBoolean("temporary") && str("unit").isBlank() }

internal fun Obj.foodUnit() = knownFoodUnit() ?: "g"
internal fun Obj.portionName() = str("portionUnit", str("portionLabel")).trim()
    .replaceFirst(Regex("^[一1]\\s*"), "").ifBlank { "份" }
internal fun Obj.cookLabel() = when (str("cookState")) {
    "cooked" -> "熟重"
    "raw" -> "生重"
    else -> ""
}
internal fun Obj.nutritionProfile(scale: Double = 1.0): String =
    listOf("protein" to "蛋白", "carb" to "碳水", "fat" to "脂肪").joinToString("   ") { (key, title) ->
        val v = optDouble(key) * scale
        "$title ${v.foodNumber(if (v >= 10) 0 else 1)}g"
    }

internal fun String.foodValue() = trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
internal fun String.positiveFoodValue() = foodValue()?.takeIf { it > 0 }

internal fun portionWeight(raw: String, byPortion: Boolean, serving: Double): Double? {
    val count = raw.positiveFoodValue() ?: return null
    return (if (byPortion) count * serving else count).foodNumber().toDoubleOrNull()
        ?.takeIf { it in 0.01..9999.99 }
}

internal fun mealClock(time: LocalTime = LocalTime.now()): String = time.format(DateTimeFormatter.ofPattern("HH:mm"))

internal fun mealTime(date: String, meal: String, today: LocalDate, time: LocalTime = LocalTime.now()): String {
    val standard = when (meal) {
        "breakfast" -> 8
        "lunch" -> 12
        "dinner" -> 18
        else -> return mealClock(time)
    }
    val minute = time.hour * 60 + time.minute
    return if (date != today.toString() || abs(minute - standard * 60) > 120) {
        mealClock(LocalTime.of(standard, 0))
    } else mealClock(time)
}

// A changed serving definition must never change the amount in a repeat suggestion.
internal fun snackCandidate(suggestion: Obj): Obj {
    val food = suggestion.getJSONObject("food")
    val portion = food.optDouble("portionGrams")
    val same = portion > 0 && portion == suggestion.optDouble("portionGrams") &&
        suggestion.str("portionUnit") == food.portionName()
    return Obj(food.toString()).put("grams", suggestion.getDouble("grams")).put("byPortion", same)
}

internal fun Obj.dayMeal(key: String) = arr("meals").objects().firstOrNull { it.str("meal") == key } ?: Obj()
internal fun Obj.nutritionCopy(): Obj = Obj().also { out ->
    nutrientLabels.keys.forEach { key -> if (!isNull(key)) out.put(key, get(key)) }
}
internal fun Arr.texts(): List<String> = (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
internal fun Obj.ingredient() = json("foodId" to getLong("foodId"), "grams" to getDouble("grams"))

/** Library and temporary values are per 100 units. Consumed records store a frozen portion, if any. */
internal fun mealPayload(
    food: Obj, grams: Double, date: String, meal: String, time: String, byPortion: Boolean
): Obj {
    val result = if (food.optLong("id") > 0) json("foodId" to food.getLong("id"))
        else food.nutritionCopy().put("name", food.getString("name"))
    result.put("grams", grams).put("date", date).put("meal", meal)
    if (time.isNotEmpty()) result.put("time", time)
    if (byPortion) result.put("portionUnit", food.portionName()).put("portionGrams", food.getDouble("portionGrams"))
    return result
}

// Re-estimation keeps every explicitly changed field, including cleared fields, in per-100 units.
internal fun mergeMealEstimate(previous: Obj, incoming: Obj, touched: Set<String>): Obj {
    val merged = Obj(incoming.toString())
    touched.forEach { key -> merged.put(key, previous.opt(key)) }
    val actual = previous.optDouble("grams")
    if ("grams" in touched && actual > 0 && incoming.optBoolean("gramsGuessed")) {
        val guessed = incoming.optDouble("grams", 100.0).takeIf { it > 0 } ?: 100.0
        nutrientLabels.keys.filterNot(touched::contains).forEach { key ->
            if (!incoming.isNull(key)) merged.put(key, incoming.getDouble(key) * guessed / actual)
        }
        merged.put("gramsGuessed", false)
    }
    listOf("uncertain", "missing").forEach { key ->
        merged.put(key, Arr(incoming.arr(key).texts().filterNot(touched::contains)))
    }
    return merged
}
