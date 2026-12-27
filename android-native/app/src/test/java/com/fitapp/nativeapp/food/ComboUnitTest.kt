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

    @Test fun invalidCandidateCannotBorrowAValidUnitFromExistingRows() {
        val draft = listOf(drink().put("unit", "ml").comboDraftItem())
        val candidate = json("id" to 7L, "name" to "豆乳", "unit" to "oz", "portionGrams" to 125)
        val units = mapOf(7L to "ml")
        assertNull(candidate.comboCandidateUnit(units))
        assertNull(requireNotNull(findComboDuplicate(draft, candidate, units)).mergedGrams)
        assertNull(drink().put("unit", "ml").comboCandidateUnit(emptyMap()))
        assertNull(json("id" to 7L, "unit" to "ml", "temporary" to true).comboCandidateUnit(units))
        assertEquals("g", json("id" to 7L).comboCandidateUnit(emptyMap()))
    }

    @Test fun lateSourceCannotOverrideMergeConfirmationOrCombineIndependentRows() {
        val first = drink().comboDraftItem()
        val other = drink().put("foodId", 9L).put("grams", 80).comboDraftItem()
        val last = drink().put("grams", 50).comboDraftItem()
        val rows = listOf(first, other, last)
        val snapshot = comboDraftSnapshot("餐", rows)
        val candidate = json("id" to 7L, "unit" to "ml", "portionGrams" to 125)
        val pending = PendingComboMerge(requireNotNull(findComboDuplicate(rows, candidate)), candidate)
        assertNull(pending.confirm(rows, mapOf(7L to "g")))
        assertNull(pending.confirm(rows.dropLast(1), emptyMap()))
        assertTrue(comboUnitConflicts(rows, emptyMap()).isEmpty())
        assertEquals(listOf(7L, 9L, 7L), rows.map { it.ingredient().getLong("foodId") })
        val merged = requireNotNull(pending.confirm(rows, mapOf(7L to "ml", 9L to "g")))
        assertEquals(2, merged.size)
        assertEquals("425ml", comboAmountLabel(merged.first()))
        assertSame(other, merged.last())
        assertEquals(snapshot, comboDraftSnapshot("餐", rows))
    }

    @Test fun conflictsBetweenSnapshotsAndLateSourceBlockSavingButMissingUnitsAreNotConflicts() {
        val snapshot = drink().put("unit", "ml").comboDraftItem()
        val rows = listOf(snapshot, drink().comboDraftItem())
        val food = json("id" to 7L, "unit" to "ml")
        assertTrue(comboUnitConflicts(rows, mapOf(7L to "ml")).isEmpty())
        assertEquals(setOf(7L), comboUnitConflicts(rows, mapOf(7L to "g")))
        assertEquals(setOf(7L), comboUnitConflicts(rows + drink().put("unit", "g").comboDraftItem(), emptyMap()))
        assertNull(requireNotNull(findComboDuplicate(listOf(snapshot), food, mapOf(7L to "g"))).mergedGrams)
        val bad = drink().put("unit", "oz").comboDraftItem()
        assertEquals(setOf(7L), comboUnitConflicts(listOf(bad), emptyMap()))
        assertNull(requireNotNull(findComboDuplicate(listOf(bad), food)).mergedGrams)
    }
}
