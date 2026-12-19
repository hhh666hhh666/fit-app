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
import androidx.compose.ui.unit.dp

@Composable
internal fun ComboContents(c: Obj) {
    c.arr("items").objects().forEach { item ->
        Line {
            Label(item.str("foodName"),Modifier.weight(1f))
            Label(if (item.isNull("foodId")) "来源已删除" else "${item.amount("grams")}${item.foodUnit()}", color=Muted)
        }
    }
}

@Composable
internal fun ComboEditor(app: FitApp, existing: Obj, close: () -> Unit) {
    var title by remember { mutableStateOf(existing.str("name")) }
    var items by remember { mutableStateOf(existing.arr("items").objects().map { Obj(it.toString()) }) }
    var query by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val id = existing.optLong("id")
    Sheet(if (id>0) "编辑组合" else "新组合",close) {
        Field(title,{title=it.take(64)},"组合名，例如「工作日早餐」")
        items.forEachIndexed { index, it ->
            FoodRule()
            Line {
                Label(it.str("foodName"),Modifier.weight(1f))
                Chip("移除") { items = items.filterIndexed { i,_ -> i != index } }
            }
            if (it.isNull("foodId")) Label("已下架，请先移除",color=Danger)
            else Line {
                Field(it.str("grams"),{ n ->
                    items = items.mapIndexed { i, row -> if (i == index) Obj(row.toString()).put("grams",n) else row }
                },"份量",Modifier.weight(1f), numeric=true)
                Label(it.foodUnit())
            }
        }
        Chip(if (pick) "收起" else "＋ 添加食物") { pick = !pick }
        if (pick) {
            Field(query,{query=it},"搜索食物")
            FoodSearch(app,query) { food ->
                val fid = food.getLong("id")
                if (items.any { it.optLong("foodId") == fid }) app.toast("已在组合中，请直接修改份量")
                else {
                    items = items + json("foodId" to fid,"foodName" to food.str("name"),"unit" to food.foodUnit(),
                        "grams" to food.optDouble("portionGrams",100.0))
                    pick=false
                    query=""
                }
            }
        }
        val ready = items.isNotEmpty() && items.all {
            it.optLong("foodId")>0 && portionWeight(it.str("grams"), false,0.0)!=null
        }
        Action("保存组合",Modifier.fillMaxWidth(), !saving && title.isNotBlank() && ready) {
            saving=true
            val body = json("name" to title.trim(),"items" to Arr(items.map { it.ingredient() }))
            app.run {
                try {
                    if (id>0) app.put("/combos/$id",body) else app.post("/combos",body)
                    close()
                } finally { saving=false }
            }
        }
    }
}
