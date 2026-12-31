package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class MealEditTest {
    private val item = json("foodId" to 7, "grams" to 100, "meal" to "snack", "time" to "10:30")
    private val food = json("id" to 7, "unit" to "ml", "portionGrams" to 300, "portionUnit" to "瓶")

    @Test fun changingTimeDoesNotIntroduceACatalogPortion() {
        val snapshot = mealEditSnapshot(item, food)
        assertFalse(snapshot.getBoolean("byPortion"))
        assertEquals("ml", snapshot.catalogUnit())
        assertEquals(300, snapshot.getInt("portionGrams"))
        val request = mealEditPayload(item, snapshot, 100.0, false, "豆乳", "11:30")
        assertEquals("11:30", request.getString("time"))
        assertEquals(1, request.length())
        assertEquals(0, mealEditPayload(item, snapshot, 100.0, false, "豆乳", "10:30").length())
    }

    @Test fun previousPortionSurvivesCatalogChangesUntilAnExplicitSwitch() {
        item.put("portionGrams", 250).put("portionUnit", "杯")
        val snapshot = mealEditSnapshot(item, food)
        assertTrue(snapshot.getBoolean("byPortion"))
        val clear = mealEditPayload(item, snapshot, 100.0, true, "豆乳", "")
        assertTrue(clear.getBoolean("clearTime"))
        assertEquals(1, clear.length())
        val portion = mealEditPayload(item, snapshot, 125.0, true, "豆乳", "10:30")
        assertEquals("杯", portion.getString("portionUnit"))
        assertEquals(250, portion.getInt("portionGrams"))
        val amount = mealEditPayload(item, snapshot, 100.0, false, "豆乳", "10:30")
        assertEquals(100, amount.getInt("grams"))
        assertFalse(amount.has("portionGrams"))
    }

    @Test fun renamingTemporaryFoodDoesNotResubmitAmount() {
        val row = json("temporary" to true, "grams" to 150, "foodName" to "旧名称")
        val request = mealEditPayload(row, mealEditSnapshot(row, row), 150.0, false, " 新名称 ", "")
        assertEquals("新名称", request.getString("name"))
        assertEquals(1, request.length())
    }
}
