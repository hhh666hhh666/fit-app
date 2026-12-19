package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class FoodFieldsTest {
    private fun draft(guessed: Boolean) = EstimateInput.fromDraft(json(
        "name" to "牛奶", "unit" to "ml", "grams" to 200, "gramsGuessed" to guessed,
        "kcal" to 60, "protein" to 3.5, "fat" to 3, "carb" to 5, "sodium" to 60
    ))

    @Test fun guessedWeightKeepsTotalsEvenWhenEditingInPer100Mode() {
        val item = draft(true)
        assertTrue(item.serving)
        assertEquals("120", item.values["kcal"])
        val updated = item.edit("grams", "300")
        assertEquals("120", updated.values["kcal"])
        assertEquals(40.0, updated.asPer100().getDouble("kcal"), 0.000001)
        val revised = updated.flip().edit("grams", "150")
        assertEquals(80.0, revised.asPer100().getDouble("kcal"), 0.000001)
        assertEquals("120", revised.flip().values["kcal"])
        assertEquals(setOf("grams"), revised.edited)
    }

    @Test fun knownWeightKeepsPer100AndScalesTotals() {
        val changed = draft(false).edit("grams", "").edit("grams", "250")
        assertEquals("150", changed.values["kcal"])
        assertEquals(60.0, changed.asPer100().getDouble("kcal"), 0.0)
        assertEquals("ml", changed.asPer100().str("unit"))
    }

    @Test fun followUpKeepsUnitBasisAndManuallyClearedFieldsAndMarksOnlyChangedFields() {
        val old = draft(false).flip().edit("protein", "4").edit("sodium", "")
        val reply = draft(false).asPer100().put("unit", "g").put("grams", 300)
            .put("kcal", 70).put("uncertain", Arr(listOf("protein", "fat")))
        val (next, changed) = old.revise(reply)
        assertFalse(next.serving)
        assertEquals("ml", next.draft.foodUnit())
        assertEquals(setOf("grams", "kcal"), changed)
        assertEquals(4.0, next.asPer100().getDouble("protein"), 0.0)
        assertTrue(next.asPer100().isNull("sodium"))
        assertEquals(listOf("fat"), next.draft.arr("uncertain").texts())
    }

    @Test fun editRoundTripPreservesOptionalNutrientsAndNormalizesAliases() {
        val fields = draft(false).asPer100().put("sugar", 4.6).put("gi", 31)
            .put("portionLabel", "一杯").put("portionGrams", 240).foodFields() +
            ("aliases" to "牛奶， 鲜奶,鲜奶、纯牛奶")
        val payload = foodWritePayload(fields, 7)
        assertEquals("杯", payload.str("portionLabel"))
        assertEquals(240, payload.getInt("portionGrams"))
        assertEquals(7, payload.getInt("copyImageFrom"))
        assertEquals(listOf("鲜奶", "纯牛奶"), payload.arr("aliases").texts())
        assertEquals(4.6, payload.getDouble("sugar"), 0.0001)
        assertEquals(31, payload.getInt("gi"))
        assertFalse(payload.has("fiber"))
        assertThrows(IllegalArgumentException::class.java) { foodWritePayload(fields + ("fat" to "-1")) }
    }
}
