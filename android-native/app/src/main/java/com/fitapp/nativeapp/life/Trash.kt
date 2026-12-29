package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val labels = mapOf(
    "workout" to "训练", "session" to "没结束的训练", "diary" to "日记",
    "meal_photo" to "餐照", "diary_photo" to "日记图片", "avatar" to "头像",
    "body" to "身体档案", "bowel" to "排便记录", "plan" to "计划",
    "exercise" to "动作", "food" to "食物", "preset_food" to "预置食物",
    "preset_exercise" to "预置动作"
)
private val filters = mapOf(
    "全部" to "", "训练" to "workout,session", "日记" to "diary",
    "照片" to "meal_photo,diary_photo,avatar", "身体" to "body,bowel",
    "计划" to "plan", "动作" to "exercise,preset_exercise", "食物" to "food,preset_food"
)
private const val receivedKey="trash.received"
private const val restoringKey="trash.restoring"
private val restoreMutex=Mutex()
private val receivedMemory=mutableStateMapOf<Pair<Long,Int>,String>()

internal fun clearRestoreMemory() = receivedMemory.clear()

internal fun shouldResetTrashCategory(current: String, target: String): Boolean = current != target

internal fun trashItemLabel(id: Long, type: String, title: String): String {
    val typeName = labels[type] ?: type
    val cleanTitle = title.trim()
    return if (cleanTitle.isNotEmpty()) "$typeName「$cleanTitle」" else "$typeName（#$id）"
}

internal fun trashSessionConflictIds(selection: Map<Long, String>): Set<Long> =
    selection.filterValues { it == "session" }.keys

internal fun trashConflictSummary(
    selection: Map<Long, String>,
    titles: Map<Long, String>,
    activeWorkout: Boolean,
    hasPendingSnapshot: Boolean
): String? {
    val sessionIds = trashSessionConflictIds(selection)
    if (sessionIds.isEmpty()) return null
    val names = sessionIds.joinToString("、", limit = 5, truncated = "…共 ${sessionIds.size} 场") { id ->
        trashItemLabel(id, "session", titles[id].orEmpty())
    }
    return when {
        selection.size > 1 ->
            "存在冲突项：$names。没结束的训练需单独恢复，不能与其他记录一起恢复。"
        activeWorkout ->
            "当前已有进行中的训练，无法恢复 $names。请先结束当前训练，避免覆盖进度。"
        hasPendingSnapshot ->
            "本机仍有待确认的训练恢复快照，无法恢复 $names。请先处理顶部快照提示。"
        else -> null
    }
}

internal fun restorePrompt(
    selection: Map<Long, String>,
    titles: Map<Long, String>,
    maxPreview: Int = 5
): String {
    val entries = selection.entries.toList()
    val shown = entries.take(maxPreview).joinToString("\n") { (id, type) ->
        "· ${trashItemLabel(id, type, titles[id].orEmpty())}"
    }
    val more = if (entries.size > maxPreview) "\n…等共 ${entries.size} 条" else ""
    val singleSession = entries.size == 1 && entries.first().value == "session"
    return if (singleSession) {
        "将恢复 1 条记录：\n$shown\n恢复后继续训练。若领取中断且本机尚未收到快照，这场训练可能丢失。"
    } else {
        "将恢复以下 ${entries.size} 条记录：\n$shown$more"
    }
}

internal fun restoreReason(selection: Map<Long,String>): String? =
    if (selection.size > 1 && "session" in selection.values)
        "没结束的训练需单独选择，一次只能恢复一场" else null

internal fun receivedPayload(raw:String):Obj {
    val record=Arr(raw).getJSONObject(0)
    val data=record.getJSONObject("session")
    val session=data.getJSONObject("session")
    require(record.getString("type")=="session" && data.getLong("abandonedAt")>0 &&
        session.getInt("v")==1 && session.getLong("startedAt")>0)
    return data
}

private suspend fun resumeSnapshot(app:FitApp, raw:String) {
    if (hasWorkout(app)) { app.toast("请先结束当前训练，再恢复这一场"); return }
    try {
        val data=receivedPayload(raw)
        // The training transaction removes the receipt and marker atomically.
        restoreTraining(app,data)
        app.toast("训练已恢复，可从底栏继续")
    } catch(e:CancellationException) {
        throw e
    } catch(_:Exception) {
        app.store(restoringKey,null)
        app.toast("暂时无法恢复，已在本机保留快照")
    }
}

