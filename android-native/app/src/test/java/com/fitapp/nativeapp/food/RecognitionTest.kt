package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class RecognitionTest {
    private val unknown = json("requests" to 2, "pricedRequests" to 0)
    private val mixed = json("requests" to 2, "pricedRequests" to 1)
    private val priced = json("requests" to 2, "pricedRequests" to 2)
    private val zero = json("requests" to 1, "cost" to 0)

    @Test fun unpricedDaysAreNotFree() {
        assertTrue(unknown.dailyRecognitionCost(zero).isNaN())
        assertTrue(mixed.dailyRecognitionCost(zero).isNaN())
        assertEquals(0f, priced.dailyRecognitionCost(zero), 0f)
    }

    @Test fun mixedRangesKeepKnownSubtotalsAndIdleDates() {
        assertEquals(0.003f, mixed.dailyRecognitionCost(json("requests" to 1, "cost" to 0.003)), 0f)
        assertEquals(0f, mixed.dailyRecognitionCost(json("requests" to 0, "cost" to 0)), 0f)
    }

    @Test fun missingFieldsDoNotCreateAZero() {
        assertTrue(priced.dailyRecognitionCost(json("requests" to 1)).isNaN())
        assertTrue(priced.dailyRecognitionCost(json("cost" to 0)).isNaN())
        assertTrue(Obj().dailyRecognitionCost(zero).isNaN())
    }
}
