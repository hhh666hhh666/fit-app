package com.fitapp.nativeapp

import android.net.Uri
import android.os.SystemClock
import android.view.ViewConfiguration
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.delay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import kotlin.coroutines.cancellation.CancellationException

// 写请求由账号作用域持有，可能比弹层活得更久。重开同一餐时不能提前解除未确认标记。
internal class MealWriter(private val app: FitApp, date: String, meal: String) {
    private val epoch = app.epoch
    private val owner = app.userId
    private val key = "$epoch/$owner/$date/$meal"
    val busy get() = key in active

    fun submit(write: suspend () -> Unit) {
        if (epoch != app.epoch || owner != app.userId || busy) return
        app.run {
            if (busy) return@run
            active[key] = Unit
            try { write() } finally { active.remove(key) }
        }
    }

    private companion object {
        val active = mutableStateMapOf<String, Unit>()
    }
}

internal const val MaxSnackSelection = 200

internal fun snackTimeReceipt(reply: Any?, selected: Set<Long>, time: String): Boolean {
    if (reply !is Arr || selected.size !in 1..MaxSnackSelection || reply.length() != selected.size) return false
    val missing = selected.toMutableSet()
    for (i in 0 until reply.length()) {
        val row = reply.optJSONObject(i) ?: return false
        val id = row.str("id").toLongOrNull() ?: return false
        if (id <= 0 || !missing.remove(id) || row.str("meal") != "snack" || row.str("time") != time) return false
    }
    return missing.isEmpty()
}

// 只接受本次提交逐项返回的新 ID。后续读回仅用于核实归属，绝不靠条目顺序推断撤销范围。
internal data class AddedMeal(val id: Long, val foodId: Long, val grams: Double, val time: String) {
    fun matches(item: Obj) = id == item.optLong("id") && foodId == item.optLong("foodId") &&
        grams == item.optDouble("grams") && time == item.str("time")
}

internal fun batchReceipt(reply: Any?, body: Obj, previous: List<Obj>): List<AddedMeal>? {
    if (reply !is Arr) return null
    val request = body.arr("items")
    if (request.length() == 0 || reply.length() != request.length()) return null
    val used = previous.mapTo(mutableSetOf()) { it.optLong("id") }
    return List(reply.length()) { i ->
        val item = reply.optJSONObject(i) ?: return null
        val id = item.str("id").toLongOrNull() ?: return null
        val foodId = item.str("foodId").toLongOrNull() ?: return null
        val requested = request.getJSONObject(i)
        if (id <= 0 || !used.add(id) || item.str("meal") != body.str("meal") ||
            foodId != requested.getLong("foodId")) return null
        val grams = item.optDouble("grams")
        if (!grams.isFinite() || grams <= 0 || grams != requested.getDouble("grams")) return null
        AddedMeal(id, foodId, grams, item.str("time"))
    }
}

internal fun undoReport(names: List<String>, confirmed: Int): String {
    val done = names.take(confirmed)
    val rest = names.drop(confirmed)
    return buildList {
        if (done.isNotEmpty()) add("已撤销：${done.joinToString("、")}")
        if (rest.isNotEmpty()) add("结果待核对：${rest.first()}")
        if (rest.size > 1) add("未继续撤销：${rest.drop(1).joinToString("、")}")
        add("请刷新后核对下方条目，勿重复操作。")
    }.joinToString("\n")
}

