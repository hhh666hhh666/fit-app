package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TrashPage(app:FitApp) {
    var category by rememberSaveable { mutableStateOf("全部") }
    var selecting by remember(app.userId) { mutableStateOf(false) }
    var selected by remember(app.userId) { mutableStateOf(mapOf<Long,String>()) }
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
            pending=app.readWorkout().abandoned.size
            if(pending>0) {
                checking=true
                try {
                    flushWorkouts(app)
                    pending=app.readWorkout().abandoned.size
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
        if(canClear && !selecting && !busy && !checking && memory==null)
            Chip("清空") { action="清空" }
    }) {
        Label("删除的内容在这里保留 30 天，到期自动清除。长按可以多选。",color=Muted,size=13)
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
        LifeOptions {
            filters.keys.forEach { name ->
                val active = category == name
                Label(name, Modifier.background(if (active) Ink else Frost, androidx.compose.foundation.shape.CircleShape)
                    .clickable(enabled = !busy) { category=name; cancelSelection(); canClear=false }
                    .padding(horizontal=14.dp,vertical=10.dp),size=14,color=if (active) Surface else Ink,bold=active)
            }
        }
        if(!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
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
            rows.forEach { row ->
                val id=row.getLong("id")
                val type=row.getString("type")
                val pick={ selecting=true; selected=if(id in selected) selected-id else selected+(id to type) }
                Glass {
                    Line(Modifier.fillMaxWidth().combinedClickable(onClick={
                        if(selecting) pick() else single=row
                    },onLongClick=pick)) {
                        if (selecting) Checkbox(id in selected,{pick()})
                        if(row.optBoolean("hasThumb")) Photo(app,"/trash/$id/thumb",Modifier.size(50.dp))
                        Column(Modifier.weight(1f)) {
                            Label("${labels[type].orEmpty()} · ${row.str("title")}",bold=true)
                            Label(row.str("summary"),color=Muted,size=13)
                            Label("${row.str("deletedAt").replace('T',' ').take(16)}  删除",size=12,color=Muted)
                        }
                        Label("余 ${row.optInt("remainingDays")} 天",size=12,color=Accent)
                    }
                }
            }
        }
    }
    single?.let { row ->
        Sheet(row.str("title"),{single=null}) {
            Label(row.str("summary"),color=Muted)
            for(name in listOf("恢复","永久删除")) Chip(name) {
                single=null
                selected=mapOf(row.getLong("id") to row.getString("type"))
                action=name
            }
        }
    }
    if(action.isNotEmpty()) {
        val singleSession=selected.size==1 && "session" in selected.values
        val reason=restoreReason(selected)
        val prompt=when(action){
            "放弃快照" -> "将删除本机收到的唯一快照，无法撤销。"
            "清空" -> "永久删除所有分类中的记录和图片，无法撤销。"
            "永久删除" -> "这 ${selected.size} 条记录和相关图片将无法恢复。"
            else -> reason ?: if(singleSession) "恢复后继续训练。若领取中断且本机尚未收到快照，这场训练可能丢失。"
                else "恢复 ${selected.size} 条记录？"
        }
        val destructive = action in setOf("清空", "永久删除", "放弃快照")
        Confirm(action, prompt, {
            action = ""
            if (!selecting) selected = emptyMap()
        }, confirmText = if (destructive) action else "确认", destructive = destructive) {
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
                            if(receivedMemory[key]!=null || app.load(receivedKey)!=null || app.load(restoringKey)!=null ||
                                hasWorkout(app)) {
                                app.toast("请先处理已有训练或待确认的恢复结果")
                                return@mutate
                            }
                            app.store(restoringKey,ids.single().toString())
                            if (hasWorkout(app)) {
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
