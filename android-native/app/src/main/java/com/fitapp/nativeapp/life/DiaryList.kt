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

import android.net.Uri
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay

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
        hasDraft=app.load(draftKey(0))!=null
    }
    BackHandler(selected.isNotEmpty()) { selected=emptySet() }
    Page(app,"日记",actions={
        Chip(if(selected.isNotEmpty())"取消" else "写日记",selected.isEmpty()) {
            if(selected.isNotEmpty()) selected=emptySet() else app.go("diary-entry")
        }
    }) {
        if(hasDraft || writing?.dirty==true) Glass(onClick={app.go("diary-entry")}) {
            Label("继续上次未保存的日记  ›",color=Accent,bold=true)
        }
        Field(q,{q=it; selected=emptySet(); page=0},"搜索全部日记",Modifier.fillMaxWidth())
        if(q.isBlank()) Line {
            Chip("上月") { date=month.minusMonths(1).toString(); page=0; selected=emptySet() }
            Num("${month.year} 年 ${month.monthValue} 月",Modifier.weight(1f),size=18)
            if(month<now) Chip("下月") { date=month.plusMonths(1).toString(); page=0; selected=emptySet() }
        }
        if(selected.isNotEmpty()) Line {
            Label("已选 ${selected.size} 篇",Modifier.weight(1f))
            Chip("删除") { photos=false; confirm=true }
        }
        LoadLife(app, Triple(date,q,page),{
            if(q.isNotBlank()) delay(250)
            (app.get("/diary?month=$month&keyword=${Uri.encode(q.trim())}&limit=21&offset=${page*20}") as Arr).objects()
        }) { rows ->
            if(rows.isEmpty()) Glass {
                Label(if(q.isBlank()) "这个月还没有写日记" else "没有搜到相关日记", color=Muted)
            }
            rows.take(20).groupBy { it.str("writtenAt").take(10) }.forEach { (day,entries) ->
                Label(day,color=Muted,size=13,bold=true)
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
            Pages(page,rows.size>20) { page=it }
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
            app.post("/diary/batch-delete",json("ids" to ids,"withPhotos" to photos))
            confirm=false
            page=0
            selected=emptySet()
        }
    }
}
