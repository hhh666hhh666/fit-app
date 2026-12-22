package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

@Composable
internal fun FoodLibrary(app: FitApp) {
    var query by rememberSaveable { mutableStateOf("") }
    var combos by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Obj?>(null) }
    var combo by remember { mutableStateOf<Obj?>(null) }
    Page(app, if (combos) "食物组合" else "食物库", restoreList = true, actions = {
        Chip(if (combos) "＋ 新建" else "＋ 新增") { if (combos) combo = Obj() else app.go("food-edit") }
    }) {
        Segments(listOf("食物","组合"),if(combos)1 else 0,Modifier.fillMaxWidth()) { combos=it==1 }
        if (combos) {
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
        } else {
            BasicTextField(query, { query = it }, Modifier.fillMaxWidth().glassFrame(CircleShape)
                .padding(horizontal = 16.dp).heightIn(min = 46.dp), singleLine = true,
                textStyle = TextStyle(color = Ink, fontSize = 14.sp), cursorBrush = SolidColor(Accent),
                decorationBox = { input ->
                    Line {
                        Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = Muted)
                        Box(Modifier.weight(1f)) {
                            if (query.isEmpty()) Label("搜索食物", size = 14, color = Muted)
                            input()
                        }
                        if (query.isNotEmpty()) Chip("清空") { query = "" }
                    }
                })
            Line {
                Chip("拍照识别", modifier = Modifier.weight(1f)) { app.go("food-edit", arg = "recognize") }
                Chip("导入 JSON", modifier = Modifier.weight(1f)) { dialog = "导入" }
                Chip("导出 JSON", modifier = Modifier.weight(1f)) { dialog = "导出" }
            }
            FoodSearch(app, query, withCount = true)
            Chip("识别记录") { app.go("recognition-log") }
        }
    }
    if (dialog.isNotEmpty()) DataExchange(app,dialog) { dialog = "" }
    deleting?.let { target ->
        Confirm("删除组合", "删除「${target.str("name")}」后无法恢复，已记的饮食不受影响。",
            { deleting = null }) {
            deleting = null
            app.run { app.delete("/combos/${target.getLong("id")}") }
        }
    }
    combo?.let { ComboEditor(app,it) { combo = null } }
}

