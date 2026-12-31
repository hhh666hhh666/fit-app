package com.fitapp.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B6libraryTest {

    // R14-01: food editor route title
    @Test
    fun foodEditorTitleReflectsModeAndDraft() {
        assertEquals("新增食物", foodEditorTitle(0L, "", hasDraft = false))
        assertEquals("拍照识别", foodEditorTitle(0L, "recognize", hasDraft = false))
        assertEquals("确认识别结果", foodEditorTitle(0L, "recognize", hasDraft = true))
        assertEquals("编辑食物", foodEditorTitle(12L, "", hasDraft = false))
        assertEquals("复制为自定义", foodEditorTitle(12L, "copy", hasDraft = false))
    }

    // R14-02: import partial failure summary and input retention
    @Test
    fun parseFoodImportResultCountsAndKeepsInputOnFailure() {
        val raw = json(
            "imported" to 2,
            "skipped" to listOf("鸡蛋", "牛奶"),
            "failed" to listOf(
                json("name" to "燕麦", "reason" to "缺少 kcal"),
                json("name" to "", "reason" to "")
            )
        )
        val summary = parseFoodImportResult(raw)
        assertEquals(2, summary.imported)
        assertEquals(listOf("鸡蛋", "牛奶"), summary.skipped)
        assertEquals(2, summary.failed.size)
        assertEquals("成功 2 项 · 跳过 2 项 · 失败 2 项", summary.summaryText)
        assertTrue(summary.shouldKeepInput)
        assertEquals("（未命名）", summary.failed[1].name)
        assertEquals("未知原因", summary.failed[1].reason)
        assertEquals("燕麦：缺少 kcal\n（未命名）：未知原因", summary.failedText)
    }

    @Test
    fun parseFoodImportResultAllowsClearingInputWhenNoFailure() {
        val raw = json("imported" to 3, "skipped" to listOf("鸡蛋"), "failed" to emptyList<Any>())
        val summary = parseFoodImportResult(raw)
        assertEquals("成功 3 项 · 跳过 1 项 · 失败 0 项", summary.summaryText)
        assertFalse(summary.shouldKeepInput)
    }

    // R14-03: export preview truncation
    @Test
    fun buildExportPreviewMarksTruncationWithoutLosingLengthInfo() {
        val short = "a".repeat(100)
        val shortPreview = buildExportPreview(short, maxChars = 4096)
        assertFalse(shortPreview.truncated)
        assertEquals(100, shortPreview.totalChars)
        assertEquals(100, shortPreview.previewChars)
        assertEquals(short, shortPreview.preview)

        val long = "b".repeat(5000)
        val longPreview = buildExportPreview(long, maxChars = 4096)
        assertTrue(longPreview.truncated)
        assertEquals(5000, longPreview.totalChars)
        assertEquals(4096, longPreview.previewChars)
        assertEquals("b".repeat(4096), longPreview.preview)
    }

    // R14-04: combo collapsed summary
    @Test
    fun comboSummaryCountsDeletedSourcesAndCalories() {
        val combo = json(
            "id" to 1L,
            "name" to "早餐",
            "totalKcal" to 420.6,
            "items" to listOf(
                json("foodId" to 10L, "foodName" to "鸡蛋", "grams" to 100.0),
                json("foodId" to null, "foodName" to "已删牛奶", "grams" to 250.0)
            )
        )
        val summary = comboSummary(combo)
        assertEquals(2, summary.itemCount)
        assertEquals(1, summary.deletedCount)
        assertEquals("421 大卡", summary.kcalText)
    }

    // R14-05: duplicate combo food merge
    @Test
    fun findAndMergeComboDuplicateCombinesGramsAndConsolidatesRows() {
        val items = listOf(
            json("foodId" to 1L, "foodName" to "鸡胸肉", "unit" to "g", "grams" to "150"),
            json("foodId" to 2L, "foodName" to "米饭", "unit" to "g", "grams" to 100.0),
            json("foodId" to 1L, "foodName" to "鸡胸肉", "unit" to "g", "grams" to 50.0)
        )
        val food = json("id" to 1L, "name" to "鸡胸肉", "unit" to "g", "portionGrams" to 80.0)
        val dup = findComboDuplicate(items, food)
        assertNotNull(dup)
        assertEquals(200.0, dup!!.existingGrams!!, 0.001)
        assertEquals(80.0, dup.addedGrams, 0.001)
        assertEquals(280.0, dup.mergedGrams!!, 0.001)

        val merged = mergeComboItem(items, 1L, dup.mergedGrams!!)
        assertEquals(2, merged.size)
        assertEquals(1L, merged[0].getLong("foodId"))
        assertEquals(280.0, merged[0].getDouble("grams"), 0.001)
        assertEquals(2L, merged[1].getLong("foodId"))
    }

    @Test
    fun findComboDuplicateRejectsOverflowAndNullPortionUses100() {
        val foodNoPortion = json("id" to 9L, "name" to "水煮蛋", "unit" to "g", "portionGrams" to null)
        assertEquals(100.0, comboDefaultGrams(foodNoPortion), 0.001)

        val items = listOf(json("foodId" to 9L, "foodName" to "水煮蛋", "unit" to "g", "grams" to "9950"))
        val dup = findComboDuplicate(items, foodNoPortion)
        assertNotNull(dup)
        assertEquals(9950.0, dup!!.existingGrams!!, 0.001)
        assertNull(dup.mergedGrams)
    }

    // R14-06: combo dirty snapshot detection
    @Test
    fun comboDraftSnapshotNormalizesNumbersAndDetectsChanges() {
        val initial = listOf(json("foodId" to 1L, "grams" to 100.0))
        val formatted = listOf(json("foodId" to 1L, "grams" to "100 "))
        val editedGrams = listOf(json("foodId" to 1L, "grams" to "120"))

        assertEquals(
            comboDraftSnapshot("早餐", initial),
            comboDraftSnapshot(" 早餐 ", formatted)
        )
        assertNotEquals(
            comboDraftSnapshot("早餐", initial),
            comboDraftSnapshot("早餐", editedGrams)
        )
        assertNotEquals(
            comboDraftSnapshot("早餐", initial),
            comboDraftSnapshot("午餐", initial)
        )
    }

    // R15-01: duplicate recognition routing for editable vs preset
    @Test
    fun duplicateFoodActionDistinguishesPresetEditableAndUnknown() {
        assertNull(duplicateFoodAction(0L, "鸡蛋", "鸡蛋", false))
        assertNull(duplicateFoodAction(5L, "鸡蛋", "鸭蛋", false))

        val editable = duplicateFoodAction(5L, "鸡蛋", " 鸡蛋 ", false)
        assertNotNull(editable)
        assertEquals("直接编辑", editable!!.primaryLabel)
        assertEquals("food-edit", editable.primaryRoute)
        assertEquals("", editable.primaryArg)

        val preset = duplicateFoodAction(6L, "鸡胸肉", "鸡胸肉", true)
        assertNotNull(preset)
        assertEquals("复制后编辑", preset!!.primaryLabel)
        assertEquals("food-edit", preset.primaryRoute)
        assertEquals("copy", preset.primaryArg)

        val unknown = duplicateFoodAction(7L, "燕麦", "燕麦", null)
        assertNotNull(unknown)
        assertEquals("查看已有食物", unknown!!.primaryLabel)
        assertEquals("food-detail", unknown.primaryRoute)
    }

    // R15-02: uncertain and missing summary uses Chinese labels
    @Test
    fun recognitionSummaryUsesChineseLabelsAndDeduplicatesMissing() {
        val draft = json(
            "missing" to listOf("sodium", "protein"),
            "uncertain" to listOf("name", "saturatedFat", "sodium")
        )
        val fields = mapOf("sodium" to "", "protein" to "20")
        val summary = recognitionSummary(draft, fields)
        assertEquals(listOf("钠（mg）"), summary.missingLabels)
        assertEquals(listOf("食物名称", "饱和脂肪酸 (g)"), summary.uncertainLabels)
    }

    // R15-03: kcal/kJ conversion and per-serving hint with units
    @Test
    fun nutrientHintLineIncludesEquivalentAndServingUnit() {
        assertEquals(
            "≈ 418.4 千焦 · 每袋 50 大卡",
            nutrientHintLine("kcal", "100", 50.0, "袋", kjMode = false)
        )
        assertEquals(
            "≈ 100 大卡 · 每袋 50 大卡",
            nutrientHintLine("kcal", "100", 50.0, "袋", kjMode = true)
        )
        assertEquals(
            "每份 10 g",
            nutrientHintLine("protein", "20", 50.0, "", kjMode = false)
        )
        assertEquals("", nutrientHintLine("protein", "", 50.0, "份", kjMode = false))
    }

    // R15-04: GI expansion rule
    @Test
    fun shouldExpandNutrientGroupOpensGiOnlyWhenPopulatedOrUncertain() {
        val giEntries = mapOf("gi" to "GI")
        val lipidEntries = mapOf("saturatedFat" to "饱和脂肪酸 (g)")

        assertFalse(shouldExpandNutrientGroup("升糖指数", giEntries, mapOf("gi" to "")))
        assertTrue(shouldExpandNutrientGroup("升糖指数", giEntries, mapOf("gi" to "55")))
        assertFalse(shouldExpandNutrientGroup("脂类相关", lipidEntries, mapOf("saturatedFat" to "3")))
        assertTrue(shouldExpandNutrientGroup("脂类相关", lipidEntries, mapOf("saturatedFat" to "3"), setOf("saturatedFat")))
    }

    // R16-01: food detail preview baseline text
    @Test
    fun foodDetailServingTextExplainsTrialAndOriginalBaseline() {
        assertEquals("请选择有效份量", foodDetailServingText(null, "g"))
        assertEquals("以下数值均为每 100g", foodDetailServingText(100.0, "g"))
        assertEquals("以下数值均为每 100ml", foodDetailServingText(100.0, "ml"))
        assertEquals(
            "试算预览：以下数值按 150ml 折算（原始基准：每 100ml）",
            foodDetailServingText(150.0, "ml")
        )
    }

    // R16-03: deleted food vs temporary error classification
    @Test
    fun classifyFoodDetailErrorSeparatesNotFoundFromTemporaryFailure() {
        assertEquals(FoodDetailFailure.NOT_FOUND, classifyFoodDetailError(ApiError(404, "食物不存在")))
        assertEquals(FoodDetailFailure.TEMPORARY, classifyFoodDetailError(ApiError(503, "服务正在重启")))
        assertEquals(FoodDetailFailure.TEMPORARY, classifyFoodDetailError(ApiError(-2, "加载超时，请重试")))
        assertEquals(FoodDetailFailure.TEMPORARY, classifyFoodDetailError(IllegalStateException("boom")))
    }

    @Test fun giDoesNotScaleWithServingSize() {
        assertEquals("", nutrientHintLine("gi", "55", 50.0, "袋", kjMode = false))
    }

    @Test fun invalidImportResultCannotAuthorizeClearingInput() {
        val incomplete = json("imported" to 1, "skipped" to emptyList<String>())
        assertTrue(runCatching { parseFoodImportResult(incomplete) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun exportPreviewDoesNotSplitUnicodePairs() {
        val result = buildExportPreview("a\uD83D\uDE03b", maxChars = 2)
        assertEquals("a", result.preview)
        assertTrue(result.truncated)
    }

    @Test fun reviewedValuesDropOutOfUncertaintyButMissingFieldsRemain() {
        val draft = json("missing" to listOf("sodium"), "uncertain" to listOf("protein", "fat"))
        val summary = recognitionSummary(draft, mapOf("protein" to "3"), setOf("protein"))
        assertEquals(listOf("钠（mg）"), summary.missingLabels)
        assertEquals(listOf("脂肪（g）"), summary.uncertainLabels)
    }
}
