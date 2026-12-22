package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@Composable
internal fun MealSheetContent(
    app: FitApp, date: String, meal: String, items: List<Obj>, time: String, onDismiss: () -> Unit
) {
    val main = meal != "snack"
    var editing by remember { mutableStateOf<Obj?>(null) }
    var adding by remember { mutableStateOf<Obj?>(null) }
    var combo by remember { mutableStateOf<Obj?>(null) }
    var selection by remember { mutableStateOf(setOf<Long>()) }
    var retiming by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf("食物") }
    var working by remember { mutableStateOf(false) }
    var added by rememberSaveable(date,meal) { mutableStateOf(false) }
    val marker = "pending.meal.$date.$meal"
    var blocked by remember { mutableStateOf(true) }
    var uncertain by remember { mutableStateOf("") }
    LaunchedEffect(marker) {
        try {
            uncertain = app.load(marker).orEmpty()
            blocked = false
        } catch (e: Exception) {
            app.toast("无法核对提交状态，请重新打开")
        }
    }
    fun commit(path: String, body: Obj, label: String) {
        if (working || blocked || uncertain.isNotEmpty()) return
        working=true
        app.run {
            try {
                app.store(marker,label)
                uncertain=label
                try {
                    app.post(path, body)
                } catch (e: ApiError) {
                    if (e.code > 0 && e.code !in 500..599) {
                        app.store(marker,null)
                        uncertain=""
                    } else app.refresh()
                    throw e
                }
                app.store(marker,null)
                uncertain=""
                added=true
                adding=null
                mode="食物"
                app.toast("已记入${mealNames[meal]}")
            } finally { working=false }
        }
    }
    val enabled = !working && !blocked && uncertain.isEmpty()
    if (uncertain.isNotBlank() && !working) {
        var confirm by remember { mutableStateOf(false) }
        Label("「$uncertain」保存结果未确认。请刷新后核对下方条目，避免重复记录。",color=Danger)
        Line {
            Chip("刷新") { app.refresh() }
            Chip("已核对") { confirm=true }
        }
        if (confirm) Confirm("解除保护","仅解除保存限制，不会自动提交。请确认已对照记录。",
            { confirm=false }) {
            confirm=false
            app.run { app.store(marker,null); uncertain=""; adding=null; mode="食物" }
        }
    }
    if (adding == null && mode == "食物") MealPhotos(app,date,meal)
    if (mode != "食物") Line {
        Label(mode, Modifier.weight(1f), bold = true)
        Chip("返回搜索") { mode = "食物" }
    }
    when(mode) {
        "食物" -> {
            if (!main && !added && adding==null) {
                NutritionLoad(app,"snack",request={ app.get("/diet/snack-suggestion") as? Obj ?: Obj() }) { s ->
                    val food=s.obj("food")
                    if (food.optLong("id")>0) Chip("再来一份 ${food.str("name")} · ${s.amount("grams")}${food.foodUnit()}") {
                        adding=snackCandidate(s)
                    }
                }
            }
            if (adding == null) {
                MealCandidates(app, recognize = { mode = "AI 识别" }) { adding=it }
            } else adding?.let { food ->
                Line {
                    Label(food.str("name"),Modifier.weight(1f),bold=true)
                    Chip("换一个") { adding=null }
                }
                FoodAmount(food.optDouble("grams", food.optDouble("portionGrams",100.0)),food,"加入这一餐",enabled) { grams,byPortion ->
                    val path=if(food.optLong("id")>0) "/diet/meals" else "/diet/meals/custom"
                    commit(path,mealPayload(food,grams,date,meal,time,byPortion),food.str("name"))
                }
            }
        }
        "组合" -> NutritionLoad(app,"combo",request={ (app.get("/combos") as Arr).objects() }) { cs ->
            if (cs.isEmpty()) Label("还没有组合，可在食物库新建。", color=Muted)
            cs.forEach { c ->
                val valid=c.arr("items").objects().filter { it.optLong("foodId")>0 }
                Glass {
                    Label(c.str("name"), bold=true)
                    ComboContents(c)
                    Action("加入 · ${c.amount("totalKcal",0)} 大卡",enabled=enabled && valid.isNotEmpty()) {
                        val payload=json("date" to date,"meal" to meal,"items" to Arr(valid.map { it.ingredient() }))
                        if (time.isNotBlank()) payload.put("time",time)
                        commit("/diet/meals/batch",payload,c.str("name"))
                    }
                }
            }
        }
        else -> key(mode) {
            MealEstimate(app, mode=="AI 识别",enabled) { food,grams ->
                commit("/diet/meals/custom",mealPayload(food,grams,date,meal,time,false),food.str("name"))
            }
        }
    }
    if (mode == "食物" && adding == null) {
        Glass(verticalInset = 12.dp) {
            if (items.isEmpty()) {
                Label("这一餐", bold = true)
                Label("还没有记录", size = 13, color = Muted)
            } else {
                Line {
                    Label("已记 ${items.size} 项",Modifier.weight(1f),bold=true)
                    if (!main) Chip(if (retiming) "取消" else "批量改时刻") {
                        retiming=!retiming
                        selection=emptySet()
                    }
                    val eligible = items.filter { it.optLong("foodId")>0 }
                    if (eligible.isNotEmpty() && !retiming) Chip("存为组合") {
                        combo=json("items" to Arr(eligible.map { it.ingredient().put("foodName",it.str("foodName")) }))
                    }
                }
                items.forEach { record ->
                    val id=record.optLong("id")
                    val foodId=record.optLong("foodId")
                    Line(Modifier.fillMaxWidth().clickable {
                        if (retiming) selection = if (id in selection) selection-id else selection+id
                        else editing=record
                    }.padding(vertical=5.dp)) {
                        if (retiming) Label(if (id in selection) "●" else "○",color=Accent)
                        if (foodId>0 && record.str("imageKey").isNotBlank())
                            Photo(app,"/foods/$foodId/image?kind=thumb&v=${Uri.encode(record.str("imageKey"))}",
                                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)))
                        Column(Modifier.weight(1f)) {
                            Label(listOf(record.str("foodName"),record.cookLabel()).filter(String::isNotBlank).joinToString(" · "),bold=true)
                            val serving = record.optDouble("portionGrams")
                            val amount = if (serving>0) "${(record.optDouble("grams")/serving).foodNumber()}${record.portionName()} · " else ""
                            Label("${if (!main) record.str("time")+"  " else ""}$amount${record.amount("grams")} g/ml · ${record.amount("kcal",0)} 大卡",color=Muted,size=12)
                            Label(record.nutritionProfile(),color=Muted,size=12)
                        }
                        Label("›",color=Muted)
                    }
                }
                if (retiming) {
                    var newTime by remember { mutableStateOf(time) }
                    TimeChoice(newTime) { newTime=it }
                    Action(if (newTime.isEmpty()) "清除所选时刻" else "修改所选时刻",enabled=selection.isNotEmpty()) {
                        val payload=json("meal" to meal,"ids" to Arr(selection),"time" to newTime.ifEmpty { null })
                        app.run { app.put("/diet/meals/time",payload); selection=emptySet(); retiming=false }
                    }
                }
            }
        }
    }
    FoodStrip {
        if (mode == "食物" && adding == null) {
            Chip("组合") { mode = "组合" }
            Chip("临时录入") { mode = "临时录入" }
        }
        Chip("食物库") { app.go("foods") }
        if (date==app.day.toString()) Chip("边吃边数") { onDismiss(); app.go("eat-count",arg=meal) }
    }
    editing?.let { MealEditor(app,it) { editing=null } }
    combo?.let { ComboEditor(app,it) { combo=null } }
}

