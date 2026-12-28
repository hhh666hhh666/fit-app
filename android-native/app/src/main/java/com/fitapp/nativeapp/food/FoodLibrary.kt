package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException

internal const val ExportPreviewLimit = 4096

internal data class ExportPreview(
    val preview: String,
    val truncated: Boolean,
    val totalChars: Int,
    val previewChars: Int
)

internal fun buildExportPreview(text: String, maxChars: Int = ExportPreviewLimit): ExportPreview {
    val limit = maxChars.coerceAtLeast(0)
    val truncated = text.length > limit
    val end = if (truncated && limit > 0 && text[limit - 1].isHighSurrogate()) limit - 1 else limit
    val preview = if (truncated) text.take(end) else text
    return ExportPreview(preview, truncated, text.length, preview.length)
}

internal data class ImportFailure(val name: String, val reason: String)

internal data class ImportSummary(
    val imported: Int,
    val skipped: List<String>,
    val failed: List<ImportFailure>
) {
    val summaryText: String get() = "成功 $imported 项 · 跳过 ${skipped.size} 项 · 失败 ${failed.size} 项"
    val shouldKeepInput: Boolean get() = failed.isNotEmpty()
    val failedText: String get() = failed.joinToString("\n") { "${it.name}：${it.reason}" }
}

internal fun parseFoodImportResult(result: Obj): ImportSummary {
    // 仅当响应合同完整时才允许清空原始输入，格式异常不能当作 0 条失败。
    require(result.opt("imported") is Number && result.optInt("imported", -1) >= 0 &&
        result.optJSONArray("failed") != null && result.optJSONArray("skipped") != null) {
        "导入结果不完整，已保留原文。请先核对食物库。"
    }
    val rawFailed = result.arr("failed")
    val failed = List(rawFailed.length()) { i ->
        val row = rawFailed.optJSONObject(i)
        ImportFailure(
            name = row?.str("name").orEmpty().trim().ifBlank { "（未命名）" },
            reason = row?.str("reason").orEmpty().trim().ifBlank { "未知原因" }
        )
    }
    return ImportSummary(
        imported = result.optInt("imported").coerceAtLeast(0),
        skipped = result.arr("skipped").texts(),
        failed = failed
    )
}

internal enum class FoodDetailFailure { NOT_FOUND, TEMPORARY }

internal fun classifyFoodDetailError(error: Throwable): FoodDetailFailure =
    if (error is ApiError && error.code == 404) FoodDetailFailure.NOT_FOUND
    else FoodDetailFailure.TEMPORARY

internal fun foodDetailServingText(grams: Double?, unit: String): String = when {
    grams == null -> "请选择有效份量"
    grams == 100.0 -> "以下数值均为每 100$unit"
    else -> "试算预览：以下数值按 ${grams.foodNumber()}$unit 折算（原始基准：每 100$unit）"
}

@Composable
internal fun FoodCreateButton(label: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier.heightIn(min = 48.dp).clickable(source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.glassFrame(CircleShape).indication(source, LocalIndication.current)
                .heightIn(min = 39.dp).padding(horizontal = 13.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = Ink)
            Label(label, size = 14, bold = true)
        }
    }
}

