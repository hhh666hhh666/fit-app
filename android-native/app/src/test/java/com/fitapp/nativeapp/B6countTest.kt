package com.fitapp.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDateTime

class B6countTest {

    private fun food(
        id: Long = 1L,
        name: String = "鸡蛋",
        preset: Boolean = false,
        kcal: Double = 144.0,
        portionLabel: String? = null,
        portionGrams: Double? = null
    ): Obj = json(
        "id" to id,
        "name" to name,
        "preset" to preset,
        "unit" to "g",
        "kcal" to kcal,
        "protein" to 13.0,
        "carb" to 1.0,
        "fat" to 9.0
    ).apply {
        if (portionLabel != null) put("portionLabel", portionLabel)
        if (portionGrams != null) put("portionGrams", portionGrams)
    }

    @Test
    fun unitOnlyPieceAllowedWhileCountingButRequiredOnFinish() {
        val midSession = validatePieceInput("碗", "", count = 2, unitSuffix = "g", requireWeight = false)
        assertTrue(midSession.valid)
        assertEquals("碗", midSession.cleanUnit)
        assertNull(midSession.piece)
        assertNull(midSession.message)

        val finishing = validatePieceInput("碗", "", count = 2, unitSuffix = "g", requireWeight = true)
        assertFalse(finishing.valid)
        assertNull(finishing.piece)
        assertNotNull(finishing.message)

        val zeroWeight = validatePieceInput("碗", "0", count = 2, unitSuffix = "g", requireWeight = false)
        assertFalse(zeroWeight.valid)

        val overflow = validatePieceInput("碗", "100", count = 120, unitSuffix = "g", requireWeight = false)
        assertFalse(overflow.valid)
        for (raw in listOf("0.005", "1.999", "9999.999", "10000", "1e3", "-2", "NaN", "Infinity")) {
            assertFalse(raw, validatePieceInput("杯", raw, count = 0, unitSuffix = "ml", requireWeight = false).valid)
        }
        assertTrue(validatePieceInput("杯", "0.01", count = 1, unitSuffix = "ml", requireWeight = true).valid)
    }

    @Test
    fun incompleteWeightsNeverProduceDefiniteCaloriesAndRoundTripNullPiece() {
        val unweighed = CountFood(food(id = 10, name = "坚果", kcal = 600.0), count = 3, unit = "抓", piece = null)
        assertNull(unweighed.grams)
        assertNull(unweighed.knownNutrient("kcal"))
        assertTrue(runCatching { unweighed.request() }.isFailure)

        val weighed = CountFood(food(id = 11, name = "鸡胸肉", kcal = 165.0), count = 2, unit = "块", piece = 75.0)
        assertEquals(150.0, weighed.grams!!, 0.001)
        assertEquals(247.5, weighed.knownNutrient("kcal")!!, 0.001)

        val session = Eating("2026-12-27", "12:00", "lunch", listOf(unweighed, weighed))
        assertTrue(session.hasIncompleteWeights)
        assertEquals(1, session.missingWeightCount)
        assertNull(session.completeNutrient("kcal"))
        assertEquals(247.5, session.knownTotal("kcal")!!, 0.001)

        val restored = Eating.restore(session.snapshot())
        assertEquals("抓", restored.foods[0].unit)
        assertNull(restored.foods[0].piece)
        assertEquals(3, restored.foods[0].count)
        assertEquals(75.0, restored.foods[1].piece!!, 0.001)
    }

    @Test
    fun completeSessionProducesDefiniteTotalCalories() {
        val a = CountFood(food(id = 1, name = "鸡蛋", kcal = 144.0), count = 2, unit = "个", piece = 50.0)
        val b = CountFood(food(id = 2, name = "牛奶", kcal = 60.0), count = 1, unit = "杯", piece = 250.0)
        val session = Eating("2026-12-27", "08:00", "breakfast", listOf(a, b))
        assertFalse(session.hasIncompleteWeights)
        assertEquals(294.0, session.completeNutrient("kcal")!!, 0.001)
        assertEquals(2, session.request().getJSONArray("items").length())
    }

