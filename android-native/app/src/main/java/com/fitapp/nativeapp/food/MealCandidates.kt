package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

// /diet/picks 没有 offset，每次取更长的前缀替换旧列表。上限与 MealPickService 一致。
private const val MaxPicks = 500
internal fun nextPickLimit(limit: Int, size: Int, lastVisible: Int): Int? =
    if (limit in 1 until MaxPicks && size >= limit && lastVisible >= size - 3)
        (limit * 2).coerceAtMost(MaxPicks) else null

@Composable
internal fun MealCandidates(
    app: FitApp, recognize: (() -> Unit)? = null,
    onLoaded: (List<Obj>) -> Unit = {}, choose: (Obj) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var hiding by remember { mutableStateOf<Obj?>(null) }
    val counting = recognize == null
    Line(Modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f)) { MealSearch(query, counting) { query = it } }
        if (recognize != null) {
            Box(Modifier.mealCapsule().clickable(role = Role.Button, onClick = recognize)
                .heightIn(min = 46.dp).padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                Text("AI 识别", style = FitType.itemTitle, color = Ink)
            }
        }
    }
    val term = query.trim()
    key(app, term) {
        val list = rememberLazyListState()
        var limit by rememberSaveable { mutableIntStateOf(100) }
        var rows by remember { mutableStateOf(emptyList<Obj>()) }
        var loading by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf<String?>(null) }
        var retry by remember { mutableIntStateOf(0) }
        val latest by rememberUpdatedState(onLoaded)
        LaunchedEffect(app.revision, limit, retry) {
            loading = true
            failure = null
            try {
                if (rows.isEmpty() && retry == 0) delay(200)
                val result = (app.get("/diet/picks?limit=$limit&q=${Uri.encode(term)}") as Arr).objects()
                currentCoroutineContext().ensureActive()
                rows = result
                latest(result)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                failure = if (e is ApiError) e.message ?: "读取失败" else "暂时无法读取食物"
            } finally {
                if (currentCoroutineContext().isActive) loading = false
            }
        }
        val next by remember(list) {
            derivedStateOf {
                if (loading || failure != null) null else
                    nextPickLimit(limit, rows.size, list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1)
            }
        }
        LaunchedEffect(next) { next?.let { limit = it } }
        Box(Modifier.fillMaxWidth().height(284.dp).clip(RoundedCornerShape(20.dp))
            .background(Surface).padding(horizontal = 14.dp)) {
            // 首批数据到达前不初始化只有占位行的列表，否则返回时会丢失滚动位置。
            if (rows.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    when {
                        loading -> Label("正在加载…", color = Muted)
                        failure != null -> {
                            Label(failure.orEmpty(), color = Danger)
                            Chip("重试") { retry++ }
                        }
                        recognize == null -> Label("没有找到匹配的食物。请换关键词或去食物库新增。", color = Muted)
                        else -> Label("没有找到匹配的食物。可换关键词、点旁边的 AI 识别，或去食物库新增。", color = Muted)
                    }
                }
            } else LazyColumn(Modifier.fillMaxSize(), state = list) {
                itemsIndexed(rows) { index, row ->
                    if (index > 0) {
                        if (counting) FoodRule()
                        else HorizontalDivider(thickness = .5.dp, color = LineColor)
                    }
                    MealCandidate(app, row, query, { hiding = it }, choose)
                }
                if (loading || failure != null || rows.size >= MaxPicks) item {
                    Line(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                        when {
                            failure != null -> {
                                Label(failure.orEmpty(), Modifier.weight(1f), color = Danger)
                                Chip("重试") { retry++ }
                            }
                            loading -> Label("正在加载…", color = Muted)
                            else -> Label("已显示前 500 项，请输入更具体的关键词缩小范围。", color = Muted, size = 13)
                        }
                    }
                }
            }
        }
    }
    hiding?.let { target ->
        Confirm("移除临时食物", "只从最近候选中移除，不影响已记饮食。", { hiding=null }, "移除", true) {
            app.run { app.post("/diet/picks/hide",target.nutritionCopy().put("name",target.str("name"))); hiding=null }
        }
    }
}

@Composable
private fun MealCandidate(
    app: FitApp, row: Obj, query: String,
    hide: (Obj) -> Unit, choose: (Obj) -> Unit
) {
    val temporary = row.str("type") == "temp"
    val food = row.obj(if (temporary) "temp" else "food")
    val open: () -> Unit = {
        if (temporary) choose(food) else app.go("food-detail", food.getLong("id"))
    }
    val hold: (() -> Unit)? = if (temporary) ({ hide(food) }) else null
    FoodLibraryRow(app, food, query, onAdd = { choose(food) }, onHoldTemporary = hold, onOpen = open)
}