@Composable
internal fun FoodLibrary(app: FitApp) {
    var query by rememberSaveable { mutableStateOf("") }
    var combos by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Obj?>(null) }
    var combo by remember { mutableStateOf<Obj?>(null) }
    var expandedComboId by rememberSaveable { mutableStateOf<Long?>(null) }
    val foods = androidx.compose.foundation.lazy.rememberLazyListState()
    if (!combos) {
        FoodCatalog(app, foods, query, { query = it }, { combos = true }, { dialog = it })
    } else {
        Page(app, "食物组合", restoreList = true, actions = {
            FoodCreateButton("新建") { combo = Obj() }
        }) {
            Segments(listOf("食物", "组合"), 1, Modifier.fillMaxWidth()) { combos = it == 1 }
            NutritionLoad(app, "combos", request = { (app.get("/combos") as Arr).objects() }) { rows ->
                if (rows.isEmpty()) EmptyCard("还没有组合", "点右上角「新建」，或在记录一餐时点「存为组合」。")
                else ComboListCard(
                    rows, expandedComboId, onExpand = { expandedComboId = it },
                    onEdit = { combo = it }, onDelete = { deleting = it }
                )
            }
            Label("组合里每种食物的份量固定。\n修改组合不影响历史饮食记录。", size = 13, color = Muted)
        }
    }
    if (dialog.isNotEmpty()) DataExchange(app, dialog) { dialog = "" }
    deleting?.let { target ->
        Confirm("删除组合", "删除「${target.str("name")}」后无法恢复，已记的饮食不受影响。",
            { deleting = null }, "删除", true) {
            deleting = null
            app.run { app.delete("/combos/${target.getLong("id")}") }
        }
    }
    combo?.let { ComboEditor(app, it) { combo = null } }
}

@Composable
internal fun FoodSearch(app: FitApp, query: String, choose: (Obj) -> Unit) {
    var page by rememberSaveable(query) { mutableIntStateOf(0) }
    val q = Uri.encode(query.trim())
    val size = 30
    NutritionLoad(app, q to page, 200, request = {
        (app.get("/foods?lite=1&limit=$size&offset=${page * size}&q=$q") as Arr).objects()
    }) { rows ->
        Glass {
            if (rows.isEmpty()) Label("没有匹配的食物", color = Muted)
            rows.forEachIndexed { i, item ->
                if (i > 0) FoodRule()
                FoodLine(app, item, onOpen = { choose(item) }, onAdd = { choose(item) })
            }
        }
        Line {
            if (page > 0) Chip("上一页") { page-- }
            Label("第 ${page + 1} 页", Modifier.weight(1f), color = Muted)
            if (rows.size == size) Chip("下一页") { page++ }
        }
    }
}

