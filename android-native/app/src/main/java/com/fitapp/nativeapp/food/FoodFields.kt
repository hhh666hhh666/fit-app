package com.fitapp.nativeapp

internal val nutrientGroups = linkedMapOf(
    "脂类相关" to mapOf(
        "saturatedFat" to "饱和脂肪酸 (g)",
        "transFat" to "反式脂肪酸 (g)",
        "monoFat" to "单不饱和脂肪酸 (g)",
        "polyFat" to "多不饱和脂肪酸 (g)",
        "cholesterol" to "胆固醇 (mg)"
    ),
    "碳水相关" to mapOf(
        "sugar" to "糖 (g)",
        "fiber" to "膳食纤维 (g)",
        "solubleFiber" to "可溶性膳食纤维 (g)",
        "insolubleFiber" to "不溶性膳食纤维 (g)",
        "starch" to "淀粉 (g)",
        "lactose" to "乳糖 (g)"
    ),
    "维生素" to mapOf(
        "va" to "维生素A (μg RE)",
        "vd" to "维生素D (μg)",
        "ve" to "维生素E (mg α-TE)",
        "vb1" to "维生素B1 (mg)",
        "vb2" to "维生素B2 (mg)",
        "vb6" to "维生素B6 (mg)",
        "vb12" to "维生素B12 (μg)",
        "vc" to "维生素C (mg)",
        "niacin" to "烟酸 (mg)",
        "folate" to "叶酸 (μg DFE)",
        "pantothenic" to "泛酸 (mg)",
        "biotin" to "生物素 (μg)"
    ),
    "矿物质" to mapOf(
        "calcium" to "钙 (mg)",
        "phosphorus" to "磷 (mg)",
        "potassium" to "钾 (mg)",
        "magnesium" to "镁 (mg)",
        "iron" to "铁 (mg)",
        "zinc" to "锌 (mg)",
        "iodine" to "碘 (μg)",
        "selenium" to "硒 (μg)",
        "copper" to "铜 (mg)",
        "manganese" to "锰 (mg)",
        "fluoride" to "氟 (mg)",
        "chromium" to "铬 (μg)",
        "molybdenum" to "钼 (μg)"
    ),
    "理化成分" to mapOf(
        "water" to "水分 (g)",
        "ash" to "灰分 (g)",
        "alcohol" to "乙醇 (g)",
        "organicAcid" to "有机酸 (g)"
    )
)
internal val extraNutrients = nutrientGroups.values.flatMap { it.keys } + "gi"

internal const val KjPerKcal = 4.184

private val unitParens = Regex("""[（(]([^（）()]+)[）)]\s*$""")

internal fun foodFieldLabel(key: String): String = when (key) {
    "name" -> "食物名称"
    "gi" -> "GI"
    else -> nutrientLabels[key]
        ?: nutrientGroups.values.firstNotNullOfOrNull { it[key] }
        ?: key
}

internal fun nutrientDisplayUnit(key: String): String {
    if (key == "kcal") return "大卡"
    val label = nutrientLabels[key] ?: nutrientGroups.values.firstNotNullOfOrNull { it[key] } ?: return ""
    return unitParens.find(label)?.groupValues?.get(1)?.trim().orEmpty()
}

internal fun nutrientHintLine(
    key: String,
    input: String,
    portionGrams: Double?,
    portionName: String,
    kjMode: Boolean
): String {
    // GI 是无量纲指数，改变份量不能按克数等比例缩放。
    if (key == "gi") return ""
    val value = input.foodValue() ?: return ""
    val energy = key == "kcal"
    val servingLabel = portionName.trim().ifBlank { "份" }
    val unit = nutrientDisplayUnit(key)
    val equivalent = when {
        !energy -> ""
        kjMode -> "≈ ${value.foodNumber()} 大卡"
        else -> "≈ ${(value * KjPerKcal).foodNumber()} 千焦"
    }
    val perServing = if (portionGrams != null && portionGrams > 0) {
        val amount = (value * portionGrams / 100.0).foodNumber()
        if (unit.isNotEmpty()) "每$servingLabel $amount $unit" else "每$servingLabel $amount"
    } else ""
    return listOf(equivalent, perServing).filter(String::isNotBlank).joinToString(" · ")
}

internal fun shouldExpandNutrientGroup(
    group: String,
    entries: Map<String, String>,
    fields: Map<String, String>,
    uncertainKeys: Set<String> = emptySet()
): Boolean {
    if (entries.keys.any { it in uncertainKeys }) return true
    return group == "升糖指数" && entries.keys.any { !fields[it].isNullOrBlank() }
}