@Composable
private fun MealPhotos(app: FitApp,date: String,meal: String) {
    val pick=rememberPickImage(app,multiple=true) { uris ->
        val batch="meal-${java.util.UUID.randomUUID()}"
        uris.forEach { uri ->
            app.upload("/diet/photos?date=$date&meal=$meal",uri,"${mealNames[meal]}照片",group=batch) {}
        }
    }
    NutritionLoad(app,date to meal,request={
        (app.get("/diet/photos/of-meal?date=$date&meal=$meal") as Arr).objects()
    }) { photos ->
        if (photos.isEmpty()) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .border(1.dp, LineColor, RoundedCornerShape(20.dp))
                .clickable { pick() }.heightIn(min = 58.dp), contentAlignment = Alignment.Center) {
                Label("＋ 拍照记录这一餐", size = 14, color = Muted)
            }
        } else FoodStrip {
            Chip("＋ 餐照") { pick() }
            photos.forEach { photo ->
                val id = photo.getLong("id")
                Box(contentAlignment=Alignment.BottomStart) {
                    Photo(app,"/diet/photos/$id/thumb",Modifier.size(58.dp).clip(RoundedCornerShape(13.dp))
                        .clickable { app.go("photo",id,"diet") })
                    if (photo.optBoolean("motion")) Label("实况",Modifier.background(Surface),size=10)
                }
            }
        }
    }
}