@Composable
private fun DataExchange(app: FitApp, mode: String, close: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Sheet("$mode 自建食物", close) {
        if (mode == "导出") {
            NutritionLoad(app, "export", request = { (app.get("/foods/export") as Arr).toString(2) }) { text ->
                if (text.trim() == "[]") {
                    EmptyCard("还没有可导出的自建食物", "先新建或导入自建食物后再导出备份。")
                } else {
                    val exportPreview = remember(text) { buildExportPreview(text) }
                    Label("仅包含自建食物的营养信息，不含图片。", color = Muted, size = 13)
                    Action("复制全部 JSON", Modifier.fillMaxWidth()) {
                        clipboard.setText(AnnotatedString(text))
                        app.toast("已复制全部 JSON（共 ${exportPreview.totalChars} 字）")
                    }
                    if (exportPreview.truncated) {
                        Label(
                            "预览已截断（仅显示前 ${exportPreview.previewChars} / ${exportPreview.totalChars} 字）。请使用上方「复制全部 JSON」获取完整备份。",
                            color = Accent,
                            size = 13,
                            bold = true
                        )
                    }
                    SelectionContainer { Label(exportPreview.preview, size = 12) }
                    if (exportPreview.truncated) {
                        Label("…（预览已截断）", color = Muted, size = 12)
                    }
                }
            }
        } else {
            var input by remember { mutableStateOf("") }
            var loading by remember { mutableStateOf(false) }
            var output by remember { mutableStateOf<ImportSummary?>(null) }
            Field(input, { input = it }, "粘贴自建食物 JSON", Modifier.fillMaxWidth().height(168.dp), singleLine = false)
            Action("确认导入", Modifier.fillMaxWidth(), enabled = !loading && input.isNotBlank()) {
                if (loading) return@Action
                val submitted = input
                loading = true
                output = null
                app.run {
                    try {
                        val result = app.post("/foods/import", json("text" to submitted)) as? Obj
                        val summary = parseFoodImportResult(result ?: Obj())
                        output = summary
                        if (!summary.shouldKeepInput && input == submitted) input = ""
                    } finally { loading = false }
                }
            }
            output?.let { summary ->
                Label(summary.summaryText, bold = true)
                if (summary.shouldKeepInput) {
                    Label("请核对原 JSON，修正后只重新导入失败项。", size = 12, color = Muted)
                }
                if (summary.skipped.isNotEmpty()) {
                    Label("跳过（同名）：" + summary.skipped.joinToString("、"), size = 13, color = Muted)
                }
                if (summary.failed.isNotEmpty()) {
                    Line {
                        Label("失败明细（${summary.failed.size}）", Modifier.weight(1f), color = Danger, bold = true)
                        Chip("复制原因") {
                            clipboard.setText(AnnotatedString(summary.failedText))
                            app.toast("已复制失败项和原因")
                        }
                    }
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            summary.failed.forEachIndexed { index, item ->
                                Label("${index + 1}. ${item.name} · ${item.reason}", size = 13, color = Danger)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val MainNutrientFields = linkedMapOf(
    "kcal" to "热量（大卡）",
    "protein" to "蛋白质（g）",
    "fat" to "脂肪（g）",
    "carb" to "碳水化合物（g）",
    "sodium" to "钠（mg）"
)

internal data class FoodDetailMetric(val label: String, val value: String)

internal data class FoodDetailGroup(val title: String, val rows: List<FoodDetailMetric>)

@Composable
internal fun FoodDetailFavoriteButton(
    favorite: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    // 保持 48dp 无障碍触控热区，视觉玻璃圆收为 40dp，避免撑高页头使标题下移。
    androidx.compose.material3.IconButton(
        modifier = Modifier.size(48.dp).testTag("food_detail_favorite"),
        enabled = enabled,
        onClick = onClick
    ) {
        Box(Modifier.size(40.dp).glassFrame(CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (favorite) "取消收藏" else "收藏",
                modifier = Modifier.size(20.dp),
                tint = if (favorite) Accent else Muted
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoodDetailHeroCard(
    name: String,
    preset: Boolean,
    archived: Boolean,
    category: String,
    servingText: String,
    referenceNote: Boolean,
    aliases: List<String>,
    modifier: Modifier = Modifier,
    cooking: String = ""
) {
    Glass(modifier.testTag("food_detail_hero"), verticalInset = CardInset) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Label(name, Modifier.align(Alignment.CenterVertically), size = 20, bold = true)
            if (cooking.isNotBlank()) {
                val badgeBg = if (cooking == "生重") Tint else Wash
                val badgeFg = if (cooking == "生重") Ink else Deep
                Box(
                    Modifier.align(Alignment.CenterVertically)
                        .testTag("food_detail_cook_badge")
                        .clip(CircleShape)
                        .background(badgeBg)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Label(cooking, size = 11, color = badgeFg, bold = true)
                }
            }
            if (archived) {
                Box(
                    Modifier.align(Alignment.CenterVertically)
                        .clip(CircleShape)
                        .background(Tint)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Label("已下架", size = 11, color = Muted)
                }
            }
        }
        Label(if (preset) "来源：系统预置（只读）" else "来源：自定义", size = 12, color = Muted)
        if (aliases.isNotEmpty()) Label("别名 · ${aliases.joinToString("、")}", size = 12, color = Muted)
        if (category.isNotBlank()) Label(category, size = 12, color = Muted)
        Label(servingText, size = 12, color = Muted)
        if (referenceNote) Label("营养数据来自公开资料补全，供参考", size = 12, color = Muted)
        if (archived) Label("预置已下架，可以复制一份留用或移除。", size = 12, color = Muted)
    }
}

@Composable
internal fun FoodDetailMetricRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Label(label, Modifier.weight(1f), size = 13, color = Muted)
        Num(value, size = 14)
    }
}

@Composable
internal fun FoodDetailSection(
    title: String,
    rows: List<FoodDetailMetric>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.fillMaxWidth()
            .testTag("food_detail_section_$title")
            .glassFrame()
            .padding(start = CardInset, end = CardInset, top = 16.dp, bottom = 8.dp)
    ) {
        Label(title, Modifier.padding(bottom = 7.dp).testTag("food_detail_title_$title"), size = 15, bold = true)
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(thickness = 0.5.dp, color = LineColor)
            FoodDetailMetricRow(
                label = row.label,
                value = row.value,
                modifier = Modifier.testTag("food_detail_row_${title}_${row.label}")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoodDetailConverterCard(
    raw: String,
    onRawChange: (String) -> Unit,
    unit: String,
    portionName: String?,
    portions: Boolean,
    totalText: String?,
    onSelectUnit: () -> Unit,
    onSelectPortion: () -> Unit,
    modifier: Modifier = Modifier,
    servingDescription: String? = null
) {
    val stacked = compactForm()
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().testTag("food_detail_converter").glassFrame()) {
        Column(
            Modifier.fillMaxWidth().clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "收起试算" else "展开试算"
            ) { expanded = !expanded }.padding(horizontal = CardInset, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(if (servingDescription == null) "营养换算" else "常用份", Modifier.weight(1f), bold = true)
                Label(when {
                    expanded -> "收起"
                    portions || raw != "100" -> "调整试算"
                    else -> "试算"
                }, size = 12, color = Muted)
                Icon(
                    if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    null, Modifier.size(17.dp), tint = Muted
                )
            }
            servingDescription?.let { Num(it) }
        }
        if (!expanded) return@Column
        Column(
            Modifier.padding(horizontal = CardInset).padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Label("只换算本页营养数值，不会修改食物。原始基准为每 100$unit。", size = 12, color = Muted)
            if (stacked) {
                Field(raw, onRawChange, "份量", Modifier.fillMaxWidth(), numeric = true)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Chip(unit, !portions, onClick = onSelectUnit)
                    if (portionName != null) Chip(portionName, portions, onClick = onSelectPortion)
                }
            } else {
                Line {
                    Field(raw, onRawChange, "份量", Modifier.weight(1f), numeric = true)
                    Chip(unit, !portions, onClick = onSelectUnit)
                    if (portionName != null) Chip(portionName, portions, onClick = onSelectPortion)
                }
            }
            if (totalText != null) Label(totalText, size = 12, color = Muted)
        }
    }
}

@Composable
internal fun FoodDetailCopyAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String = "复制为自定义"
) {
    Box(
        modifier.fillMaxWidth()
            .testTag("food_detail_copy_action")
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Label(text, size = 12, color = Muted)
    }
}

@Composable
internal fun FoodDetailActionBar(
    primaryText: String,
    onPrimary: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stacked = compactForm()
    val shape = if (stacked) FitRound else CircleShape
    val container = modifier.fillMaxWidth()
        .testTag("food_detail_action_bar")
        .glassFrame(shape, FloatFrost)
        .padding(horizontal = 8.dp, vertical = if (stacked) 8.dp else 12.dp)
    val deleteButton: @Composable (Modifier) -> Unit = { m ->
        Box(
            m.testTag("food_detail_delete")
                .heightIn(min = if (stacked) ButtonHeight else 48.dp)
                .clip(CircleShape)
                .background(Tint)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onDelete)
                .padding(horizontal = 23.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Label("删除", size = 15, color = Danger, bold = true)
        }
    }
    if (stacked) {
        Column(container, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(primaryText, Modifier.fillMaxWidth().testTag("food_detail_primary"), onClick = onPrimary)
            deleteButton(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            container,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            deleteButton(Modifier)
            val highlight = Brush.verticalGradient(0f to Surface.copy(alpha = .55f), .1f to Color.Transparent)
            Action(
                primaryText,
                Modifier.weight(1f).heightIn(min = 48.dp).testTag("food_detail_primary")
                    .shadow(6.dp, CircleShape, clip = false, ambientColor = Accent, spotColor = Accent)
                    .border(1.dp, highlight, CircleShape),
                onClick = onPrimary
            )
        }
    }
}

@Composable
internal fun FoodDetailContent(
    name: String,
    preset: Boolean,
    archived: Boolean,
    category: String,
    servingText: String,
    referenceNote: Boolean,
    aliases: List<String>,
    mainRows: List<FoodDetailMetric>,
    giValue: String?,
    groups: List<FoodDetailGroup>,
    raw: String,
    onRawChange: (String) -> Unit,
    unit: String,
    portionName: String?,
    portions: Boolean,
    totalText: String?,
    onSelectUnit: () -> Unit,
    onSelectPortion: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
    cooking: String = "",
    servingDescription: String? = null,
    cover: (@Composable () -> Unit)? = null
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cover?.invoke()
        FoodDetailHeroCard(
            name = name,
            preset = preset,
            archived = archived,
            category = category,
            servingText = servingText,
            referenceNote = referenceNote,
            aliases = aliases,
            cooking = cooking
        )
        FoodDetailSection("主要营养", mainRows)
        if (giValue != null) {
            FoodDetailSection("升糖指数（GI）", listOf(FoodDetailMetric("葡萄糖＝100 基准", giValue)))
        }
        groups.forEach { group ->
            if (group.rows.isNotEmpty()) FoodDetailSection(group.title, group.rows)
        }
        FoodDetailConverterCard(
            servingDescription = servingDescription,
            raw = raw,
            onRawChange = onRawChange,
            unit = unit,
            portionName = portionName,
            portions = portions,
            totalText = totalText,
            onSelectUnit = onSelectUnit,
            onSelectPortion = onSelectPortion
        )
        if (preset && !archived) {
            FoodDetailCopyAction(onClick = onCopy)
        }
    }
}

@Composable
internal fun FoodDetail(app: FitApp, id: Long) {
    var deleting by remember { mutableStateOf(false) }
    var viewed by rememberSaveable(id) { mutableStateOf(false) }
    var raw by rememberSaveable(id) { mutableStateOf("100") }
    var portions by rememberSaveable(id) { mutableStateOf(false) }
    var favorite by remember(id) { mutableStateOf<Boolean?>(null) }
    var updating by remember { mutableStateOf(false) }
    var foodState by remember(app, id) { mutableStateOf<Obj?>(null) }
    var failure by remember(app, id) {
        mutableStateOf<Pair<FoodDetailFailure, String>?>(
            if (id <= 0L) FoodDetailFailure.NOT_FOUND to "食物不存在" else null
        )
    }
    var retry by remember(app, id) { mutableIntStateOf(0) }
    LaunchedEffect(app, app.revision, id, retry) {
        if (id <= 0L) {
            foodState = null
            failure = FoodDetailFailure.NOT_FOUND to "食物不存在"
            return@LaunchedEffect
        }
        failure = null
        try {
            val loaded = app.get("/foods/$id") as Obj
            foodState = loaded
            favorite = loaded.optBoolean("favorite")
            if (!viewed) {
                viewed = true
                app.run { app.post("/foods/$id/view") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val kind = classifyFoodDetailError(e)
            if (kind == FoodDetailFailure.NOT_FOUND) {
                foodState = null
                favorite = null
            }
            val message = if (e is ApiError) e.message else "食物详情暂时无法读取"
            failure = kind to message
        }
    }
    fun returnToLibrary() {
        val prev = app.stack.getOrNull(app.stack.lastIndex - 1)
        app.back()
        if (prev?.route != "foods") app.go("foods")
    }
    Page(app, "食物详情", headerGap = 8.dp, contentBottom = 32.dp, actions = {
        favorite?.let { starred ->
            FoodDetailFavoriteButton(starred, enabled = !updating) {
                if (!updating) {
                    updating = true
                    app.run {
                        try {
                            app.put("/foods/$id/favorite?favorite=${!starred}")
                            favorite = !starred
                        } finally { updating = false }
                    }
                }
            }
        }
    }) {
        val currentError = failure
        val food = foodState
        if (food == null && currentError == null) {
            LoadingListSection()
            Label("正在加载…", color = Muted)
        } else if (currentError?.first == FoodDetailFailure.NOT_FOUND) {
            Glass {
                Label("食物不存在或已删除", size = 17, bold = true)
                Label("该食物可能已被删除或移除，历史饮食记录仍会保留当时的营养信息。", size = 13, color = Muted)
                Action("返回食物库", Modifier.fillMaxWidth()) { returnToLibrary() }
            }
        } else if (food == null && currentError != null) {
            Glass {
                Label(currentError.second, color = Danger)
                Chip("重试") { retry++ }
            }
        } else if (food != null) {
            if (currentError != null) {
                Line {
                    Label(currentError.second, Modifier.weight(1f), color = Danger)
                    Chip("重试") { retry++ }
                }
            }
            val preset = food.optBoolean("preset")
            val archived = food.optBoolean("archived")
            val unit = food.foodUnit()
            val serving = food.optDouble("portionGrams", 0.0)
            val grams = portionWeight(raw, portions, serving)
            val ratio = grams?.div(100)
            val name = food.str("name")
            fun metricValue(key: String): String =
                if (ratio == null || food.isNull(key)) "—"
                else (ratio * food.getDouble(key)).foodNumber()
            val mainRows = MainNutrientFields.map { (key, title) ->
                FoodDetailMetric(title, metricValue(key))
            }
            val extraGroups = nutrientGroups.mapNotNull { (group, fields) ->
                val present = fields.filterKeys { !food.isNull(it) }
                if (present.isEmpty()) null else FoodDetailGroup(
                    group,
                    present.map { (key, title) -> FoodDetailMetric(title, metricValue(key)) }
                )
            }
            FoodDetailContent(
                name = name,
                preset = preset,
                archived = archived,
                category = food.str("category"),
                servingText = foodDetailServingText(grams, unit),
                referenceNote = name.endsWith('*'),
                aliases = food.arr("aliases").texts(),
                cooking = food.cookLabel(),
                servingDescription = if (serving > 0) "1${food.portionName()} ＝ ${serving.foodNumber()}$unit" else null,
                mainRows = mainRows,
                giValue = if (food.isNull("gi")) null else food.amount("gi"),
                groups = extraGroups,
                raw = raw,
                onRawChange = { raw = it },
                unit = unit,
                portionName = if (serving > 0) food.portionName() else null,
                portions = portions,
                totalText = grams?.let { "共 ${it.foodNumber()}$unit" },
                onSelectUnit = { if (portions) { raw = grams?.foodNumber().orEmpty(); portions = false } },
                onSelectPortion = {
                    if (!portions) { raw = grams?.let { (it / serving).foodNumber(4) }.orEmpty(); portions = true }
                },
                onCopy = { app.go("food-edit", id, "copy") },
                cover = if (food.str("imageKey").isNotBlank()) {
                    {
                        Photo(
                            app,
                            "/foods/$id/image?kind=full&v=${Uri.encode(food.str("imageKey"))}",
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(FitRound)
                        )
                    }
                } else null
            )
            if (!preset || archived) {
                PageBottom {
                    FoodDetailActionBar(
                        primaryText = if (!preset) "编辑" else "复制为自定义",
                        onPrimary = {
                            if (!preset) app.go("food-edit", id)
                            else app.go("food-edit", id, "copy")
                        },
                        onDelete = { deleting = true }
                    )
                }
            }
            if (deleting) Confirm("删除食物", "「$name」将移入回收站，历史餐次仍保留。",
                { deleting = false }, "删除", true) {
                deleting = false
                app.run { app.delete("/foods/$id"); app.back() }
            }
        }
    }
}