@Composable
internal fun FoodSearch(app: FitApp, query: String, withCount: Boolean = false, choose: ((Obj) -> Unit)? = null) {
    var page by rememberSaveable(query) { mutableIntStateOf(0) }
    val q = Uri.encode(query.trim())
    val size = 30
    NutritionLoad(app, q to page, 200, request = {
        (app.get("/foods?lite=1&limit=$size&offset=${page * size}&q=$q") as Arr).objects() to
            if (withCount) app.get("/foods/count?q=$q") as Obj else null
    }) { (rows, count) ->
        Glass {
            if (count != null) Label(if (query.isBlank()) "共 ${count.str("total")} 种"
                else "找到 ${count.str("total")} 项", color = Muted, size = 13)
            if (rows.isEmpty()) Label("没有匹配的食物",color=Muted)
            rows.forEachIndexed { i, item ->
                if (i > 0 && !withCount) FoodRule()
                FoodLine(app,item,library = withCount, onOpen = {
                    if (choose != null) choose(item) else app.go("food-detail",item.getLong("id"))
                }, onAdd = choose?.let { fn -> { fn(item) } })
            }
        }
        Line {
            if (page > 0) Chip("上一页") { page-- }
            Label("第 ${page + 1} 页",Modifier.weight(1f),color=Muted)
            if (rows.size == size && (count == null || (page + 1) * size < count.optInt("total")))
                Chip("下一页") { page++ }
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
    Page(app, "食物详情", actions = {
        favorite?.let { starred ->
            androidx.compose.material3.IconButton(modifier = Modifier.size(54.dp).padding(5.dp).glassFrame(CircleShape), enabled = !updating, onClick = {
                if (!updating) {
                    updating = true
                    app.run {
                        try {
                            app.put("/foods/$id/favorite?favorite=${!starred}")
                            favorite = !starred
                        } finally { updating = false }
                    }
                }
            }) {
                Label(if (starred) "★" else "☆", Modifier.semantics {
                    contentDescription = if (starred) "取消收藏" else "收藏"
                }, size = 24, color = if (starred) Accent else Ink)
            }
        }
    }) {
        NutritionLoad(app,id,request = { app.get("/foods/$id") as Obj }) { food ->
            val preset = food.optBoolean("preset")
            val archived = food.optBoolean("archived")
            val unit = food.foodUnit()
            val serving = food.optDouble("portionGrams",0.0)
            val grams = portionWeight(raw,portions,serving)
            val ratio = grams?.div(100)
            Glass {
                LaunchedEffect(food) { favorite = food.optBoolean("favorite") }
                Label(food.str("name"), size = 21, bold = true)
                Label(if (preset) "来源：系统预置（只读）" else "来源：自定义", size = 13, color = Muted)
                if (food.str("category").isNotBlank()) Label(food.str("category"), size = 13, color = Muted)
                Label(if (grams == null) "请选择有效份量" else "以下数值为每 ${grams.foodNumber()}$unit",
                    size = 13, color = Muted)
                if (food.str("name").endsWith('*')) Label("营养数据来自公开资料补全，供参考", size = 13, color = Muted)
                if (food.str("imageKey").isNotBlank()) {
                    Photo(app,"/foods/$id/image?kind=full&v=${Uri.encode(food.str("imageKey"))}",
                        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
                }
                val aliases = food.arr("aliases").texts()
                if (aliases.isNotEmpty()) Label("别名 · ${aliases.joinToString("、")}",color=Muted)
                if (archived) Label("预置已下架，可以复制一份留用或移除。",color=Muted)
            }
            @Composable fun values(fields: Map<String, String>) {
                fields.forEach { (key, title) ->
                    if (key != fields.keys.first()) FoodRule()
                    Line(Modifier.padding(vertical = 1.dp)) {
                        Label(title, Modifier.weight(1f), size = 14, color = Muted)
                        Num(if (ratio == null || food.isNull(key)) "—"
                            else (ratio * food.getDouble(key)).foodNumber(), size = 16)
                    }
                }
            }
            Glass {
                Label("主要营养", bold = true)
                values(linkedMapOf("kcal" to "热量（大卡）", "protein" to "蛋白质（g）",
                    "fat" to "脂肪（g）", "carb" to "碳水化合物（g）", "sodium" to "钠（mg）"))
            }
            if (!food.isNull("gi")) Glass {
                Label("升糖指数（GI）", bold = true)
                Line(Modifier.padding(vertical = 6.dp)) {
                    Label("葡萄糖＝100 基准", Modifier.weight(1f), size = 14, color = Muted)
                    Num(food.amount("gi"), size = 16)
                }
            }
            nutrientGroups.forEach { (group, fields) ->
                val present = fields.filterKeys { !food.isNull(it) }
                if (present.isNotEmpty()) Glass {
                    Label(group, bold = true)
                    values(present)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                if (!preset) Chip("编辑") { app.go("food-edit",id) }
                else Chip("复制为自定义") { app.go("food-edit",id,"copy") }
                if (!preset || archived) Chip("删除") { deleting = true }
            }
            Glass {
                Label("营养换算",bold=true)
                Line {
                    Field(raw,{raw=it},"份量",Modifier.weight(1f),numeric=true)
                    Chip(unit,!portions) { if (portions) { raw=grams?.foodNumber().orEmpty(); portions=false } }
                    if (serving > 0) Chip(food.portionName(),portions) {
                        if (!portions) { raw=grams?.let { (it / serving).foodNumber(4) }.orEmpty(); portions=true }
                    }
                }
                if (grams != null) Label("共 ${grams.foodNumber()}$unit",color=Muted)
            }
            if (deleting) Confirm("删除食物", "「${food.str("name")}」将移入回收站，历史餐次仍保留。",
                { deleting=false }) {
                deleting=false
                app.run { app.delete("/foods/$id"); app.back() }
            }
        }
    }
}