@Composable
internal fun TrashFilters(category: String, enabled: Boolean, change: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 常规屏幕首行显示到「计划」。大字时允许每项自然变宽，靠横滑查看后面的分类。
        val width = (maxWidth / 6 - 6.dp).coerceIn(48.dp, 56.dp)
        LifeOptions {
            filters.keys.forEach { name ->
                val active = name == category
                Box(Modifier.widthIn(min = width).clip(CircleShape).background(if (active) Ink else Tint)
                    .selectable(active, enabled = enabled, role = Role.Tab) {
                        if (shouldResetTrashCategory(category, name)) change(name)
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    Label(name, size = 13, color = if (active) Surface else Ink)
                }
            }
        }
    }
}

private fun Obj.trashTitle() = str("title").ifBlank { trashItemLabel(getLong("id"), getString("type"), "") }

private fun Obj.trashSummary(): String {
    val type = getString("type")
    val summary = str("summary").trim()
    return (labels[type] ?: type) + if (summary.isEmpty()) "" else " · $summary"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TrashRows(
    rows: List<Obj>, selecting: Boolean, selected: Set<Long>,
    open: (Obj) -> Unit, toggle: (Long, String) -> Unit, thumbnail: @Composable (Long, Modifier) -> Unit
) {
    val compact = compactForm()
    Column(Modifier.fillMaxWidth().glassFrame().padding(vertical = 4.dp)) {
        rows.forEachIndexed { index, row ->
            val id = row.getLong("id")
            val type = row.getString("type")
            val checked = selecting && id in selected
            if (index > 0) HorizontalDivider(thickness = .5.dp, color = LineColor)
            key(id) {
                val interaction = Modifier.fitCombinedClick(
                    role = if (selecting) Role.Checkbox else Role.Button,
                    onClick = { if (selecting) toggle(id, type) else open(row) },
                    onLongClickLabel = if (selecting) "切换选择" else "进入多选",
                    onLongClick = { toggle(id, type) }
                ).semantics { if (selecting) toggleableState = ToggleableState(checked) }
                Row(
                    Modifier.fillMaxWidth().then(if (checked) Modifier.background(Wash) else Modifier)
                        .then(interaction).heightIn(min = 70.dp)
                        .padding(horizontal = if (compact) 10.dp else 17.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selecting) Checkbox(checked, onCheckedChange = null)
                    if (row.optBoolean("hasThumb")) thumbnail(id, Modifier.size(if (compact) 38.dp else 46.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(row.trashTitle(), style = FitType.body, fontSize = 14.sp, lineHeight = 20.sp, color = Ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(row.trashSummary(), style = FitType.caption, color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Num("剩 ${row.optInt("remainingDays")} 天", size = 13, color = Muted)
                }
            }
        }
    }
}

@Composable
internal fun TrashItemSheet(row: Obj, dismiss: () -> Unit, choose: (String) -> Unit) {
    Sheet(row.trashTitle(), dismiss) {
        Label(row.trashSummary(), color = Muted)
        val deleted = row.str("deletedAt").replace('T', ' ').take(16)
        if (deleted.isNotBlank()) Label("删除时间 $deleted", size = 13, color = Muted)
        for (name in listOf("恢复", "永久删除")) Chip(name) { choose(name) }
    }
}

@Composable
internal fun TrashPage(app:FitApp) {
    var category by rememberSaveable { mutableStateOf("全部") }
    var selecting by remember(app.userId) { mutableStateOf(false) }
    var selected by remember(app.userId) { mutableStateOf(mapOf<Long,String>()) }
    var rowTitles by remember(app.userId, category) { mutableStateOf(mapOf<Long,String>()) }
    var activeWorkout by remember(app.userId) { mutableStateOf(false) }
    var action by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var single by remember { mutableStateOf<Obj?>(null) }
    var snapshot by remember { mutableStateOf<String?>(null) }
    var unknown by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var storageError by remember { mutableStateOf(false) }
    var pending by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var actionFailed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var canClear by remember { mutableStateOf(false) }
    // Remain usable after a local storage failure without requesting another server restore.
    val key=app.userId to app.epoch
    val memory=receivedMemory[key]

    LaunchedEffect(retry) {
        storageError=false
        try {
            snapshot=app.load(receivedKey)
            unknown=app.load(restoringKey)
            val initial=app.readWorkout()
            activeWorkout=initial.active != null
            pending=initial.abandoned.size
            if(pending>0) {
                checking=true
                try {
                    flushWorkouts(app)
                    val after=app.readWorkout()
                    pending=after.abandoned.size
                    activeWorkout=after.active != null
                } finally { checking=false }
            }
        } catch(e:CancellationException) {
            throw e
        } catch(_:Exception) {
            storageError=true
        }
        loaded=true
    }
    fun cancelSelection() {
        selecting = false
        selected = emptyMap()
        action = ""
    }
    fun mutate(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        actionFailed=false
        app.run {
            try {
                restoreMutex.withLock { block() }
                cancelSelection()
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                actionFailed=true
                cancelSelection()
                app.refresh()
                throw e
            } finally {
                retry++
                busy=false
            }
        }
    }
    fun leave() {
        when {
            busy -> app.toast("请等本次操作结束")
            selecting -> cancelSelection()
            memory!=null -> app.toast("请先保存收到的训练，离开可能丢失")
            else -> app.back()
        }
    }
    BackHandler(enabled=busy || selecting || memory!=null) { leave() }
    Page(app,"回收站",restoreList = true,onBack=::leave,actions={
        if (canClear && !selecting && !busy && !checking && memory == null) {
            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .fitClick(press = PressStyle.Text, role = Role.Button) { action = "清空" }, contentAlignment = Alignment.CenterEnd) {
                Label("清空", size = 13, color = Danger)
            }
        }
    }) {
        Label("删除的内容在这里保留 30 天，到期自动清除。长按可以多选。",
            Modifier.padding(horizontal = 5.dp), color = Muted, size = 13)
        if(notice.isNotBlank()) Glass {
            Label(notice)
            Chip("知道了") { notice="" }
        }
        if(pending>0) Glass {
            Label("本机还有 $pending 场未传至回收站的训练",color=Muted)
            if(checking) Label("正在补传…",color=Accent)
            else Chip("重新补传") { retry++ }
        }
        if(storageError || actionFailed) Glass {
            Label("部分结果未确认，请核对列表。",color=Danger)
            Chip("重新读取") { actionFailed=false; retry++ }
        }
        if (memory!=null) Glass {
            Label("恢复结果尚未保存，离开页面可能丢失这场训练。请释放空间并重试。",color=Danger)
            Chip("重试本机保存") { mutate {
                app.store(receivedKey,memory)
                receivedMemory.remove(key)
                resumeSnapshot(app,memory)
            } }
        } else if (snapshot!=null) Glass {
            Label("本机有一份尚未恢复的训练快照",bold=true)
            Line {
                Chip("重新读取快照") { mutate { snapshot?.let { resumeSnapshot(app,it) } } }
                Chip("放弃快照") { action="放弃快照" }
            }
        } else if (unknown!=null) Glass {
            Label("训练恢复结果未确认。请先查当前训练和回收站。若两处都没有，可能无法找回。",color=Danger)
            Chip("已核对") { mutate { app.store(restoringKey,null) } }
        }
        TrashFilters(category, enabled = !busy) { name ->
            category = name
            cancelSelection()
            canClear = false
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
        else if (!loaded) LifeLoading()
        else PagedRecords(app, category to retry, 30, { offset ->
            (app.get("/trash?types=${filters.getValue(category)}&limit=31&offset=$offset") as Arr).objects()
        }, onRefreshFailure = {
            canClear = false
            single = null
            if (action != "放弃快照") cancelSelection()
        }) { rows ->
            val visible = rows.associate { it.getLong("id") to it.getString("type") }
            LaunchedEffect(rows) {
                canClear = visible.isNotEmpty()
                rowTitles = rows.associate { it.getLong("id") to it.str("title") }
                if (selected.any { (id, type) -> visible[id] != type }) cancelSelection()
            }
            if (selecting) PageBottom {
                SelectionControls(selected.size, selected.isNotEmpty() && selected == visible,
                    { selected = if (selected == visible) emptyMap() else visible }, ::cancelSelection) {
                    if (selected.isNotEmpty()) {
                        Chip("恢复", true) { action = "恢复" }
                        Chip("永久删除") { action = "永久删除" }
                    }
                }
            }
            if (rows.isEmpty()) EmptyCard(
                if (category == "全部") "回收站是空的" else "没有待处理的记录", "删除的内容会先到这里。"
            )
            else TrashRows(rows, selecting, selected.keys, open = { single = it }, toggle = { id, type ->
                selecting = true
                selected = if (id in selected) selected - id else selected + (id to type)
            }) { id, modifier -> Photo(app, "/trash/$id/thumb", modifier) }
        }
    }
    single?.let { row ->
        TrashItemSheet(row, dismiss = { single = null }) { name ->
            val id = row.getLong("id")
            single = null
            rowTitles = rowTitles + (id to row.str("title"))
            selected = mapOf(id to row.getString("type"))
            action = name
        }
    }
    if(action.isNotEmpty()) {
        val singleSession=selected.size==1 && "session" in selected.values
        val hasPendingSnapshot=memory!=null || snapshot!=null || unknown!=null
        val conflict = when {
            action != "恢复" -> null
            storageError && singleSession -> "无法读取本机训练状态。请先重新读取，再恢复训练。"
            else -> trashConflictSummary(selected, rowTitles, activeWorkout, hasPendingSnapshot)
        }
        if(action=="恢复" && conflict!=null) {
            val sessionIds=trashSessionConflictIds(selected)
            val others=selected.filterKeys { it !in sessionIds }
            val closeConflict={
                action=""
                if(!selecting) selected=emptyMap()
            }
            Sheet("存在冲突项", closeConflict, footer={
                Line(Modifier.fillMaxWidth().padding(vertical=12.dp)) {
                    if(others.isNotEmpty()) {
                        Chip("取消", onClick=closeConflict)
                        Action("排除冲突项并继续", Modifier.weight(1f)) {
                            // Only update the selection here. The following dialog confirms the exact list.
                            selected=others
                        }
                    } else {
                        Action("知道了", Modifier.weight(1f)) { closeConflict() }
                    }
                }
            }) {
                Label(conflict, color=Danger)
                if(others.isNotEmpty()) {
                    val preview=others.entries.take(5).joinToString("\n") { (id, type) ->
                        "· ${trashItemLabel(id, type, rowTitles[id].orEmpty())}"
                    }
                    val more=if(others.size>5) "\n…等共 ${others.size} 条" else ""
                    Label("其余可单独恢复的条目：\n$preview$more", color=Muted, size=13)
                }
            }
        } else {
            val reason=restoreReason(selected)
            val prompt=when(action){
                "放弃快照" -> "将删除本机收到的唯一快照，无法撤销。"
                "清空" -> "永久删除所有分类中的记录和图片，无法撤销。"
                "永久删除" -> "这 ${selected.size} 条记录和相关图片将无法恢复。"
                else -> reason ?: restorePrompt(selected, rowTitles)
            }
            val destructive = action in setOf("清空", "永久删除", "放弃快照")
            val title = if (action == "恢复") "确认恢复？" else action
            val confirmText = if (destructive) action else "确认恢复"
            Confirm(title, prompt, {
                action = ""
                if (!selecting) selected = emptyMap()
            }, confirmText = confirmText, destructive = destructive) {
                if (busy || action.isEmpty()) return@Confirm
                val method=action
                val ids=selected.keys.toList()
                action=""
                if(method=="恢复" && reason!=null) app.toast(reason)
                else mutate {
                    val payload=json("ids" to ids)
                    when(method){
                        "放弃快照" -> app.storeAll(mapOf(receivedKey to null,restoringKey to null))
                        "清空" -> {
                            app.post("/trash/clear")
                            canClear=false
                            app.toast("已清空回收站")
                        }
                        "永久删除" -> {
                            app.post("/trash/purge",payload)
                            app.toast("已永久删除 ${ids.size} 条")
                        }
                        "恢复" -> {
                            if(singleSession) {
                                val workoutActive = hasWorkout(app)
                                if(receivedMemory[key]!=null || app.load(receivedKey)!=null || app.load(restoringKey)!=null ||
                                    workoutActive) {
                                    activeWorkout=workoutActive
                                    app.toast("请先处理已有训练或待确认的恢复结果")
                                    return@mutate
                                }
                                app.store(restoringKey,ids.single().toString())
                                if (hasWorkout(app)) {
                                    activeWorkout=true
                                    app.store(restoringKey,null)
                                    app.toast("请先处理当前训练")
                                    return@mutate
                                }
                            }
                            val result=app.post("/trash/restore",payload) as Arr
                            if(singleSession) {
                                val raw=result.toString()
                                receivedMemory[key]=raw
                                app.store(receivedKey,raw)
                                receivedMemory.remove(key)
                                resumeSnapshot(app,raw)
                            }
                            val notes=result.objects().map { it.str("note") }.filter { it.isNotBlank() }
                            if(notes.isNotEmpty()) notice=notes.joinToString("\n")
                            if(!singleSession) {
                                if(result.length()==ids.size) app.toast("已恢复 ${ids.size} 条")
                                else actionFailed=true
                            }
                        }
                    }
                }
            }
        }
    }
}