    @Test
    fun customUnitAllowsUpToEightCharactersAndRejectsNine() {
        val eight = "小勺平装满满一匙"
        assertEquals(8, eight.length)
        val ok = validatePieceInput(" $eight ", "12.5", count = 2, unitSuffix = "g", requireWeight = true)
        assertTrue(ok.valid)
        assertEquals(eight, ok.cleanUnit)
        assertEquals(12.5, ok.piece!!, 0.001)

        val request = CountFood(food(id = 3), count = 2, unit = " $eight ", piece = 12.5).request()
        assertEquals(eight, request.getString("portionUnit"))

        val nine = "小勺平装满满一匙头"
        assertEquals(9, nine.length)
        assertFalse(validatePieceInput(nine, "12.5", count = 2, unitSuffix = "g", requireWeight = true).valid)
        assertTrue(runCatching { CountFood(food(id = 3), count = 2, unit = nine, piece = 12.5).request() }.isFailure)
        assertFalse(validatePieceInput("   ", "10", count = 1, unitSuffix = "g", requireWeight = false).valid)
    }

    @Test
    fun customFoodPortionSyncIsOptionalAndDefaultsToFalse() {
        val withoutPortion = CountFood(food(id = 20, preset = false))
        assertTrue(withoutPortion.canSave)
        assertFalse(withoutPortion.savePortion)

        val withPortion = CountFood(food(id = 21, preset = false, portionLabel = "碗", portionGrams = 180.0))
        assertTrue(withPortion.canSave)
        assertFalse(withPortion.savePortion)

        val preset = CountFood(food(id = 22, preset = true, portionLabel = "个", portionGrams = 50.0))
        assertFalse(preset.canSave)
        assertFalse(preset.savePortion)

        val temporary = CountFood(food(id = 0, preset = false))
        assertFalse(temporary.canSave)
        assertFalse(temporary.savePortion)

        val optedIn = Eating("2026-12-27", "18:00", "dinner", listOf(withPortion.copy(savePortion = true)))
        val restored = Eating.restore(optedIn.snapshot())
        assertTrue(restored.foods.single().savePortion)
    }

    @Test
    fun updatingServingNeverOverwritesNewerLibraryValues() {
        val base = food(id = 21, portionLabel = "碗", portionGrams = 180.0).put("unit", "ml")
        val draft = CountFood(base, count = 2, piece = 150.0, unit = "杯")
        assertEquals(PortionSync.SKIP, draft.portionSync(base))
        assertEquals(300.0, draft.request().getDouble("grams"), 0.0)
        val sync = draft.copy(savePortion = true)
        assertEquals(PortionSync.UPDATE, sync.portionSync(base))
        assertEquals(PortionSync.SKIP, sync.copy(count = 0).portionSync(base))
        val latest = Obj(base.toString()).put("portionGrams", 200.0)
        assertEquals(PortionSync.CONFLICT, sync.portionSync(latest))
        latest.put("portionGrams", 150.0).put("portionLabel", "杯")
        assertEquals(PortionSync.SKIP, sync.portionSync(latest))
        assertEquals(PortionSync.CONFLICT, sync.portionSync(latest.put("unit", "g")))
        val unweighed = CountFood(food(id = 22), count = 1, piece = 50.0, savePortion = true)
        assertEquals(PortionSync.UPDATE, unweighed.portionSync(unweighed.food))
        assertEquals(PortionSync.CONFLICT, unweighed.portionSync(base))
    }

    @Test
    fun countingHeaderUsesStartThenElapsedAndKeepsTheDateOvernight() {
        val now = LocalDateTime.of(2026, 12, 29, 10, 5, 10)
        assertEquals("10:05 开始", eatingClock("2026-12-29", "10:05", now))
        assertEquals("10:04 开始 · 吃了 1 分钟", eatingClock("2026-12-29", "10:04", now))
        assertEquals("2026-12-28 23:04 开始 · 吃了 11 小时 1 分", eatingClock("2026-12-28", "23:04", now))
        assertEquals("10:06 开始", eatingClock("2026-12-29", "10:06", now))
    }

    @Test
    fun elapsedEatingLabelHandlesMinutesHoursCrossMidnightAndInvalidClock() {
        assertEquals("刚开吃", elapsedEatingLabel("2026-12-27", "12:00", LocalDateTime.of(2026, 12, 27, 12, 0, 45)))
        assertEquals("已吃 1 分钟", elapsedEatingLabel("2026-12-27", "12:00", LocalDateTime.of(2026, 12, 27, 12, 1, 0)))
        assertEquals("已吃 42 分钟", elapsedEatingLabel("2026-12-27", "12:00", LocalDateTime.of(2026, 12, 27, 12, 42, 10)))
        assertEquals("已吃 1 小时", elapsedEatingLabel("2026-12-27", "12:00", LocalDateTime.of(2026, 12, 27, 13, 0, 0)))
        assertEquals("已吃 1 小时 15 分钟", elapsedEatingLabel("2026-12-27", "12:00", LocalDateTime.of(2026, 12, 27, 13, 15, 0)))
        assertEquals("已吃 15 分钟", elapsedEatingLabel("2026-12-27", "23:55", LocalDateTime.of(2026, 12, 28, 0, 10, 0)))
        assertNull(elapsedEatingLabel("2026-12-27", "12:10", LocalDateTime.of(2026, 12, 27, 12, 5, 0)))
        assertNull(elapsedEatingLabel("bad-date", "12:00", LocalDateTime.of(2026, 12, 27, 12, 5, 0)))
        assertNull(elapsedEatingLabel("2026-12-27", "12:01", LocalDateTime.of(2026, 12, 27, 12, 0, 59)))
    }

