package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 草稿存展示字段，POST/PUT 仍只传食物 ID 与份量。来源可能晚于编辑器打开才返回。
internal fun Obj.comboDraftItem(): Obj =
    ingredient().put("foodName", str("foodName")).also { row ->
        str("unit").takeIf(String::isNotBlank)?.let { row.put("unit", it) }
    }

internal fun Obj.comboUnit(sourceUnits: Map<Long, String>) =
    knownFoodUnit(sourceUnits[optLong("foodId")])

// 未记录不等于冲突。已有行允许原量保存，但同一来源的已知单位必须一致。
internal fun comboUnitConflicts(items: List<Obj>, sourceUnits: Map<Long, String>): Set<Long> =
    items.groupBy { it.optLong("foodId") }.filter { (id, rows) ->
        val units = rows.mapNotNull { it.str("unit").takeIf(String::isNotBlank) } + listOfNotNull(sourceUnits[id])
        units.any { it != "g" && it != "ml" } || units.distinct().size > 1
    }.keys

internal fun Obj.comboCandidateUnit(sourceUnits: Map<Long, String>): String? {
    val id = optLong("id")
    if (id <= 0 || has("foodId") || optBoolean("temporary")) return null
    val unit = catalogUnit() ?: return null
    val source = sourceUnits[id]
    return unit.takeIf { source == null || source == it }
}

internal fun comboAmountLabel(item: Obj): String = when {
    item.isNull("foodId") -> "来源已删除"
    else -> item.amount("grams") + (item.knownFoodUnit() ?: "（单位未记录）")
}

internal data class ComboSummary(val itemCount: Int, val deletedCount: Int, val kcalText: String)

internal fun comboSummary(c: Obj): ComboSummary {
    val rows = c.arr("items").objects()
    return ComboSummary(
        itemCount = rows.size,
        deletedCount = rows.count { it.isNull("foodId") },
        kcalText = "${c.amount("totalKcal", 0)} 大卡"
    )
}

internal fun comboDefaultGrams(food: Obj): Double =
    food.optDouble("portionGrams").takeIf { it.isFinite() && it > 0 } ?: 100.0

internal fun comboDraftSnapshot(name: String, items: List<Obj>): String {
    val rows = Arr()
    items.forEach { row ->
        val id = if (row.isNull("foodId")) -1L else row.optLong("foodId")
        val rawGrams = row.str("grams").trim()
        val normalizedGrams = rawGrams.foodValue()?.foodNumber() ?: rawGrams
        rows.put(Arr().apply {
            put(id)
            put(normalizedGrams)
        })
    }
    return Arr().apply {
        put(name.trim())
        put(rows)
    }.toString()
}

internal data class ComboDuplicateMerge(
    val foodId: Long,
    val foodName: String,
    val unit: String?,
    val existingGrams: Double?,
    val addedGrams: Double,
    val mergedGrams: Double?
)

internal fun findComboDuplicate(
    items: List<Obj>, food: Obj, sourceUnits: Map<Long, String> = emptyMap()
): ComboDuplicateMerge? {
    val fid = food.optLong("id")
    if (fid <= 0L) return null
    val matches = items.filter { !it.isNull("foodId") && it.optLong("foodId") == fid }
    if (matches.isEmpty()) return null
    val parsed = matches.map { portionWeight(it.str("grams"), false, 0.0) }
    val existingTotal = if (parsed.all { it != null }) parsed.filterNotNull().sum() else null
    val added = comboDefaultGrams(food)
    val unit = food.comboCandidateUnit(sourceUnits)?.takeIf { candidate ->
        matches.all { it.str("unit").isBlank() || it.knownFoodUnit() == candidate }
    }
    val merged = existingTotal?.takeIf { unit != null }?.let {
        (it + added).foodNumber().toDoubleOrNull()?.takeIf { sum -> sum in 0.01..9999.99 }
    }
    return ComboDuplicateMerge(
        foodId = fid,
        foodName = food.str("name").ifBlank { matches.first().str("foodName") },
        unit = unit,
        existingGrams = existingTotal,
        addedGrams = added,
        mergedGrams = merged
    )
}

