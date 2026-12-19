package com.fitapp.nativeapp

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class NutritionTest {
    private val day = LocalDate.of(2026, 12, 20)

    @Test fun prefillUsesInclusiveTwoHourWindowAndLocalDate() {
        val now = LocalTime.of(10, 0)
        assertEquals("10:00", mealTime(day.toString(), "breakfast", day, now))
        assertEquals("08:00", mealTime(day.toString(), "breakfast", day, now.plusMinutes(1)))
        assertEquals("12:00", mealTime(day.minusDays(1).toString(), "lunch", day, now))
        assertEquals("10:00", mealTime(day.minusDays(1).toString(), "snack", day, now))
    }

    @Test fun quantityValidatesTheConvertedValue() {
        assertEquals(37.5, portionWeight("1.5", true, 25.0)!!, 0.0001)
        assertEquals(5.0, portionWeight("5", false, 0.0)!!, 0.0001)
        listOf("", "0", "-1", "NaN", "Infinity", "0.001", "10000").forEach {
            assertNull(portionWeight(it, false, 1.0))
        }
    }

    @Test fun repeatSnackFreezesHistoricalWeightIfTheServingChanged() {
        val food = json("name" to "牛奶", "portionLabel" to "一杯", "portionGrams" to 150)
        val suggestion = json("food" to food, "grams" to 300, "portionGrams" to 150, "portionUnit" to "杯")
        assertTrue(snackCandidate(suggestion).getBoolean("byPortion"))
        food.put("portionGrams", 180)
        assertFalse(snackCandidate(suggestion).getBoolean("byPortion"))
        assertEquals(300, snackCandidate(suggestion).getInt("grams"))
        food.put("portionGrams", 150).put("portionLabel", "盒")
        assertFalse(snackCandidate(suggestion).getBoolean("byPortion"))
        assertFalse(food.has("byPortion"))
    }

    @Test fun snapshotOnlyForPortionEntry() {
        val food = Obj().put("id", 6L).put("portionLabel", "一杯").put("portionGrams", 200)
        val data = mealPayload(food, 200.0, "2026-12-20", "snack", "19:01", true)
        assertEquals("杯", data.getString("portionUnit"))
        assertFalse(data.has("kcal"))
        val temp = food.nutritionCopy().put("kcal", 50).put("name", "饮料")
        val byGram = mealPayload(temp, 190.0, "2026-12-20", "snack", "19:01", false)
        assertFalse(byGram.has("portionUnit"))
        assertFalse(byGram.has("foodId"))
        assertEquals(50, byGram.getInt("kcal"))
    }

    @Test fun followUpIsRebasedOnActualWeightAndPreservesEdits() {
        val old = Obj().put("grams", 200).put("name", "自填").put("protein", 10)
        val reply = Obj().put("grams", 100).put("gramsGuessed", true).put("name", "模型")
            .put("kcal", 400).put("protein", 8).put("uncertain", Arr(listOf("name","fat")))
        val result = mergeMealEstimate(old, reply, setOf("grams", "name", "protein"))
        assertEquals("自填", result.str("name"))
        assertEquals(200, result.getInt("kcal"))
        assertEquals(10, result.getInt("protein"))
        assertEquals(listOf("fat"), result.arr("uncertain").texts())
    }
}
