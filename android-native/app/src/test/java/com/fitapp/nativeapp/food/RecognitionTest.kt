package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class RecognitionTest {
    @Test fun cacheHitsAndReasoningAreSubsetsNotAdditionalTokens() {
        val data = json("tokensIn" to 500, "tokensOut" to 100, "cachedTokens" to 300, "reasoningTokens" to 25)
        val values = data.recognitionTokens().toMap()
        assertEquals("200", values["其中未命中"])
        assertEquals("600", values["合计"])
        assertEquals("25", values["其中思考"])
    }

    @Test fun historicalMissingAndZeroValuesStayDistinct() {
        val values = json("tokensIn" to 0, "cachedTokens" to 0).recognitionTokens().toMap()
        assertEquals("0", values["其中未命中"])
        assertEquals("未记录", values["其中思考"])
        assertEquals("未记录", values["合计"])
    }

    private val unknown = json("requests" to 2, "pricedRequests" to 0)
    private val mixed = json("requests" to 2, "pricedRequests" to 1)
    private val priced = json("requests" to 2, "pricedRequests" to 2)
    private val zero = json("requests" to 1, "cost" to 0)

    @Test fun unpricedSummaryExplainsThePriceListWithoutGuessingAModel() {
        val stats = json(
            "unpricedRequests" to 2, "unpricedTokens" to 4150,
            "byModel" to listOf(
                json("key" to "deepseek-unsupported", "unpricedRequests" to 1),
                json("key" to null, "unpricedRequests" to 1)
            )
        )
        assertEquals("另有 2 次（4,150 token）无法按 DeepSeek 价目表估算，未计价。", stats.unpricedRecognitionNote())
        assertNull(json("unpricedRequests" to 0).unpricedRecognitionNote())
        assertNull(Obj().unpricedRecognitionNote())
    }

    @Test fun unpricedSummaryDoesNotTurnMissingTokenCountsIntoZero() {
        val stats = json("unpricedRequests" to 1)
        assertEquals("另有 1 次无法按 DeepSeek 价目表估算，未计价。", stats.unpricedRecognitionNote())
        stats.put("unpricedTokens", 0)
        assertEquals("另有 1 次（0 token）无法按 DeepSeek 价目表估算，未计价。", stats.unpricedRecognitionNote())
    }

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
