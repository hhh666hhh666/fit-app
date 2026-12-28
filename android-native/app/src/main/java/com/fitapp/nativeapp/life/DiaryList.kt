package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.scale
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

// The server only knows saved references. Read full entries, never the truncated list preview.
internal suspend fun diaryDeleteTouchesDraft(
    ids: List<Long>, stored: Set<Long>, pending: () -> Set<Long>, content: suspend (Long) -> String
): Boolean {
    val protectedIds = stored + pending()
    if (protectedIds.isEmpty()) return false
    val selectedPhotos = mutableSetOf<Long>()
    for (id in ids) {
        val references = diaryPhotoIds(content(id))
        if (references.any { it in protectedIds }) return true
        selectedPhotos += references
    }
    // A pending upload may have inserted an image while the entries were loading.
    return pending().any { it in selectedPhotos }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiaryList(app:FitApp) {
    val now=YearMonth.from(app.day)
    var date by rememberSaveable { mutableStateOf(now.toString()) }
    val month=YearMonth.parse(date)
    var q by rememberSaveable { mutableStateOf("") }
    // Months share one selection. A refresh or account change invalidates the entire selection.
    val revision = app.revision
    val session = app.epoch
    var selecting by remember(app.userId, revision) { mutableStateOf(false) }
    var selected by remember(app.userId, app.revision) { mutableStateOf(setOf<Long>()) }
    var confirm by remember(app.userId, app.revision) { mutableStateOf(false) }
    var outsideList by remember { mutableIntStateOf(0) }
    var photos by remember { mutableStateOf(false) }
    var hasDraft by remember(app.userId) { mutableStateOf(false) }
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
    val resume = hasDraft || writing?.dirty == true
    val holder = rememberSaveableStateHolder()
    @Composable
    fun records() {
        DiaryListBody(app, selecting, resume, onWrite = { app.go("diary-entry") }) {
            if (!selecting && resume) Glass(onClick = { app.go("diary-entry") }) {
                Label("继续上次未保存的日记  ›", color = Accent, bold = true)
            }
            PagedRecords(app, date to q, 20, { offset ->
                if (q.isNotBlank() && offset == 0) delay(250)
                (app.get("/diary?month=$month&keyword=${Uri.encode(q.trim())}&limit=21&offset=$offset") as Arr).objects()
            }, onRefreshFailure = ::cancelSelection) { rows ->
                val visible = rows.mapTo(mutableSetOf()) { it.getLong("id") }
                if (selecting && selected.any { it !in visible }) {
                    Label("已选数量包含其他月份，全选只作用于本月已加载的日记。", color = Muted, size = 13)
                }
                if (selecting) PageBottom {
                    SelectionControls(selected.size, visible.isNotEmpty() && selected.containsAll(visible),
                        { selected = selected.toggleScope(visible) }, ::cancelSelection) {
                        if (selected.isNotEmpty()) Chip("删除") {
                            outsideList = selected.count { it !in visible }
                            photos = false
                            confirm = true
                        }
                    }
                }
                if(rows.isEmpty()) Glass {
                    Label(if(q.isBlank()) "这个月还没有写日记" else "没有搜到相关日记", color=Muted)
                }
                rows.groupBy { it.str("writtenAt").take(10) }.forEach { (day,entries) ->
                    val written=LocalDate.parse(day)
                    val year=if(written.year!=app.day.year)"${written.year}年" else ""
                    Label(year+written.calendarLabel()+" 周${WEEKDAYS[written.dayOfWeek.value-1]}",color=Muted,size=13,bold=true)
                    Glass(verticalInset = 10.dp) {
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
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("日记", true, ::leave) {
            if (q.isBlank()) {
                Line(Modifier.heightIn(min = 54.dp)) {
                    Row(Modifier.glassFrame(CircleShape, FloatFrost),
                        verticalAlignment = Alignment.CenterVertically) {
                        FitIcon(Glyph.ChevronRight, Ink, Modifier.semantics { contentDescription = "上个月" }
                            .clickable { date=month.minusMonths(1).toString() }
                            .padding(10.dp).size(18.dp).scale(scaleX = -1f, scaleY = 1f))
                        Num("${month.year}年${month.monthValue}月",size=14)
                        val canAdvance = month < now
                        FitIcon(Glyph.ChevronRight, if (canAdvance) Ink else Muted.copy(alpha = .48f),
                            Modifier.semantics { contentDescription = "下个月" }
                            .clickable(enabled = canAdvance) { date=month.plusMonths(1).toString() }
                            .padding(10.dp).size(18.dp))
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = PageGutter).padding(bottom = 10.dp)) {
            LibrarySearch(q, "搜索全部日记", softHint = true, iconGap = 5.dp) { value ->
                if (value != q) { q = value; cancelSelection() }
            }
        }
        // Keep the field mounted while the search results replace the monthly scroll state.
        Box(Modifier.weight(1f)) {
            if (q.isBlank()) holder.SaveableStateProvider("browse") { key(date) { records() } }
            else records()
        }
    }
    if(confirm) Sheet("删除 ${selected.size} 篇日记？",{ confirm=false }) {
        if (outsideList > 0) Label("其中 $outsideList 篇不在当前列表中，确认后会一并删除。", color = Danger)
        Label("移入回收站后保留 30 天。默认保留图片。",color=Muted)
        DiaryDeletePicturesOption(photos) { photos = it }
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
            fun stillConfirmed() = confirm && selected == ids.toSet() && photos == withPhotos &&
                app.revision == revision && app.epoch == session
            if (!stillConfirmed()) return@SaveAction
            if (withPhotos) {
                val conflict = diaryDeleteTouchesDraft(ids, app.storedDiaryPhotoIds(), { app.pendingDiaryPhotoIds() }) { id ->
                    if (!stillConfirmed()) throw CancellationException()
                    (app.get("/diary/$id") as Obj).getString("content")
                }
                if (conflict) {
                    app.toast("图片正用于本机草稿，请先保存草稿或取消勾选删除图片")
                    return@SaveAction
                }
            }
            if (!stillConfirmed()) return@SaveAction
            app.post("/diary/batch-delete",json("ids" to ids,"withPhotos" to withPhotos))
            confirm=false
            cancelSelection()
        }
    }
}

@Composable
internal fun DiaryListBody(
    app: FitApp, selecting: Boolean, resume: Boolean, onWrite: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    FloatingListPage(
        app, "日记", selecting, if (resume) "继续写" else "写一篇",
        Icons.Outlined.Edit, onWrite, showHeader = false, content = content
    )
}

@Composable
internal fun DiaryDeletePicturesOption(checked: Boolean, onChange: (Boolean) -> Unit) {
    Line(Modifier.fillMaxWidth().toggleable(
        value = checked, role = Role.Checkbox, onValueChange = onChange
    ).heightIn(min = 48.dp)) {
        Checkbox(checked, onCheckedChange = null)
        Label("同时删除仅由这些日记引用的日记图片", Modifier.weight(1f))
    }
    Label(if (checked) "其他已保存的日记引用的图片和餐照不会删除。" else "不勾选时，图片仍保留在相册中。",
        size = 13, color = Muted)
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
                color = Ink.copy(alpha = .87f), fontSize = 13.5.sp, lineHeight = 20.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
