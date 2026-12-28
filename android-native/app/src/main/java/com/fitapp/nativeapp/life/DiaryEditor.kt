package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.Alignment
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

private val formats=listOf("标题","粗体","斜体","列表","编号","引用块","分割线","代码","链接")

internal fun formatSelection(input:TextFieldValue,operation:String):TextFieldValue {
    val text=input.text
    val start=input.selection.min
    val end=input.selection.max
    val selected=text.substring(start,end)
    fun wrap(before:String,after:String,sample:String):TextFieldValue {
        val body=selected.ifEmpty { sample }
        val pos=start+before.length
        return TextFieldValue(text.replaceRange(start,end,before+body+after),TextRange(pos,pos+body.length))
    }
    return when(operation) {
        "粗体" -> wrap("**","**","粗体")
        "斜体" -> wrap("*","*","斜体")
        "代码" -> if('\n' in selected) wrap("```\n","\n```","") else wrap("`","`","代码")
        "链接" -> wrap("[","](https://)","文字")
        else -> {
            val left=text.lastIndexOf('\n',start-1)+1
            val newText=text.substring(left,end).split('\n').mapIndexed { i,line ->
                when(operation) {
                    "标题" -> "## "
                    "列表" -> "- "
                    "编号" -> "${i+1}. "
                    "引用块" -> "> "
                    else -> ""
                }+line
            }.joinToString("\n")
            TextFieldValue(text.replaceRange(left,end,newText),TextRange(left+newText.length))
        }
    }
}

@Composable
internal fun DiaryEntry(app:FitApp,id:Long) {
    var draft by remember(app.userId,app.epoch,id) { mutableStateOf<Draft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(app.userId,app.epoch,id,retry) {
        error=null
        try {
            draftFor(app,id).bindEditor { draft = it }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { error=(e as? ApiError)?.message ?: "暂时无法读取日记" }
    }
    val d=draft
    if(d==null) {
        Page(app,"日记") {
            if(error!=null) Glass {
                Label(error.orEmpty(),color=Danger)
                Chip("重试") { retry++ }
            } else LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
        }
        return
    }
    var edit by rememberSaveable(id) { mutableStateOf(id==0L || d.dirty) }
    var decision by remember { mutableStateOf("") }
    val waiting=app.queued(d.group)
    val busy=d.saving || d.closed
    val issue=d.uncertain && !busy
    val typing = edit && !busy && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val date = d.at.toLocalDate()
    val timestamp = "$date ${d.at.toLocalTime().toString().take(5)}"
    Page(app,if(id==0L) "写日记" else "${date.monthValue}月${date.dayOfMonth}日",showHeader = !typing,
        headerGap = if (edit) 3.dp else 10.dp, actions={
        if (!busy) HeaderSegments(listOf("编辑","预览"), if(edit) 0 else 1) { edit = it == 0 }
    }, dock = {
        if (!busy && (edit || d.dirty)) Column(Modifier.fillMaxWidth().padding(horizontal = PageGutter).padding(top = if (typing) 4.dp else 0.dp, bottom = if (typing) 0.dp else if (edit) 9.dp else 6.dp)
            .glassShadow(FormRound, floating = false).clip(FormRound).background(Frost)
            .border(.5.dp, FrostEdge.copy(alpha = .55f), FormRound).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Line {
                Box(Modifier.weight(1f)) {
                    if (edit) DateLine(d.at, arrows = !compactForm()) { d.at=it; d.changed() }
                    else Label(timestamp, color=Muted, size=13)
                }
                if (!issue && d.dirty) Chip("保存", true) { d.save() }
            }
            if (edit) {
                EditorTools(app,d)
                DiaryLength(d.value.text.length)
            }
        } else if (!edit || busy) {
            Label(timestamp, Modifier.padding(horizontal = PageGutter + 8.dp).padding(bottom = 8.dp),
                color = Muted, size = 14)
        }
    }) {
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
        if(issue) Glass {
            Label("上次保存结果未确认。返回日记列表，核对日期和正文后再操作。",color=Danger)
            if(id>0) LoadLife(app,id,{ app.get("/diary/$id") as Obj }) { saved ->
                Label("服务器上的版本",bold=true)
                Label(saved.str("title"),size=16)
                Label(saved.str("content"),size=14,color=Muted)
            }
            Chip("已核对，未保存") { decision="继续保存" }
        }
        if(waiting) Label("还有图片待插入，请等上传完成或移除任务后再保存。",color=Accent,size=13)
        if(d.failed) Line {
            Label("本机保存失败",Modifier.weight(1f),color=Danger)
            Chip("重试") { d.changed() }
        }
        if(edit && !busy) Glass {
            BasicTextField(d.title, { if (it.length <= 50) { d.title = it; d.changed() } else app.toast("标题最多 50 字") },
                Modifier.fillMaxWidth().padding(top = if (typing) 0.dp else 7.dp, bottom = if (typing) 10.dp else 11.dp), singleLine = true,
                textStyle = TextStyle(color = Ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold),
                cursorBrush = SolidColor(Accent),
                decorationBox = { input ->
                    Box {
                        if (d.title.isEmpty()) Label("标题（可不填）", size = 21, color = Muted)
                        input()
                    }
                })
            BasicTextField(d.value, { d.edit(it) }, Modifier.fillMaxWidth().heightIn(292.dp, 440.dp),
                textStyle = TextStyle(color = Ink, fontSize = 17.sp, lineHeight = 27.sp),
                cursorBrush = SolidColor(Accent), decorationBox = { input ->
                    Box {
                        if (d.value.text.isEmpty()) Label("写点什么，支持 Markdown", size = 17, color = Muted)
                        input()
                    }
                })
        }
        else DiaryPreview(app, d.title, d.value.text)
        if(!busy && (d.dirty || waiting)) Line {
            Label(if(d.failed)"草稿尚未落盘" else "草稿仅保留在这台设备上",Modifier.weight(1f),color=Muted,size=13)
            Chip("放弃草稿") { decision="放弃草稿" }
        }
    }
    if(decision.isNotEmpty()) {
        val discard=decision=="放弃草稿"
        Confirm(decision, if(discard) "放弃本机编辑并取消未完成的图片任务？已上传图片仍保留在相册。"
            else "确认列表中没有这次修改？重复保存可能新建两篇日记。", { decision="" }, if (discard) "放弃" else "继续编辑", discard) {
            decision=""
            if(discard) d.discard() else { d.uncertain=false; d.changed(); edit=true }
        }
    }
}

@Composable
internal fun DiaryLength(length: Int) {
    if (length < 19000) return
    val excess = length - 20000
    Label("$length / 20000", size = 12, color = if (excess > 0) Danger else Muted)
    if (excess > 0) Label("超出 $excess 字，删减后才能保存。", color = Danger, size = 13)
}

@Composable
internal fun DiaryPreview(app: FitApp, title: String, content: String) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).glassFrame()
        .padding(start = CardInset, end = CardInset, top = 15.dp, bottom = CardInset),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title.isNotBlank()) Text(title, color = Ink, fontSize = 25.sp, lineHeight = 34.sp,
            fontWeight = FontWeight.Black, style = LocalTextStyle.current.copy(lineHeightStyle = diaryLineHeightStyle))
        if (content.isNotBlank()) Column {
            LifeMarkdown(app, content, diary = true)
        } else if (title.isBlank()) Label("还没有内容", color = Muted)
    }
}