internal fun foodEditorTitle(id: Long, arg: String, hasDraft: Boolean = false): String = when {
    arg == "copy" -> "复制为自定义"
    id > 0 -> "编辑食物"
    arg == "recognize" && hasDraft -> "确认识别结果"
    arg == "recognize" -> "拍照识别"
    else -> "新增食物"
}

internal data class RecognitionSummary(
    val missingLabels: List<String>,
    val uncertainLabels: List<String>
)

internal fun recognitionSummary(
    draft: Obj, fields: Map<String, String>, checked: Set<String> = emptySet()
): RecognitionSummary {
    val missingKeys = draft.arr("missing").texts().filter { fields[it].isNullOrBlank() }.distinct()
    val missingSet = missingKeys.toSet()
    val uncertainKeys = draft.arr("uncertain").texts().distinct().filterNot { it in missingSet || it in checked }
    return RecognitionSummary(
        missingLabels = missingKeys.map(::foodFieldLabel),
        uncertainLabels = uncertainKeys.map(::foodFieldLabel)
    )
}

internal data class DuplicateFoodAction(
    val id: Long,
    val name: String,
    val preset: Boolean?,
    val message: String,
    val primaryLabel: String,
    val primaryRoute: String,
    val primaryArg: String
)

internal fun duplicateFoodAction(
    dupId: Long,
    dupName: String,
    currentName: String,
    preset: Boolean?
): DuplicateFoodAction? {
    val targetName = dupName.trim()
    if (dupId <= 0L || targetName.isEmpty() || currentName.trim() != targetName) return null
    return when (preset) {
        true -> DuplicateFoodAction(
            id = dupId,
            name = targetName,
            preset = true,
            message = "已有同名预置食物「$targetName」，预置项只读，可查看或复制后编辑。",
            primaryLabel = "复制后编辑",
            primaryRoute = "food-edit",
            primaryArg = "copy"
        )
        false -> DuplicateFoodAction(
            id = dupId,
            name = targetName,
            preset = false,
            message = "已有同名食物「$targetName」，建议查看或直接修改已有条目，避免重复创建。",
            primaryLabel = "直接编辑",
            primaryRoute = "food-edit",
            primaryArg = ""
        )
        null -> DuplicateFoodAction(
            id = dupId,
            name = targetName,
            preset = null,
            message = "已有同名食物「$targetName」，建议先查看已有条目或改名后再保存。",
            primaryLabel = "查看已有食物",
            primaryRoute = "food-detail",
            primaryArg = ""
        )
    }
}

internal fun foodWritePayload(fields: Map<String, String>, sourceId: Long? = null): Obj {
    val name = fields["name"].orEmpty().trim()
    require(name.length in 1..64) { "请填写 1 至 64 字的食物名称" }
    val aliases = fields["aliases"].orEmpty().split('，',',','、','\n').map { it.trim() }
        .filter(String::isNotEmpty).distinct().filter { it != name }
    require(aliases.size <= 10) { "别名最多 10 个" }
    val result = json("name" to name, "aliases" to Arr(aliases), "unit" to (fields["unit"] ?: "g"))
    if (sourceId != null) result.put("copyImageFrom", sourceId)
    fields["cookState"]?.takeIf { it in listOf("raw","cooked") }?.let { result.put("cookState",it) }
    val serving = fields["portionGrams"].orEmpty()
    if (serving.isNotBlank()) {
        val weight = serving.positiveFoodValue()
        require(weight != null && weight in 0.01..99999.99) { "请填写有效的每份重量" }
        result.put("portionGrams",weight).put("portionLabel",fields["portionLabel"].orEmpty().trim().ifBlank { "份" })
    }
    (nutrientLabels.keys + extraNutrients).forEach { key ->
        val raw = fields[key].orEmpty()
        if (key in nutrientLabels || raw.isNotBlank()) {
            val value = raw.foodValue()
            require(value != null) { "请核对${nutrientLabels[key] ?: key}，数值不能为负" }
            result.put(key,value)
        }
    }
    return result
}

internal fun Obj.foodFields(): Map<String,String> = buildMap {
    put("name",str("name"))
    put("unit",foodUnit())
    put("aliases",arr("aliases").texts().joinToString("，"))
    put("cookState",str("cookState"))
    put("portionLabel",if (str("portionLabel").isEmpty()) "" else portionName())
    (nutrientLabels.keys + extraNutrients + "portionGrams").forEach { put(it,str(it)) }
}
