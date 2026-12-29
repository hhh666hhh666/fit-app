package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val FoodBatch = 100

// 一个搜索条件、一次刷新对应一个独立的结果集。失败时保留已读行和请求偏移。
private class FoodResults(val term: String, val revision: Int) {
    val rows = mutableStateListOf<Obj>()
    var total by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    private val ids = mutableSetOf<Long>()
    private var offset by mutableIntStateOf(0)
    val received get() = offset
    val more get() = total?.let { offset < it } ?: true

    suspend fun load(app: FitApp) {
        error = null
        val q = Uri.encode(term)
        try {
            val batch = (app.get("/foods?lite=1&limit=$FoodBatch&offset=$offset&q=$q") as Arr).objects()
            val count = total ?: (app.get("/foods/count?q=$q") as Obj).getInt("total")
            currentCoroutineContext().ensureActive()
            check(count >= 0 && (batch.isNotEmpty() || offset >= count))
            val keys = batch.map { it.getLong("id") }
            val fresh = batch.filterIndexed { i, _ -> ids.add(keys[i]) }
            rows.addAll(fresh)
            offset += batch.size
            total = count
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            error = if (e is ApiError) e.message else "食物列表暂时无法读取"
        }
    }
}

@Composable
internal fun FoodCatalog(
    app: FitApp, list: LazyListState, query: String, search: (String) -> Unit,
    showCombos: () -> Unit, exchange: (String) -> Unit
) {
    val term = query.trim()
    val revision = app.revision
    val result = remember(app, app.epoch, term, revision) { FoodResults(term, revision) }
    var previous by remember(app, app.epoch, term) { mutableStateOf<FoodResults?>(null) }
    // Only a pull of this exact search can keep its previous frame while page zero loads.
    val shown = previous?.takeIf {
        app.pullRevision == revision && it.revision == revision - 1 &&
            result.total == null && result.error == null
    } ?: result
    val focus = LocalFocusManager.current
    // 提示层和系统选图不依赖列表首行是否仍在可见区，刷新和滚动都不应销毁回调。
    val group = remember { "food-label-${java.util.UUID.randomUUID()}" }
    var prompt by rememberSaveable { mutableStateOf(false) }
    val pending = app.uploads.firstOrNull { it.group == group && !it.success }
    DisposableEffect(group) { onDispose { app.cancelUploads(group) } }
    FoodLabelRecognition(app, group, prompt) { prompt = false }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
    var retry by remember(result) { mutableIntStateOf(0) }
    // 返回详情前的滚动坐标由 LazyListState 保存。先补足目标所在页和尾部空间，
    // 避免加载占位行把深处的坐标截回列表开头。
    var firstLoad by remember(list) { mutableStateOf(true) }
    val target = remember(result) { list.firstVisibleItemIndex }
    var restoring by remember(result) { mutableStateOf(target > 0 || (firstLoad && list.firstVisibleItemScrollOffset > 0)) }
    LaunchedEffect(result, retry) {
        if (term.isNotEmpty() && result.total == null) delay(200)
        do {
            result.load(app)
            if (result.error != null) return@LaunchedEffect
        } while (restoring && result.more && result.rows.size < target + 20)
        if (revision != app.revision) return@LaunchedEffect
        previous = result
        firstLoad = false
        restoring = false
        // 串行观察真实可见的尾行。预取、滚回和重组均不能触发并发追加。
        snapshotFlow {
            val layout = list.layoutInfo
            if (result.more && layout.totalItemsCount == result.rows.size + 3 &&
                layout.visibleItemsInfo.lastOrNull()?.key == "end")
                result.received else null
        }.collect { end ->
            if (end != null && result.error == null) result.load(app)
        }
    }

    @Composable fun status() {
        val error = result.error
        if (error != null) Line {
            Label(error, Modifier.weight(1f), color = Danger)
            Chip("重试") { retry++ }
        } else if (result.more) Label("加载中…", color = Muted)
        else if (result.rows.isEmpty()) {
            Label(if (term.isEmpty()) "还没有食物" else "没有匹配的食物", bold = true)
            Label(if (term.isEmpty()) "点右上角「新增」，或拍一张包装营养成分表识别。"
                else "换个关键词，或点右上角新增一种。", size = 13, color = Muted)
        } else Label("共 ${"%,d".format(java.util.Locale.US, result.total)} 种食物", size = 13, color = Muted)
    }

    if (restoring) {
        Column {
            PageHeader("食物库", true, app::back, bottomGap = 7.dp, insetBack = true) {}
            Glass(Modifier.padding(horizontal = PageGutter)) { status() }
        }
        return
    }
    val card = Modifier.padding(horizontal = PageGutter).fillMaxWidth()
    Refreshable(app) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 36.dp)) {
            item(key = "tools") {
                PageHeader("食物库", true, app::back, bottomGap = 7.dp, insetBack = true) {
                    FoodCreateButton("新增") { app.go("food-edit") }
                }
                Column(card.padding(top = 4.dp, bottom = 14.dp), Arrangement.spacedBy(14.dp)) {
                    Segments(listOf("食物", "组合"), 0, Modifier.fillMaxWidth(), contrastSelection = true) {
                        if (it == 1) showCombos()
                    }
                    LibrarySearch(query, "搜索食物", softHint = true, change = search)
                    Line {
                        val label = when {
                            pending == null -> "拍照识别"
                            pending.failure.isNotEmpty() -> "识别失败"
                            else -> "识别中…"
                        }
                        Chip(label, modifier = Modifier.weight(1f)) {
                            if (!app.queued(group)) {
                                focus.clearFocus()
                                prompt = true
                            } else if (pending?.failure?.isNotEmpty() == true) {
                                app.toast("请在上传队列中重试或移除任务")
                            }
                        }
                        Chip("导入 JSON", modifier = Modifier.weight(1f)) { exchange("导入") }
                        Chip("导出 JSON", modifier = Modifier.weight(1f)) { exchange("导出") }
                    }
                }
            }
            item(key = "count") {
                Column(card.background(Frost, RoundedCornerShape(topStart = 25.dp, topEnd = 25.dp))
                    .padding(horizontal = CardInset)) {
                    val count = shown.total
                    Num(when {
                        count == null -> ""
                        term.isEmpty() -> "共 $count 种"
                        else -> "找到 $count 项"
                    }, Modifier.padding(top = 13.dp, bottom = 5.dp), size = 13, color = Muted)
                    HorizontalDivider(thickness = 0.dp, color = LineColor)
                }
            }
            itemsIndexed(shown.rows, key = { _, food -> food.getLong("id") }, contentType = { _, _ -> "food" }) { i, food ->
                Column(card.background(Frost).padding(horizontal = CardInset)) {
                    if (i > 0) HorizontalDivider(thickness = 0.dp, color = LineColor)
                    FoodLibraryRow(app, food, term) { app.go("food-detail", food.getLong("id")) }
                }
            }
            item(key = "end") {
                Column(card.background(Frost, RoundedCornerShape(bottomStart = 25.dp, bottomEnd = 25.dp))
                    .padding(horizontal = CardInset, vertical = 12.dp), Arrangement.spacedBy(6.dp)) { status() }
            }
        }
    }
}
