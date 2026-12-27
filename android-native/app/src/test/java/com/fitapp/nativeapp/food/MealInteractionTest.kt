package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class MealInteractionTest {
    @Test fun hintAppendsWholeEntriesWithoutOverwritingOrTruncating() {
        val result = appendMealHint("不是半份", "半份")
        assertEquals("不是半份\n半份", result)
        assertEquals(result, appendMealHint(result!!, "半份"))
        assertEquals("已有\n两段\n说明", appendMealHint("已有\n两段\n说明", "两段\n说明"))
        assertEquals(500, appendMealHint("a".repeat(498), "字")?.length)
        assertNull(appendMealHint("a".repeat(499), "字"))
    }

    @Test fun pickerGrowsOnlyNearTheEndAndStopsOnShortOrCappedPages() {
        assertNull(nextPickLimit(100, 100, 96))
        assertEquals(200, nextPickLimit(100, 100, 97))
        assertEquals(400, nextPickLimit(200, 200, 199))
        assertEquals(500, nextPickLimit(400, 400, 398))
        assertNull(nextPickLimit(500, 500, 499))
        assertNull(nextPickLimit(400, 290, 289))
    }

    @Test fun servingUsesTheSnapshotAndDoesNotGuessMissingUnits() {
        val drink = json("grams" to 300, "portionUnit" to "杯", "portionGrams" to 150)
        assertEquals("2杯 · 300ml", recordedAmount(drink, "ml"))
        assertEquals("2杯", recordedAmount(drink, null))
        assertEquals("150g", recordedAmount(json("grams" to 150), "g"))
        assertEquals("份量 25（单位未记录）", recordedAmount(json("grams" to 25), null))
    }

    @Test fun partialUndoDoesNotCallAnUnconfirmedDeletionSuccessful() {
        val names = listOf("鸡蛋", "酸奶", "米饭")
        assertEquals("已撤销：鸡蛋\n结果待核对：酸奶\n未继续撤销：米饭\n请刷新后核对下方条目，勿重复操作。",
            undoReport(names, 1))
        assertFalse(undoReport(names, 0).contains("已撤销"))
        assertFalse(undoReport(names, 3).contains("结果待核对"))
    }

    @Test fun retimeAcknowledgesOnlyTheChosenSnackIdsAndRequestedTime() {
        fun row(id: Long) = json("id" to id, "meal" to "snack", "time" to "16:15")
        val ids = setOf(1L, 2L)
        val result = Arr(listOf(row(2), row(1)))
        assertTrue(snackTimeReceipt(result, ids, "16:15"))
        assertFalse(snackTimeReceipt(result, ids, ""))
        assertFalse(snackTimeReceipt(Arr(listOf(row(1))), ids, "16:15"))
        assertFalse(snackTimeReceipt(Arr(listOf(row(1), row(1))), ids, "16:15"))
        assertFalse(snackTimeReceipt(Arr(listOf(row(1), row(3))), ids, "16:15"))
        assertFalse(snackTimeReceipt(Arr(listOf(row(1).put("meal", "lunch"))), setOf(1L), "16:15"))
        assertTrue(snackTimeReceipt(Arr(listOf(row(1).put("time", Obj.NULL))), setOf(1L), ""))
        val tooMany = (1L..201L).toSet()
        assertFalse(snackTimeReceipt(Arr(tooMany.map(::row)), tooMany, "16:15"))
    }

    @Test fun undoOnlyAcceptsNewDistinctReceiptsAndUnchangedReadbacks() {
        fun item(id: Long) = json("id" to id, "foodId" to 31L, "meal" to "snack",
            "time" to "11:30", "grams" to 100)
        val request = json("meal" to "snack", "items" to List(2) { item(1).ingredient() })
        val previous = listOf(item(1))
        fun receipt(a: Obj, b: Obj) = batchReceipt(Arr(listOf(a, b)), request, previous)
        assertNull(receipt(item(1), item(2)))
        assertNull(receipt(item(2), item(2)))
        assertNull(receipt(item(2), item(3).put("foodId", 4)))
        val added = requireNotNull(receipt(item(2), item(3))).first()
        assertTrue(added.matches(item(2)))
        assertFalse(added.matches(item(2).put("time", "12:00")))
        assertFalse(added.matches(item(2).put("grams", 90)))
    }

    @Test fun missingTrendSamplesSeparateLinesAndKeepIsolatedValues() {
        assertEquals(listOf(0..1, 3..3, 6..7), trendSegments(listOf(0, 1, 3, 6, 7)))
        assertTrue(trendSegments(emptyList()).isEmpty())
    }
}