// 确认框打开期间来源单位可能才返回。只执行用户确认过且仍然有效的同一份合并。
internal class PendingComboMerge(val offer: ComboDuplicateMerge, private val food: Obj) {
    fun confirm(items: List<Obj>, sourceUnits: Map<Long, String>): List<Obj>? {
        val amount = offer.mergedGrams ?: return null
        if (findComboDuplicate(items, food, sourceUnits) != offer) return null
        return mergeComboItem(items, offer.foodId, amount, offer.unit)
    }
}

internal fun mergeComboItem(
    items: List<Obj>, foodId: Long, mergedGrams: Double, unit: String? = null
): List<Obj> {
    var replaced = false
    val result = mutableListOf<Obj>()
    for (row in items) {
        if (!row.isNull("foodId") && row.optLong("foodId") == foodId) {
            if (!replaced) {
                val merged = Obj(row.toString()).put("grams", mergedGrams)
                if (unit != null) merged.put("unit", unit)
                result.add(merged)
                replaced = true
            }
        } else {
            result.add(row)
        }
    }
    return result
}

@Composable
internal fun ComboListCard(
    rows: List<Obj>,
    onEdit: (Obj) -> Unit,
    onDelete: (Obj) -> Unit
) {
    var menuId by remember { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = 15.dp, vertical = 4.dp)) {
        rows.forEachIndexed { index, combo ->
            val id = combo.optLong("id")
            val summary = comboSummary(combo)
            if (index > 0) HorizontalDivider(thickness = 0.dp, color = LineColor)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 70.dp)
                    .fitClick(PressStyle.Text, enabled = id > 0, role = Role.Button, onClickLabel = "打开组合菜单") {
                        menuId = id
                    }.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(combo.str("name"), style = FitType.body, color = Ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Num("${summary.itemCount} 样 · ${summary.kcalText}", size = 13, color = Muted)
                    if (summary.deletedCount > 0) Label("含 ${summary.deletedCount} 项已删", size = 12, color = Danger)
                }
                FitIcon(Glyph.ChevronRight, LoginHint, Modifier.size(18.dp))
            }
        }
    }
    val id = menuId ?: return
    // 刷新可能改变顺序或移除条目。只对仍能按 ID 唯一定位的最新组合操作。
    val target = rows.singleOrNull { it.optLong("id") == id }
    if (target == null) {
        SideEffect { menuId = null }
        return
    }
    fun choose(action: (Obj) -> Unit) {
        if (menuId != id) return
        menuId = null
        action(target)
    }
    FoodChoiceSheet(
        dismiss = { menuId = null },
        choices = listOf("编辑" to { choose(onEdit) }, "删除" to { choose(onDelete) })
    )
}

@Composable
internal fun ComboContents(c: Obj) {
    c.arr("items").objects().forEach { item ->
        Line {
            Label(item.str("foodName"), Modifier.weight(1f))
            Label(comboAmountLabel(item), color = Muted)
        }
    }
}