@Composable
private fun EditorTools(app:FitApp,d:Draft) {
    var sheet by rememberSaveable { mutableStateOf("") }
    fun open(name:String) {
        d.picker?.let(d.positions::remove)
        d.picker=d.positions.track(d.value.selection.min)
        sheet=name
    }
    fun dismiss() {
        d.picker?.let(d.positions::remove)
        d.picker=null
        sheet=""
    }
    fun insert(block:String) {
        d.picker?.let { d.insert(it,block) }
        dismiss()
    }
    val pick=rememberPickImage(app,multiple=true) { uris ->
        val cursor=d.picker
        if(cursor!=null && d.current && !d.saving) {
            val marks=uris.map { d.positions.track(cursor.position) }
            dismiss()
            uris.zip(marks).forEach { (uri,mark) ->
                app.upload("/diary/photos",uri,"日记图片",group=d.group,
                    onRemove={ d.positions.remove(mark) }) { result ->
                    val id=(result as? Number)?.toLong()
                    if(id!=null && id>0) d.insert(mark,photoMarkdown("diary",id))
                    else {
                        d.positions.remove(mark)
                        app.toast("图片编号未确认，请在相册中核对")
                    }
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        formats.forEach { op ->
            Chip(op) {
                if(op=="分割线") d.insert(d.positions.track(d.value.selection.min),"---")
                else d.edit(formatSelection(d.value,op))
            }
        }
        Chip("图片",true) { open("图片") }
        Chip("引用记录") { open("引用记录") }
    }
    when(sheet) {
        "图片" -> Sheet("插入图片",::dismiss) {
            Action("上传新图",Modifier.fillMaxWidth()) { sheet=""; pick() }
            Chip("从相册选") { sheet="相册" }
        }
        "相册" -> AlbumSheet(app,::dismiss,::insert)
        "引用记录" -> Sheet("引用记录",::dismiss) {
            var day by remember { mutableStateOf(d.at.toLocalDate()) }
            DiaryReferenceDay(day, app.day) { day = it }
            LoadLife(app,day,{(app.get("/diary/refs/candidates?date=$day") as Arr).objects()}) { rows ->
                if(rows.isEmpty()) Label("当天没有可引用的训练或饮食",color=Muted)
                rows.forEach { row ->
                    Glass(onClick={ insert(refMarkdown(row)) }) {
                        Label(refTitle(row),bold=true)
                        Label(refDescription(row),color=Muted,size=13)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiaryReferenceDay(day: LocalDate, today: LocalDate, choose: (LocalDate) -> Unit) {
    Line(Modifier.fillMaxWidth()) {
        IconButton(onClick = { choose(day.minusDays(1)) }) {
            Icon(Icons.Rounded.ChevronLeft, "前一天", tint = Ink)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            DayChip(day) { choose(it) }
        }
        IconButton(onClick = { choose(day.plusDays(1)) }, enabled = day < today) {
            Icon(Icons.Rounded.ChevronRight, "后一天", tint = if (day < today) Ink else Muted.copy(alpha = .4f))
        }
    }
}