@Composable
internal fun MealCandidates(app: FitApp, recognize: (() -> Unit)? = null, choose: (Obj) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var hiding by remember { mutableStateOf<Obj?>(null) }
    var limit by rememberSaveable(query) { mutableIntStateOf(20) }
    if (recognize == null) Field(query, { query = it }, "搜索食物、别名或最近吃过的临时食物")
    else Line(Modifier.fillMaxWidth()) {
        Field(query, { query = it }, "搜索食物库", Modifier.weight(1f))
        Chip("AI 识别", onClick = recognize)
    }
    val results: @Composable () -> Unit = {
        NutritionLoad(app,query,200,request={
            (app.get("/diet/picks?limit=200&q=${Uri.encode(query.trim())}") as Arr).objects()
        }) { rows ->
            if (rows.isEmpty()) Label("暂无匹配，试试新建或识别。",color=Muted)
            rows.take(limit).forEach { row ->
                val temp = row.str("type")=="temp"
                val food = row.obj(if(temp) "temp" else "food")
                FoodLine(app,food,library=recognize != null,onOpen={
                    if(temp) choose(food) else app.go("food-detail",food.getLong("id"))
                },onAdd={ choose(food) }, onHold=if(temp) {{hiding=food}} else null)
            }
            if (rows.size>limit) Chip("更多") { limit+=20 }
        }
    }
    if (recognize == null) results()
    else key(query) {
        Column(Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(20.dp))
            .background(Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
            results()
        }
    }
    hiding?.let { target ->
        Confirm("移除临时食物", "只从最近候选中移除，不影响已记饮食。", { hiding=null }, "移除", true) {
            app.run { app.post("/diet/picks/hide",target.nutritionCopy().put("name",target.str("name"))); hiding=null }
        }
    }
}

@Composable
private fun MealEditor(app: FitApp, item: Obj, close: () -> Unit) {
    val id=item.getLong("id")
    val temporary=item.optBoolean("temporary")
    val snack=item.str("meal")=="snack"
    var name by remember { mutableStateOf(item.str("foodName")) }
    var time by remember { mutableStateOf(item.str("time")) }
    var deleting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val path="/diet/meals/$id"
    Sheet("修改记录",close) {
        if (temporary) Field(name,{name=it.take(64)},"临时食物名称") else Label(name,bold=true)
        if (snack) TimeChoice(time) { time=it }
        val initial=item.getDouble("grams")
        NutritionLoad(app,id,request={
            val actual=item.nutritionCopy()
            nutrientLabels.keys.forEach { field ->
                if (!actual.isNull(field) && initial>0) actual.put(field,actual.getDouble(field)*100/initial)
            }
            val foodId=item.optLong("foodId")
            val source=if (foodId>0) try { app.get("/foods/$foodId") as Obj } catch (_: ApiError) { Obj() } else Obj()
            actual.put("unit",source.foodUnit())
            val serving=if(item.optDouble("portionGrams")>0) item else source
            if (serving.optDouble("portionGrams")>0) {
                actual.put("portionUnit",serving.portionName()).put("portionGrams",serving.getDouble("portionGrams"))
            }
            actual
        }) { snapshot ->
            FoodAmount(initial,snapshot,"保存修改",!saving && name.isNotBlank()) { grams,portion ->
                val payload=json("grams" to grams)
                if (portion) payload.put("portionGrams",snapshot.getDouble("portionGrams")).put("portionUnit",snapshot.portionName())
                if (temporary) payload.put("name",name.trim())
                if (snack && time!=item.str("time")) {
                    if (time.isEmpty()) payload.put("clearTime",true) else payload.put("time",time)
                }
                saving=true
                app.run { try { app.put(path,payload); close() } finally { saving=false } }
            }
        }
        Chip("删除记录") { deleting=true }
        if (deleting) Confirm("删除记录","这条饮食记录不会进入回收站。",{deleting=false}, "删除", true) {
            deleting=false
            app.run { app.delete(path); close() }
        }
    }
}
