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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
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
    var selecting by remember(app.userId) { mutableStateOf(false) }
    var selected by remember(app.userId) { mutableStateOf(setOf<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf(false) }
    var hasDraft by remember { mutableStateOf(false) }
    val writing=memoryDraft(app,0)
    LaunchedEffect(app.userId,writing,app.revision) {
        try { hasDraft=app.load(draftKey(0))!=null }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) { app.toast("无法读取本机草稿") }
    }
    fun cancelSelection() {
        selected = emptySet()
        selecting = false
        confirm = false
    }
    fun leave() {
        if (selecting) cancelSelection() else app.back()
    }
    BackHandler(selecting) { leave() }
    Page(app,"日记", restoreList = true, onBack=::leave,actions={
        if (!selecting && q.isBlank()) {
            Line(Modifier.heightIn(min = 54.dp)) {
                Row(Modifier.glassFrame(CircleShape, FloatFrost),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label("‹", Modifier.semantics { contentDescription = "上个月" }
                        .clickable { date=month.minusMonths(1).toString() }
                        .padding(horizontal=14.dp, vertical=7.dp), size=18)
                    Num("${month.year}年${month.monthValue}月",size=14)
                    val canAdvance = month < now
                    Label("›", Modifier.semantics { contentDescription = "下个月" }
                        .clickable(enabled = canAdvance) { date=month.plusMonths(1).toString() }
                        .padding(horizontal=14.dp, vertical=7.dp), size=18,
                        color=if(canAdvance) Ink else Muted.copy(alpha=.48f))
                }
            }
        }
    }) {
        if (!selecting) PageAction("写一篇") { app.go("diary-entry") }
        if(!selecting && (hasDraft || writing?.dirty==true)) Glass(onClick={app.go("diary-entry")}) {
            Label("继续上次未保存的日记  ›",color=Accent,bold=true)
        }
        Field(q, { q = it; cancelSelection() }, "搜索全部日记", Modifier.fillMaxWidth())
        PagedRecords(app, date to q, 20, { offset ->
            if (q.isNotBlank() && offset == 0) delay(250)
            (app.get("/diary?month=$month&keyword=${Uri.encode(q.trim())}&limit=21&offset=$offset") as Arr).objects()
        }, onRefreshFailure = ::cancelSelection) { rows ->
            val visible = rows.mapTo(mutableSetOf()) { it.getLong("id") }
            LaunchedEffect(rows) {
                if (!visible.containsAll(selected)) {
                    selected = selected.intersect(visible)
                    confirm = false
                }
            }
            if (selecting) PageBottom {
                SelectionControls(selected.size, visible.isNotEmpty() && selected.containsAll(visible),
                    { selected = selected.toggleScope(visible) }, ::cancelSelection) {
                    if (selected.isNotEmpty()) Chip("删除") { photos = false; confirm = true }
                }
            }
            if(rows.isEmpty()) Glass {
                Label(if(q.isBlank()) "这个月还没有写日记" else "没有搜到相关日记", color=Muted)
            }
            rows.groupBy { it.str("writtenAt").take(10) }.forEach { (day,entries) ->
                val written=LocalDate.parse(day)
                val year=if(written.year!=app.day.year)"${written.year}年" else ""
                Label(year+written.calendarLabel()+" 周${WEEKDAYS[written.dayOfWeek.value-1]}",color=Muted,size=13,bold=true)
                Glass {
                    entries.forEachIndexed { index,row ->
                        val id=row.getLong("id")
                        val toggle = { selecting = true; selected = selected.toggleScope(setOf(id)) }
                        if(index>0) HorizontalDivider(color=LineColor)
                        DiaryListRow(row, selecting, id in selected, toggle) { app.go("diary-entry", id) }
                    }
                }
            }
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
            cancelSelection()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiaryListRow(row: Obj, selecting: Boolean, selected: Boolean, toggle: () -> Unit, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(
        onClick = if (selecting) toggle else open, onLongClick = toggle
    ).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (selecting) Checkbox(selected, { toggle() })
        Num(row.str("writtenAt").drop(11).take(5), Modifier.padding(top = 2.dp), size = 13, color = Muted)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val title = row.str("title")
            val preview = plainTitle(row.str("preview"))
            if (title.isNotBlank()) Label(title, bold = true)
            if (preview.isNotBlank() || title.isBlank()) Text(preview.ifBlank { "查看日记" },
                color = Muted, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