@Composable
internal fun ComboEditor(
    app: FitApp, existing: Obj, sourceUnits: Map<Long, String> = emptyMap(), close: () -> Unit
) {
    var title by remember { mutableStateOf(existing.str("name")) }
    var items by remember { mutableStateOf(existing.arr("items").objects().map { Obj(it.toString()) }) }
    var query by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var pendingMerge by remember { mutableStateOf<PendingComboMerge?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var sheetVersion by remember { mutableIntStateOf(0) }
    val id = existing.optLong("id")
    val initialSnapshot = remember(existing) {
        comboDraftSnapshot(existing.str("name"), existing.arr("items").objects())
    }
    val dirty = remember(title, items, initialSnapshot) {
        comboDraftSnapshot(title, items) != initialSnapshot
    }
    fun requestClose() {
        if (saving) {
            sheetVersion++
            return
        }
        if (dirty) confirmDiscard = true else close()
    }
    key(sheetVersion) {
        Sheet(if (id > 0) "编辑组合" else "新组合", ::requestClose) {
            Field(title, { title = it.take(64) }, "组合名，例如「工作日早餐」", enabled = !saving)
            val conflicts = comboUnitConflicts(items, sourceUnits)
            items.forEachIndexed { index, it ->
                FoodRule()
                Line {
                    Label(it.str("foodName"), Modifier.weight(1f))
                    if (!saving) Chip("移除") { items = items.filterIndexed { i, _ -> i != index } }
                }
                if (it.isNull("foodId")) Label("已下架，请先移除", color = Danger)
                else Line {
                    Field(it.str("grams"), { n ->
                        items = items.mapIndexed { i, row -> if (i == index) Obj(row.toString()).put("grams", n) else row }
                    }, "份量", Modifier.weight(1f), numeric = true, enabled = !saving)
                    if (it.optLong("foodId") in conflicts) Label("单位冲突", color = Danger)
                    else Label(it.comboUnit(sourceUnits) ?: "单位未记录")
                }
                if (it.optLong("foodId") in conflicts) Label("请移除后重新选择该食物", size = 12, color = Danger)
            }
            if (!saving) Chip(if (pick) "收起" else "＋ 添加食物") { pick = !pick }
            if (pick && !saving) {
                Field(query, { query = it }, "搜索食物")
                FoodSearch(app, query) { food ->
                    val fid = food.optLong("id")
                    val unit = food.comboCandidateUnit(sourceUnits) ?: run {
                        app.toast("计量单位不明确，请先核对食物库")
                        return@FoodSearch
                    }
                    val dup = findComboDuplicate(items, food, sourceUnits)
                    if (dup != null) {
                        when {
                            dup.unit == null -> app.toast("计量单位不明确，请先核对食物库")
                            dup.existingGrams == null -> app.toast("「${dup.foodName}」已在组合中，请先填写有效份量")
                            dup.mergedGrams == null -> app.toast("合并后超过 9999.99${dup.unit}，请直接修改份量")
                            else -> pendingMerge = PendingComboMerge(dup, food)
                        }
                    } else {
                        items = items + json(
                            "foodId" to fid,
                            "foodName" to food.str("name"),
                            "unit" to unit,
                            "grams" to comboDefaultGrams(food)
                        )
                        pick = false
                        query = ""
                    }
                }
            }
            val ready = conflicts.isEmpty() && items.isNotEmpty() && items.all {
                it.optLong("foodId") > 0 && portionWeight(it.str("grams"), false, 0.0) != null
            }
            Action("保存组合", Modifier.fillMaxWidth(), !saving && title.isNotBlank() && ready) {
                if (saving || pendingMerge != null) return@Action
                if (comboUnitConflicts(items, sourceUnits).isNotEmpty()) {
                    app.toast("食物单位发生变化，请核对后再保存")
                    return@Action
                }
                val payloadItems = items.map { row ->
                    val weight = portionWeight(row.str("grams"), false, 0.0) ?: run {
                        app.toast("请核对「${row.str("foodName")}」的份量")
                        return@Action
                    }
                    json("foodId" to row.getLong("foodId"), "grams" to weight)
                }
                saving = true
                val body = json("name" to title.trim(), "items" to Arr(payloadItems))
                app.run {
                    try {
                        if (id > 0) app.put("/combos/$id", body) else app.post("/combos", body)
                        close()
                    } finally { saving = false }
                }
            }
        }
    }
    pendingMerge?.let { pending ->
        val merge = pending.offer
        val existingText = merge.existingGrams?.foodNumber().orEmpty()
        val addedText = merge.addedGrams.foodNumber()
        val mergedGrams = merge.mergedGrams ?: return@let
        val mergedText = mergedGrams.foodNumber()
        Confirm(
            "合并重复食物",
            "「${merge.foodName}」已在组合中，当前 $existingText${merge.unit}。确认后将再加入 $addedText${merge.unit}，合并为 $mergedText${merge.unit}。",
            { pendingMerge = null },
            "合并份量"
        ) {
            if (pendingMerge !== pending || saving) return@Confirm
            pendingMerge = null
            val merged = pending.confirm(items, sourceUnits)
            if (merged == null) app.toast("份量或单位已变化，请核对后重新选择")
            else {
                items = merged
                pick = false
                query = ""
            }
        }
    }
    if (confirmDiscard) {
        Confirm(
            "放弃未保存的改动？",
            "组合内容尚未保存，关闭后修改将丢失。",
            {
                confirmDiscard = false
                // 手势或遮罩关闭会先隐藏 Material 弹层，继续编辑时重新挂载并保留外侧草稿。
                sheetVersion++
            },
            "放弃",
            true
        ) {
            confirmDiscard = false
            close()
        }
    }
}
