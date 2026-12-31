package com.fitapp.nativeapp

import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class EatCountTest {
    private val custom = json("name" to "豆浆", "id" to 9, "unit" to "ml",
        "portionLabel" to "一杯", "portionGrams" to 200, "kcal" to 52.5)
    private val temp = json("name" to "饺子", "kcal" to 220, "protein" to 9, "carb" to 26, "fat" to 8)
    private val session = Eating("2026-12-20", "23:59", "snack", listOf(
        CountFood(custom, count = 2), CountFood(temp, 5, "只", 17.5), CountFood(json("id" to 6, "name" to "鸡蛋"))
    ))

    @Test fun mealSelectionBoundaries() {
        val values = mapOf(
            "04:59" to "snack", "05:00" to "breakfast", "10:29" to "breakfast", "10:30" to "lunch",
            "14:29" to "lunch", "14:30" to "snack", "16:59" to "snack", "17:00" to "dinner",
            "20:59" to "dinner", "21:00" to "snack"
        )
        values.forEach { (time, expected) -> assertEquals(expected, mealByClock(LocalTime.parse(time))) }
    }

    @Test fun restoreAndSwitchMealKeepsOriginalTimeAndExcludesZeroCounts() {
        val restored = Eating.restore(session.snapshot()).copy(meal = "dinner")
        val batch = restored.request()
        assertEquals("2026-12-20", batch.str("date"))
        assertEquals("23:59", batch.str("time"))
        assertEquals("dinner", batch.str("meal"))
        val items = batch.arr("items").objects()
        assertEquals(2, items.size)
        assertEquals("杯", items[0].str("portionUnit"))
        assertEquals(400.0, items[0].getDouble("grams"), 0.0)
        assertEquals(9, items[0].getInt("foodId"))
        assertFalse(items[0].has("kcal"))
        assertFalse(items[1].has("foodId"))
        assertEquals("饺子", items[1].str("name"))
        assertEquals(220, items[1].getInt("kcal"))
        assertEquals(87.5, items[1].getDouble("grams"), 0.0)
        assertEquals(17.5, items[1].getDouble("portionGrams"), 0.0)
        assertEquals(210.0, restored.foods.first().nutrient("kcal"), 0.0)
    }

    @Test fun emptyChoiceDoesNotReserveMealButZeroCountFoodsCanResume() {
        assertNull(session.copy(foods = emptyList()).draft())
        val draft = session.copy(foods = listOf(CountFood(temp))).draft()
        assertNotNull(draft)
        assertEquals(0, Eating.restore(draft!!).foods.single().count)
    }

    @Test fun uncertainBatchCannotBeAutomaticallyRepeated() {
        val saved = Eating.restore(session.copy(pending = true).snapshot())
        assertTrue(saved.pending)
        assertThrows(IllegalArgumentException::class.java) { saved.request() }
    }

    @Test fun invalidSingleItemBlocksTheEntireBatch() {
        assertThrows(IllegalArgumentException::class.java) { session.copy(foods = emptyList()).request() }
        for (piece in listOf(null, 0.0, 0.001, 5000.0, Double.NaN)) {
            val invalid = session.replace(0, session.foods.first().copy(piece = piece))
            assertThrows(IllegalArgumentException::class.java) { invalid.request() }
        }
    }

    @Test fun libraryIdentityIsByIdAndTemporaryIdentityByNameAndNutrition() {
        assertTrue(CountFood(custom).sameFood(CountFood(json("id" to 9))))
        assertFalse(CountFood(custom).sameFood(CountFood(json("id" to 10))))
        val clone = Obj(temp.toString()).put("kcal", 220.0)
        assertTrue(CountFood(temp).sameFood(CountFood(clone)))
        assertFalse(CountFood(temp).sameFood(CountFood(clone.put("sodium", 0))))
        assertFalse(CountFood(temp).sameFood(CountFood(custom)))
    }

    @Test fun savePortionIsOptInForOwnFoodsEvenWithAnExistingPortion() {
        assertTrue(CountFood(custom).canSave)
        assertFalse(CountFood(custom).savePortion)
        assertFalse(CountFood(temp).canSave)
        assertFalse(CountFood(json("id" to 2, "preset" to true)).canSave)
        assertFalse(CountFood(json("id" to 2)).savePortion)
    }
}
