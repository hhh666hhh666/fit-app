package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

import android.net.Uri
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiaryList(app:FitApp) {
    val now=YearMonth.from(app.day)
    var date by rememberSaveable { mutableStateOf(now.toString()) }
    val month=YearMonth.parse(date)
    var q by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf(false) }
    var hasDraft by remember { mutableStateOf(false) }
    val writing=memoryDraft(app,0)
    LaunchedEffect(app.userId,writing,app.revision) {
        try { hasDraft=app.load(draftKey(0))!=null }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) { app.toast("无法读取本机草稿") }
    }
    fun leave() {
        if(selected.isEmpty()) app.back() else selected=emptySet()
    }
    BackHandler(selected.isNotEmpty()) { leave() }
    Page(app,"日记", restoreList = true, onBack=::leave,actions={
        if(selected.isNotEmpty()) Chip("取消") { selected=emptySet() }
        else if (q.isBlank()) {
            Line(Modifier.heightIn(min = 54.dp)) {
                Row(Modifier.glassFrame(CircleShape, FloatFrost),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label("‹", Modifier.semantics { contentDescription = "上个月" }
                        .clickable { date=month.minusMonths(1).toString(); page=0 }
                        .padding(horizontal=14.dp, vertical=7.dp), size=18)
                    Num("${month.year}年${month.monthValue}月",size=14)
                    val canAdvance = month < now
                    Label("›", Modifier.semantics { contentDescription = "下个月" }
                        .clickable(enabled = canAdvance) { date=month.plusMonths(1).toString(); page=0 }
                        .padding(horizontal=14.dp, vertical=7.dp), size=18,
                        color=if(canAdvance) Ink else Muted.copy(alpha=.48f))
                }
            }
        }
    }) {
        if (selected.isEmpty()) PageAction("写一篇") { app.go("diary-entry") }
        if(selected.isEmpty() && (hasDraft || writing?.dirty==true)) Glass(onClick={app.go("diary-entry")}) {
            Label("继续上次未保存的日记  ›",color=Accent,bold=true)
        }
        Field(q,{q=it; selected=emptySet(); page=0},"搜索全部日记",Modifier.fillMaxWidth())
        LoadLife(app, Triple(date,q,page),{
            if(q.isNotBlank()) delay(250)
            (app.get("/diary?month=$month&keyword=${Uri.encode(q.trim())}&limit=21&offset=${page*20}") as Arr).objects()
        }) { rows ->
            val visible=rows.take(20).mapTo(mutableSetOf()) { it.getLong("id") }
            LaunchedEffect(rows) {
                if(!visible.containsAll(selected)) {
                    selected=selected.intersect(visible)
                    confirm=false
                }
            }
            if(selected.isNotEmpty()) Line {
                Label("已选 ${selected.size} 篇",Modifier.weight(1f))
                Chip(if(visible==selected)"取消全选" else "全选本页") {
                    selected=if(visible==selected)emptySet() else visible
                }
                Chip("删除") { photos=false; confirm=true }
            }
            if(rows.isEmpty()) Glass {
                Label(if(q.isBlank()) "这个月还没有写日记" else "没有搜到相关日记", color=Muted)
            }
            rows.take(20).groupBy { it.str("writtenAt").take(10) }.forEach { (day,entries) ->
                val written=LocalDate.parse(day)
                val year=if(written.year!=app.day.year)"${written.year}年" else ""
                Label(year+written.calendarLabel()+" 周${WEEKDAYS[written.dayOfWeek.value-1]}",color=Muted,size=13,bold=true)
                Glass {
                    entries.forEachIndexed { index,row ->
                        val id=row.getLong("id")
                        val toggle={ selected=if(id in selected) selected-id else selected+id }
                        if(index>0) HorizontalDivider(color=LineColor)
                        Line(Modifier.fillMaxWidth().combinedClickable(
                            onClick={ if(selected.isEmpty()) app.go("diary-entry",id) else toggle() },
                            onLongClick=toggle
                        ).padding(vertical=6.dp)) {
                            if(selected.isNotEmpty()) Checkbox(id in selected,{toggle()})
                            Num(row.str("writtenAt").drop(11).take(5),size=14,color=Muted)
                            Column(Modifier.weight(1f)) {
                                if(row.str("title").isNotEmpty()) Label(row.str("title"),bold=true)
                                Label(plainTitle(row.str("preview")).ifBlank { "查看日记" },size=14,color=Muted)
                            }
                            Label("›",color=Muted)
                        }
                    }
                }
            }
            Pages(page,rows.size>20) { page=it; selected=emptySet() }
        }
    }
    if(confirm) Sheet("删除 ${selected.size} 篇日记？",{ confirm=false }) {
        Label("移入回收站后保留 30 天。默认保留图片。",color=Muted)
        Line {
            Checkbox(photos,{photos=it})
            Label("同时删除仅由这些日记引用的日记图片")
        }
        SaveAction(app,"确认删除",selected.isNotEmpty()) {
            val ids=selected.toList()
            val withPhotos=photos
            for(id in ids) {
                val draft=memoryDraft(app,id)
                if(draft?.dirty==true || draft?.saving==true || app.queued("diary:${app.userId}:$id")
                    || app.load(draftKey(id))!=null) {
                    app.toast("选中的日记有本机修改，请先保存或放弃草稿")
                    return@SaveAction
                }
            }
            if(!confirm || selected!=ids.toSet()) return@SaveAction
            app.post("/diary/batch-delete",json("ids" to ids,"withPhotos" to withPhotos))
            confirm=false
            page=0
            selected=emptySet()
        }
    }
}
