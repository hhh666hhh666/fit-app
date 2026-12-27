package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ComboUnitTest {
    private fun drink() = json(
        "id" to 320L, "foodId" to 7L, "foodName" to "豆乳", "grams" to 250,
        "portionGrams" to 250, "portionUnit" to "瓶", "kcal" to 105
    )

    @Test fun mealDraftUsesFoodIdAndCanResolveUnitAfterOpeningWithoutChangingAmount() {
        val row = drink().comboDraftItem()
        val units = mutableMapOf(320L to "g") // 与餐次条目 ID 相同，实际是另一种食物。
        assertNull(row.comboUnit(units))
        assertEquals("250（单位未记录）", comboAmountLabel(row))
        val before = comboDraftSnapshot("早餐", listOf(row))
        units[7L] = "ml"
        assertEquals("ml", row.comboUnit(units))
        assertEquals(before, comboDraftSnapshot("早餐", listOf(row)))
        assertEquals("1瓶 · 250ml", recordedAmount(drink(), units[7L]))
        assertEquals("豆乳", row.getString("foodName"))
        assertFalse(row.has("portionUnit"))
    }

    @Test fun explicitLiquidAndSolidUnitsSurviveDraftCopiesButNeverEnterTheWirePayload() {
        for (unit in listOf("ml", "g")) {
            val source = drink().put("unit", unit)
            val row = Obj(source.comboDraftItem().toString()).put("grams", "175.5")
            assertEquals(unit, row.comboUnit(emptyMap()))
            assertEquals("175.5$unit", comboAmountLabel(row))
            val payload = row.ingredient()
            assertEquals(setOf("foodId", "grams"), payload.keys().asSequence().toSet())
            assertEquals(7L, payload.getLong("foodId"))
            assertEquals(175.5, payload.getDouble("grams"), 0.0)
            assertEquals(250.0, source.getDouble("grams"), 0.0)
        }
    }

    @Test fun withNoUnitOnlyARealLibraryFoodDefaultsToGrams() {
        assertEquals("g", json("id" to 1).catalogUnit())
        assertEquals("ml", json("id" to 7, "unit" to "ml").catalogUnit())
        assertNull(json("id" to 1, "temporary" to true).catalogUnit())
        assertNull(drink().catalogUnit())
        assertNull(json("grams" to 250).catalogUnit())
        assertNull(json("id" to 1, "unit" to "oz").catalogUnit())
        assertEquals("来源已删除", comboAmountLabel(json("foodName" to "已删豆乳", "grams" to 250)))
    }

    @Test fun duplicateMergeKeepsLiquidUnitsAndRejectsConflictingUnits() {
        val initial = listOf(drink().comboDraftItem())
        val food = json("id" to 7, "name" to "豆乳", "unit" to "ml", "portionGrams" to 125)
        val add = requireNotNull(findComboDuplicate(initial, food))
        val merged = mergeComboItem(initial, add.foodId, requireNotNull(add.mergedGrams), add.unit)
        assertEquals("375ml", comboAmountLabel(merged.single()))
        assertNull(findComboDuplicate(initial, food, mapOf(7L to "g"))!!.mergedGrams)
        assertEquals(250.0, initial.single().getDouble("grams"), 0.0)
    }
}