    @Test
    fun recognitionDetailErrorClassifiesRetryableVersusPermanent() {
        val notFound = classifyRecognitionDetailError(ApiError(404, "资源不存在"))
        assertFalse(notFound.retryable)
        assertTrue(notFound.title.contains("找不到"))

        val forbidden = classifyRecognitionDetailError(ApiError(403, "当前访问受限"))
        assertFalse(forbidden.retryable)
        assertTrue(forbidden.title.contains("无权"))

        val unauthorized = classifyRecognitionDetailError(ApiError(401, "登录已失效"))
        assertFalse(unauthorized.retryable)
        assertTrue(unauthorized.title.contains("登录已失效"))

        val badRequest = classifyRecognitionDetailError(ApiError(400, "参数错误"))
        assertFalse(badRequest.retryable)
        assertTrue(badRequest.title.contains("无效"))

        assertTrue(classifyRecognitionDetailError(ApiError(429, "请求过于频繁")).retryable)
        assertTrue(classifyRecognitionDetailError(ApiError(-2, "加载失败，请检查网络后重试")).retryable)
        assertTrue(classifyRecognitionDetailError(ApiError(503, "服务正在重启，请稍后重试")).retryable)
        assertTrue(classifyRecognitionDetailError(SocketTimeoutException("timeout")).retryable)
        assertTrue(classifyRecognitionDetailError(IOException("offline")).retryable)
    }

    @Test
    fun dailyRecognitionCostSeparatesRealZeroFromUnpricedAndBreaksCurve() {
        val allUnpriced = json("requests" to 2, "pricedRequests" to 0)
        assertTrue(allUnpriced.dailyRecognitionCost(json("requests" to 1, "cost" to 0.0)).isNaN())

        val allPriced = json("requests" to 3, "pricedRequests" to 3)
        assertEquals(0f, allPriced.dailyRecognitionCost(json("requests" to 2, "cost" to 0.0)), 0f)
        assertEquals(0f, allPriced.dailyRecognitionCost(json("requests" to 0, "cost" to 0.0)), 0f)

        val mixed = json("requests" to 4, "pricedRequests" to 2)
        assertEquals(0f, mixed.dailyRecognitionCost(json("requests" to 0, "cost" to 0.0)), 0f)
        assertTrue(mixed.dailyRecognitionCost(json("requests" to 2, "cost" to 0.0)).isNaN())
        assertEquals(0.12f, mixed.dailyRecognitionCost(json("requests" to 1, "cost" to 0.12)), 0.0001f)
        assertTrue(mixed.dailyRecognitionCost(json("requests" to 1, "cost" to null)).isNaN())
        assertEquals(0f, mixed.dailyRecognitionCost(json("requests" to 1, "cost" to 0.0, "pricedRequests" to 1)), 0f)
        assertTrue(mixed.dailyRecognitionCost(json("requests" to 1, "cost" to 0.0, "pricedRequests" to 0)).isNaN())
        assertTrue(mixed.dailyRecognitionCost(json("requests" to 2, "cost" to 0.0, "unpricedRequests" to 1)).isNaN())

        assertEquals(0f, mixed.dailyRecognitionCost(json("requests" to 2, "cost" to 0.0, "unpricedRequests" to 0)), 0f)
        assertTrue(mixed.dailyRecognitionCost(json("requests" to 1, "cost" to 0.1, "unpricedRequests" to 1)).isNaN())
        val series = listOf(0f, 0.2f, Float.NaN, Float.NaN, 0.1f, Float.NaN, 0f)
        val segments = trendSegments(series.indices.filter { series[it].isFinite() })
        assertEquals(listOf(0..1, 4..4, 6..6), segments)
        assertEquals(.01f, zeroBasedTrendCeiling(0f, fractional = true), 0f)
        assertEquals(.0023f, zeroBasedTrendCeiling(.002f, fractional = true), .000001f)
        assertEquals(1f, zeroBasedTrendCeiling(.002f, fractional = false), 0f)
    }
}
