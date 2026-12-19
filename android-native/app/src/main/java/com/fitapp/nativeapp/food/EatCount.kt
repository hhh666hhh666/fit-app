package com.fitapp.nativeapp

import java.time.LocalTime

internal fun mealByClock(time: LocalTime): String = when (time.hour * 60 + time.minute) {
    in 300 until 630 -> "breakfast"
    in 630 until 870 -> "lunch"
    in 1020 until 1260 -> "dinner"
    else -> "snack"
}

internal data class CountFood(
    val food: Obj,
    val count: Int = 0,
    val unit: String = if (food.optDouble("portionGrams") > 0) food.portionName() else "个",
    val piece: Double? = food.optDouble("portionGrams").takeIf { it > 0 },
    val savePortion: Boolean = food.optLong("id") > 0 && !food.optBoolean("preset") && piece == null
) {
    val name get() = food.str("name")
    val id get() = food.optLong("id")
    val canSave get() = id > 0 && !food.optBoolean("preset") && !(food.optDouble("portionGrams") > 0)
    val grams get() = piece?.let { portionWeight(count.toString(), true, it) }
    fun nutrient(key: String) = food.optDouble(key, 0.0) * (grams ?: 0.0) / 100.0

    fun sameFood(other: CountFood): Boolean =
        if (id > 0 || other.id > 0) id == other.id
        else name == other.name && nutrientLabels.keys.all { food.str(it).foodValue() == other.food.str(it).foodValue() }

    fun snapshot() = json("food" to food, "count" to count, "unit" to unit, "piece" to piece, "save" to savePortion)

    fun request(): Obj {
        require(unit.isNotBlank() && unit.length <= 8 && piece != null && piece in 0.01..99999.99) { "请补齐每份重量" }
        val total = requireNotNull(grams) { "请核对总份量，最多 9999.99${food.foodUnit()}" }
        val item = if (id > 0) json("foodId" to id) else food.nutritionCopy().put("name", name)
        return item.put("grams", total).put("portionUnit", unit).put("portionGrams", piece)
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
                CountFood(it.getJSONObject("food"), it.getInt("count"), it.getString("unit"),
                    it.optDouble("piece").takeIf { value -> value > 0 }, it.getBoolean("save"))
            }
            return Eating(data.getString("date"), data.getString("time"), data.getString("meal"),
                foods, data.optBoolean("pending"))
        }
    }
}
