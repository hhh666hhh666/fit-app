package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString

@Composable
internal fun FoodLibrary(app: FitApp) {
    var query by rememberSaveable { mutableStateOf("") }
    var combos by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Obj?>(null) }
    var combo by remember { mutableStateOf<Obj?>(null) }
    val foods = androidx.compose.foundation.lazy.rememberLazyListState()
    if (!combos) {
        FoodCatalog(app, foods, query, { query = it }, { combos = true }, { dialog = it })
    } else {
        Page(app, "食物组合", restoreList = true, actions = {
            Chip("＋ 新建") { combo = Obj() }
        }) {
            Segments(listOf("食物", "组合"), 1, Modifier.fillMaxWidth()) { combos = it == 1 }
            NutritionLoad(app,"combos",request = { (app.get("/combos") as Arr).objects() }) { rows ->
                if (rows.isEmpty()) EmptyCard("还没有组合", "点右上角「新建」，或在记录一餐时点「存为组合」。")
                rows.forEach { c ->
                    Glass {
                        Line {
                            Label(c.str("name"),Modifier.weight(1f),bold = true)
                            Num("${c.amount("totalKcal",0)} 大卡",size=16)
                        }
                        ComboContents(c)
                        Line {
                            Chip("编辑") { combo = c }
                            Chip("删除") { deleting = c }
                        }
                    }
                }
            }
            Label("组合包含多种食物和各自的固定克数。记餐时可以整份加入，修改组合不影响已保存的记录。", size=13, color=Muted)
        }
    }
    if (dialog.isNotEmpty()) DataExchange(app,dialog) { dialog = "" }
    deleting?.let { target ->
        Confirm("删除组合", "删除「${target.str("name")}」后无法恢复，已记的饮食不受影响。",
            { deleting = null }, "删除", true) {
            deleting = null
            app.run { app.delete("/combos/${target.getLong("id")}") }
        }
    }
    combo?.let { ComboEditor(app,it) { combo = null } }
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
    Sheet("$mode 自建食物",close) {
        if (mode == "导出") {
            NutritionLoad(app,"export",request = { (app.get("/foods/export") as Arr).toString(2) }) { text ->
                Label("仅包含自建食物的营养信息，不含图片。")
                Action("复制全部 JSON") {
                    clipboard.setText(AnnotatedString(text))
                    app.toast("已复制")
                }
                SelectionContainer { Label(text.take(4096) + if (text.length > 4096) "\n…（仅截取预览）" else "", size = 12) }
            }
        } else {
            var input by remember { mutableStateOf("") }
            var loading by remember { mutableStateOf(false) }
            var output by remember { mutableStateOf<Obj?>(null) }
            Field(input,{input = it},"粘贴自建食物 JSON",Modifier.fillMaxWidth().height(168.dp),singleLine=false)
            Action("确认导入", enabled = !loading && input.isNotBlank()) {
                loading = true
                app.run {
                    try {
                        output = app.post("/foods/import",json("text" to input)) as Obj
                        input = ""
                    } finally { loading = false }
                }
            }
            output?.let { result ->
                Label("已导入 ${result.optInt("imported")} 项 · 跳过 ${result.arr("skipped").length()} 项")
                if (result.arr("skipped").length() > 0) Label(result.arr("skipped").texts().joinToString("、"),color=Muted)
                result.arr("failed").objects().forEach { Label("${it.str("name")} · ${it.str("reason")}",color = Danger) }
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
            Label(
                if (favorite) "★" else "☆",
                Modifier.semantics { contentDescription = if (favorite) "取消收藏" else "收藏" },
                size = 22,
                color = if (favorite) Accent else Ink
            )
        }
    }
}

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
    Column(
        modifier.fillMaxWidth()
            .testTag("food_detail_hero")
            .glassFrame()
            .padding(horizontal = CardInset, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (archived) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Label(name, Modifier.weight(1f, fill = false), size = 20, bold = true)
                Box(
                    Modifier.clip(CircleShape)
                        .background(Tint)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Label("已下架", size = 11, color = Muted)
                }
            }
        } else {
            Label(name, size = 20, bold = true)
        }
        if (cooking.isNotBlank()) Label(cooking, size = 12, color = Muted, bold = true)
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
            .heightIn(min = 40.dp)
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
            .padding(start = CardInset, end = CardInset, top = 14.dp, bottom = 6.dp)
    ) {
        Label(title, Modifier.padding(bottom = 4.dp).testTag("food_detail_title_$title"), size = 15, bold = true)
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
    Column(
        modifier.fillMaxWidth()
            .testTag("food_detail_converter")
            .glassFrame()
            .padding(horizontal = CardInset, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Label("营养换算", size = 15, bold = true)
        servingDescription?.let { Label(it, size = 13, color = Muted) }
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
        .padding(8.dp)
    val deleteButton: @Composable (Modifier) -> Unit = { m ->
        Box(
            m.testTag("food_detail_delete")
                .heightIn(min = ButtonHeight)
                .clip(CircleShape)
                .background(Tint)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onDelete)
                .padding(horizontal = 22.dp, vertical = 10.dp),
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
            Action(primaryText, Modifier.weight(1f).testTag("food_detail_primary"), onClick = onPrimary)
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
    LaunchedEffect(id) {
        if (!viewed) {
            viewed = true
            app.run { app.post("/foods/$id/view") }
        }
    }
    var favorite by remember(id) { mutableStateOf<Boolean?>(null) }
    var updating by remember { mutableStateOf(false) }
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
        NutritionLoad(app, id, request = { app.get("/foods/$id") as Obj }) { food ->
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
            LaunchedEffect(food) { favorite = food.optBoolean("favorite") }
            FoodDetailContent(
                name = name,
                preset = preset,
                archived = archived,
                category = food.str("category"),
                servingText = if (grams == null) "请选择有效份量" else "以下数值为每 ${grams.foodNumber()}$unit",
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