internal fun recordedAmount(item: Obj, sourceUnit: String?): String {
    val serving = item.optDouble("portionGrams")
    val portion = if (serving.isFinite() && serving > 0)
        "${(item.optDouble("grams") / serving).foodNumber()}${item.portionName()}" else ""
    val unit = item.knownFoodUnit(sourceUnit)
    // 无来源的临时食品和已删除的旧食品均可能没有单位快照，此时不推断克或毫升。
    if (unit == null) return portion.ifEmpty { "份量 ${item.amount("grams")}（单位未记录）" }
    return listOf(portion, "${item.amount("grams")}$unit").filter { it.isNotEmpty() }.joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MealSheetContent(
    app: FitApp, date: String, meal: String, items: List<Obj>, time: String
) {
    val main = meal != "snack"
    var editing by remember { mutableStateOf<Long?>(null) }
    var adding by remember { mutableStateOf<Obj?>(null) }
    var combo by remember { mutableStateOf<Obj?>(null) }
    var selection by remember { mutableStateOf(setOf<Long>()) }
    var retiming by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf("食物") }
    val recognition = remember { "meal-ai-${java.util.UUID.randomUUID()}" }
    val writer = remember(app.epoch, date, meal) { MealWriter(app, date, meal) }
    val working = writer.busy
    var lastBatch by remember { mutableStateOf<List<AddedMeal>>(emptyList()) }
    var lastComboTap by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val issued = app.epoch
    val owner = app.userId
    var added by rememberSaveable(date,meal) { mutableStateOf(false) }
    val marker = "pending.meal.$date.$meal"
    var blocked by remember { mutableStateOf(true) }
    var uncertain by remember { mutableStateOf("") }
    var partialUndo by remember { mutableStateOf("") }
    LaunchedEffect(marker, working) {
        if (working) return@LaunchedEffect
        try {
            uncertain = app.load(marker).orEmpty()
            blocked = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            blocked = true
            app.toast("无法核对提交状态，请重新打开")
        }
    }
    fun commit(path: String, body: Obj, label: String) {
        if (working || blocked || uncertain.isNotEmpty() || issued != app.epoch || owner != app.userId) return
        writer.submit {
            lastBatch = emptyList()
            app.store(marker,label)
            uncertain=label
            val reply = try {
                app.post(path, body)
            } catch (e: ApiError) {
                if (e.code > 0 && e.code !in 500..599) {
                    app.store(marker,null)
                    uncertain=""
                } else app.refresh()
                throw e
            }
            if (path == "/diet/meals/batch") {
                val receipt = batchReceipt(reply, body, items)
                if (receipt == null) {
                    app.refresh()
                    return@submit
                }
                lastBatch = receipt
            }
            app.store(marker,null)
            uncertain=""
            added = true
            // AI 模式下加入快捷组合不应同时抹掉已填写的提示或识别草稿。
            if (path != "/diet/meals/batch") {
                adding = null
                mode = "食物"
            }
            app.toast("已记入${mealNames[meal]}")
        }
    }
    val enabled = !working && !blocked && uncertain.isEmpty()
    fun joinCombo(c: Obj) {
        if (!enabled || working || retiming || app.queued(recognition)) return
        // 本地响应可能比第二次点击更快。只合并同一组合在系统双击窗口内的点击。
        val now = SystemClock.elapsedRealtime()
        val comboId = c.optLong("id")
        val previous = lastComboTap
        if (previous != null && previous.first == comboId &&
            now - previous.second <= ViewConfiguration.getDoubleTapTimeout()) return
        val valid = c.arr("items").objects().filter { it.optLong("foodId") > 0 }
        if (valid.isEmpty()) return app.toast("这个组合里的食物都已被删")
        val payload = json("date" to date, "meal" to meal, "items" to valid.map { it.ingredient() })
        if (time.isNotBlank()) payload.put("time", time)
        lastComboTap = comboId to now
        commit("/diet/meals/batch", payload, c.str("name").ifBlank { "组合" })
    }
    fun undoBatch() {
        val batch = lastBatch
        if (!enabled || working || retiming || app.queued(recognition) || issued != app.epoch || owner != app.userId || batch.isEmpty() ||
            !batch.all { addedItem -> items.any(addedItem::matches) }) return
        writer.submit {
            lastBatch = emptyList()
            partialUndo = ""
            var deleted = 0
            try {
                val operation = "撤销组合"
                app.store(marker, operation)
                uncertain = operation
                // 与旧端相同，后端只有单条删除。中途失败立即停止，刷新供核对，不自动重放。
                for (item in batch) {
                    if (issued != app.epoch || owner != app.userId) throw CancellationException()
                    app.delete("/diet/meals/${item.id}")
                    deleted++
                }
                app.store(marker, null)
                uncertain = ""
                app.toast("已撤销")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (issued == app.epoch && owner == app.userId) {
                    partialUndo = undoReport(batch.map { addedItem ->
                        items.first { addedItem.matches(it) }.str("foodName")
                    }, deleted)
                    app.refresh()
                }
                throw e
            }
        }
    }
    if (uncertain.isNotBlank() && !working) {
        var confirm by remember { mutableStateOf(false) }
        val notice = if (uncertain == "撤销组合") partialUndo.ifBlank { "撤销可能只完成了一部分。请刷新后核对下方条目。" }
            else "「$uncertain」保存结果未确认。请刷新后核对下方条目，避免重复记录。"
        Label(notice, color = Danger)
        Line {
            Chip("刷新") { app.refresh() }
            Chip("已核对") { confirm=true }
        }
        if (confirm) Confirm("解除保护","仅解除保存限制，不会自动提交。请确认已对照记录。",
            { confirm=false }) {
            confirm=false
            writer.submit {
                app.store(marker, null)
                uncertain = ""
                adding = null
                mode = "食物"
            }
        }
    }
    val saveable = rememberSaveableStateHolder()
    val units = remember(app.epoch) { mutableStateMapOf<Long, String>() }
    val eligible = items.filter { it.optLong("foodId") > 0 }
    val foodIds = eligible.map { it.getLong("foodId") }.distinct()
    // MealItemVO 不携带计量单位。优先复用候选条目，缺失时才查询食物来源，避免并发扇出。
    LaunchedEffect(foodIds, app.epoch) {
        if (foodIds.isEmpty()) return@LaunchedEffect
        delay(500)
        for (id in foodIds) {
            if (units.containsKey(id)) continue
            val source = try {
                app.get("/foods/$id") as? Obj
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (e.code == 404) continue
                break
            } catch (_: Exception) {
                break
            }
            source?.catalogUnit()?.let { units[id] = it }
        }
    }
    val allowAdd = enabled && editing == null && !retiming
    val allowCombo = allowAdd && adding == null && !app.queued(recognition)
    val allowEdit = enabled && adding == null && editing == null && mode == "食物"
    MealPhotos(app, date, meal)
    NutritionLoad(app, "combo", request = { (app.get("/combos") as Arr).objects() }) { combos ->
        if (combos.isNotEmpty()) FoodStrip {
            combos.forEach { c ->
                Column(Modifier.widthIn(max = 220.dp).padding(vertical = 3.dp).glassFrame(FormRound, Surface)
                    .clickable(enabled = allowCombo, role = Role.Button) { joinCombo(c) }
                    .heightIn(min = 60.dp).padding(horizontal = 15.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                    Text(c.str("name"), style = FitType.itemTitle, color = Ink)
                    Text("${c.arr("items").length()} 样 · ${c.amount("totalKcal", 0)} 大卡", style = FitType.detailNumber, color = Muted)
                }
            }
        }
    }
    if (allowCombo && lastBatch.isNotEmpty() && lastBatch.all { row -> items.any(row::matches) }) {
        Line {
            Num("已加入 ${lastBatch.size} 条", Modifier.weight(1f))
            Chip("撤销") { undoBatch() }
        }
    }
    when (mode) {
        "食物" -> {
            if (!main && !added && adding == null) {
                NutritionLoad(app, "snack", request = { app.get("/diet/snack-suggestion") as? Obj ?: Obj() }) { s ->
                    val food = s.obj("food")
                    if (food.optLong("id") > 0) Chip("再来一份 ${food.str("name")} · ${s.amount("grams")}${food.foodUnit()}") {
                        if (allowAdd) adding = snackCandidate(s)
                    }
                }
            }
            if (adding == null) {
                saveable.SaveableStateProvider("meal-search") {
                    MealCandidates(app, recognize = { if (allowAdd) mode = "AI 识别" else app.toast("请先完成当前操作") }, onLoaded = { rows ->
                        rows.forEach { row ->
                            val food = row.optJSONObject("food")
                            if (food != null && food.optLong("id") > 0) {
                                food.catalogUnit()?.let { units[food.getLong("id")] = it }
                            }
                        }
                    }) { if (allowAdd) adding = it else app.toast("请先完成当前操作") }
                }
            } else adding?.let { food ->
                FoodAmount(
                    food.optDouble("grams", food.optDouble("portionGrams", 100.0)),
                    food, "添加", allowAdd, returnToSearch = { adding = null }, saving = working
                ) { grams, byPortion ->
                    val path=if(food.optLong("id")>0) "/diet/meals" else "/diet/meals/custom"
                    commit(path,mealPayload(food,grams,date,meal,time,byPortion),food.str("name"))
                }
            }
        }
        "AI 识别" -> key(mode) {
            MealEstimate(app, allowAdd, cancel = { mode = "食物" }, group = recognition) { food,grams ->
                commit("/diet/meals/custom",mealPayload(food,grams,date,meal,time,false),food.str("name"))
            }
        }
    }
    Column(Modifier.fillMaxWidth().clip(FitRound).background(Surface)
        .padding(horizontal = 15.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Line(Modifier.fillMaxWidth()) {
            Text("这一餐", Modifier.weight(1f), style = FitType.sectionTitle, fontSize = 16.sp, color = Ink)
            val calories = items.sumOf { it.optDouble("kcal", 0.0) }.foodNumber(0)
            Num("合计 $calories 大卡", size = 14)
        }
        if (items.isEmpty()) {
            Text("还没有记录", Modifier.padding(top = 8.dp), style = FitType.body, fontSize = 12.5.sp, color = Muted)
        } else {
            Line {
                Num(if (retiming) "已选 ${selection.size} 项" else "已记 ${items.size} 项", Modifier.weight(1f))
                if (!main && allowEdit) Chip(if (retiming) "取消" else "批量改时刻") {
                    retiming = !retiming
                    selection = emptySet()
                }
            }
            items.forEach { record ->
                val id = record.getLong("id")
                val foodId = record.optLong("foodId")
                key(id) {
                    Line(Modifier.fillMaxWidth()
                        .then(if (retiming) Modifier.semantics { selected = id in selection } else Modifier)
                        .combinedClickable(
                            enabled = allowEdit,
                            onLongClickLabel = if (!main && !retiming) "批量改时刻" else null,
                            onLongClick = if (main || retiming) null else ({
                                retiming = true
                                selection = setOf(id)
                            }),
                            onClick = {
                                when {
                                    !retiming -> editing = id
                                    id in selection -> selection = selection - id
                                    selection.size < MaxSnackSelection -> selection = selection + id
                                    else -> app.toast("一次最多改 $MaxSnackSelection 条")
                                }
                            }
                        ).padding(vertical = 5.dp)) {
                        if (retiming) Label(if (id in selection) "●" else "○",color=Accent)
                        if (foodId>0 && record.str("imageKey").isNotBlank())
                            Photo(app,"/foods/$foodId/image?kind=thumb&v=${Uri.encode(record.str("imageKey"))}",
                                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)))
                        Column(Modifier.weight(1f)) {
                            Label(listOf(record.str("foodName"),record.cookLabel()).filter(String::isNotBlank).joinToString(" · "),bold=true)
                            val amount = recordedAmount(record, units[foodId])
                            Num("${if (!main) record.str("time")+"  " else ""}$amount · ${record.amount("kcal",0)} 大卡",color=Muted,size=12)
                            Num(record.nutritionProfile(),color=Muted,size=12)
                        }
                        if (!retiming) Label("›",color=Muted)
                    }
                    if (editing == id) MealEditor(app, writer, record, onChanged = {
                        if (lastBatch.any { it.id == id }) lastBatch = emptyList()
                    }) { editing = null }
                }
            }
            if (retiming) {
                var newTime by remember { mutableStateOf(time) }
                val chosen = selection.intersect(items.map { it.getLong("id") }.toSet())
                if (!working) TimeChoice(newTime) { newTime = it }
                Action(if (newTime.isEmpty()) "清除所选时刻" else "修改所选时刻",
                    Modifier.fillMaxWidth(), enabled && chosen.isNotEmpty() && chosen == selection) {
                    if (working || chosen != selection) return@Action
                    val requestedTime = newTime
                    val payload = json("meal" to meal, "ids" to Arr(chosen), "time" to requestedTime.ifEmpty { null })
                    writer.submit {
                        if (lastBatch.any { it.id in chosen }) lastBatch = emptyList()
                        try {
                            val result = app.put("/diet/meals/time", payload)
                            check(snackTimeReceipt(result, chosen, requestedTime)) { "改时刻结果未确认，请刷新核对所选加餐" }
                        } catch (e: ApiError) {
                            if (e.code <= 0 || e.code in 500..599) app.refresh()
                            throw e
                        }
                        selection = emptySet()
                        retiming = false
                        app.toast(if (requestedTime.isEmpty()) "已清除时刻" else "已改时刻")
                    }
                }
            } else if (eligible.isNotEmpty() && allowEdit) {
                Chip("存为组合", modifier = Modifier.fillMaxWidth()) {
                    combo = json("items" to Arr(eligible.map { it.comboDraftItem() }))
                }
            }
        }
    }
    LaunchedEffect(items) {
        if (items.none { it.optLong("id") == editing }) editing = null
        if (retiming) selection = selection.intersect(items.map { it.getLong("id") }.toSet())
        if (items.isEmpty()) {
            selection = emptySet()
            retiming = false
        }
    }
    combo?.let { ComboEditor(app, it, sourceUnits = units) { combo = null } }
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
            MealPhotoButton { pick() }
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

internal fun mealEditSnapshot(item: Obj, source: Obj): Obj {
    val actual = item.nutritionCopy()
    val initial = item.getDouble("grams")
    nutrientLabels.keys.forEach { field ->
        if (!actual.isNull(field) && initial > 0) actual.put(field, actual.getDouble(field) * 100 / initial)
    }
    item.knownFoodUnit(if (item.optLong("foodId") > 0) source.catalogUnit() else null)
        ?.let { actual.put("unit", it) }
    val hasPortion = item.optDouble("portionGrams") > 0
    val serving = if (hasPortion) item else source
    if (serving.optDouble("portionGrams") > 0) {
        actual.put("portionUnit", serving.portionName()).put("portionGrams", serving.getDouble("portionGrams"))
    }
    return actual.put("byPortion", hasPortion)
}

internal fun mealEditPayload(item: Obj, snapshot: Obj, grams: Double, portion: Boolean, name: String, time: String): Obj {
    val payload = Obj()
    // PUT 中只要包含 grams 就会重写或移除份量快照。仅改时间或名称时省略它。
    if (grams != item.getDouble("grams") || portion != (item.optDouble("portionGrams") > 0)) {
        payload.put("grams", grams)
        if (portion) payload.put("portionGrams", snapshot.getDouble("portionGrams")).put("portionUnit", snapshot.portionName())
    }
    if (item.optBoolean("temporary") && name.trim() != item.str("foodName")) payload.put("name", name.trim())
    if (item.str("meal") == "snack" && time != item.str("time")) {
        if (time.isEmpty()) payload.put("clearTime", true) else payload.put("time", time)
    }
    return payload
}

@Composable
private fun MealEditor(app: FitApp, writer: MealWriter, item: Obj, onChanged: () -> Unit, close: () -> Unit) {
    val id=item.getLong("id")
    val temporary=item.optBoolean("temporary")
    val snack=item.str("meal")=="snack"
    var name by remember { mutableStateOf(item.str("foodName")) }
    var time by remember { mutableStateOf(item.str("time")) }
    var deleting by remember { mutableStateOf(false) }
    val saving = writer.busy
    val path="/diet/meals/$id"
    Column(Modifier.fillMaxWidth().background(CanvasBottom, FormRound).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Line {
            Label("修改记录", Modifier.weight(1f), bold = true)
            if (!saving) Chip("取消") { close() }
        }
        if (temporary) Field(name,{name=it.take(64)},"临时食物名称", Modifier.fillMaxWidth())
        if (snack) TimeChoice(time) { time=it }
        val initial=item.getDouble("grams")
        NutritionLoad(app,id,request={
            val foodId=item.optLong("foodId")
            val source = if (foodId > 0) app.get("/foods/$foodId") as Obj else item
            mealEditSnapshot(item, source)
        }) { snapshot ->
            FoodAmount(initial,snapshot,"保存修改",!saving && name.isNotBlank()) { grams,portion ->
                if (saving) return@FoodAmount
                val payload = mealEditPayload(item, snapshot, grams, portion, name, time)
                if (payload.length() == 0) return@FoodAmount close()
                writer.submit { onChanged(); app.put(path, payload); close() }
            }
        }
        if (!saving) Chip("删除记录") { deleting=true }
        if (deleting) Confirm("删除记录","这条饮食记录不会进入回收站。",{deleting=false}, "删除", true) {
            deleting=false
            if (saving) return@Confirm
            writer.submit { onChanged(); app.delete(path); close() }
        }
    }
}
