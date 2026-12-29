package com.fitapp.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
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
            } else LifeLoading()
        }
        return
    }
    DiaryEntryContent(d)
}

@Composable
internal fun DiaryEntryContent(d: Draft) {
    val app = d.app
    val id = d.id
    var edit by rememberSaveable(id) { mutableStateOf(id==0L || d.dirty) }
    var decision by remember { mutableStateOf("") }
    val waiting=app.queued(d.group)
    val busy=d.saving || d.closed
    val issue=d.uncertain && !busy
    val date = d.at.toLocalDate()
    val timestamp = "$date ${d.at.toLocalTime().toString().take(5)}"
    DiaryPage(app,if(id==0L) "写日记" else "${date.monthValue}月${date.dayOfMonth}日",
        headerGap = if (edit) 3.dp else 10.dp, actions={
        if (!busy) HeaderSegments(listOf("编辑","预览"), if(edit) 0 else 1) { edit = it == 0 }
    }, dock = {
        if (!busy && (edit || d.dirty)) Column(Modifier.fillMaxWidth().padding(horizontal = PageGutter)
            .padding(bottom = if (edit) 9.dp else 6.dp)
            .glassShadow(FormRound, floating = false).clip(FormRound).background(Frost)
            .border(.5.dp, FrostEdge.copy(alpha = .55f), FormRound).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (edit) {
                EditorTools(app, d, canSave = !issue && d.dirty)
                DiaryLength(d.value.text.length)
            } else Line {
                Label(timestamp, Modifier.weight(1f), color=Muted, size=13)
                if (!issue && d.dirty) Chip("保存", true) { d.save() }
            }
        } else if (!edit || busy) {
            Label(timestamp, Modifier.padding(horizontal = PageGutter + 8.dp).padding(bottom = 8.dp),
                color = Muted, size = 14)
        }
    }) { viewport ->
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
        if(edit && !busy) Glass(Modifier.heightIn(max = viewport)) {
            BasicTextField(d.title, { if (it.length <= 50) { d.title = it; d.changed() } else app.toast("标题最多 50 字") },
                Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 11.dp), singleLine = true,
                textStyle = TextStyle(color = Ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold),
                cursorBrush = SolidColor(Accent),
                decorationBox = { input ->
                    Box {
                        if (d.title.isEmpty()) Label("标题（可不填）", size = 21, color = Muted)
                        input()
                    }
                })
            DiaryBody(d.value, d::edit)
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
private fun DiaryPage(
    app: FitApp, title: String, headerGap: Dp,
    actions: @Composable RowScope.() -> Unit, dock: @Composable () -> Unit,
    content: @Composable ColumnScope.(Dp) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, true, app::back, headerGap, actions = actions)
        dock()
        // 根窗口已扣除键盘。先量出固定栏以下的高度，再交给 Page 滚动提示和草稿操作。
        BoxWithConstraints(Modifier.weight(1f)) {
            // 极矮窗口保留卡片内边距、标题和至少一行正文，允许外层滚动。
            val minimum = 58.dp + with(LocalDensity.current) { 64.sp.toDp() }
            val viewport = (maxHeight - 4.dp).coerceAtLeast(minimum)
            Page(app, title, showHeader = false) { content(viewport) }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DiaryBody(value: TextFieldValue, change: (TextFieldValue) -> Unit) {
    val scroll = rememberScrollState()
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    // 光标不动时键盘也会缩短视口。用同一份正文排版定位光标，避免长文总跳到末尾。
    LaunchedEffect(focused, layout, value.selection, scroll.viewportSize) {
        val result = layout ?: return@LaunchedEffect
        if (!focused || result.layoutInput.text.text != value.text) return@LaunchedEffect
        val offset = value.selection.end
        val caret = result.getCursorRect(offset)
        val line = result.getLineForOffset(offset)
        requester.bringIntoView(caret.copy(right = caret.left + 1f,
            top = result.getLineTop(line), bottom = result.getLineBottom(line)))
    }
    Box(Modifier.fillMaxWidth().heightIn(292.dp, 440.dp).verticalScroll(scroll),
        propagateMinConstraints = true) {
        BasicTextField(value, change, Modifier.fillMaxWidth().bringIntoViewRequester(requester)
            .onFocusChanged { focused = it.isFocused },
            textStyle = TextStyle(color = Ink, fontSize = 17.sp, lineHeight = 27.sp),
            cursorBrush = SolidColor(Accent), onTextLayout = { layout = it },
            decorationBox = { input ->
                Box {
                    if (value.text.isEmpty()) Label("写点什么，支持 Markdown", size = 17, color = Muted)
                    input()
                }
            })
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
private fun InsertPictureButton(open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val depth by animateFloatAsState(
        if (pressed) 1f else 0f,
        if (!LocalMotionEnabled.current) snap() else tween(if (pressed) FitMotion.PressIn else FitMotion.Release, easing = TabEase),
        label = "日记插图按压"
    )
    Box(Modifier.size(32.dp).semantics { contentDescription = "插入图片" }
        .clickable(source, indication = null, role = Role.Button, onClick = open)
        .graphicsLayer {
            shape = CircleShape
            translationY = 1.dp.toPx() * depth
            shadowElevation = (4.dp.toPx() - 3.dp.toPx() * depth)
            ambientShadowColor = Accent.copy(alpha = .32f)
            spotShadowColor = Deep.copy(alpha = .48f)
        }
        .background(lerp(Surface, Wash, depth), CircleShape)
        .border(Dp.Hairline, Accent.copy(alpha = .38f), CircleShape), contentAlignment = Alignment.Center) {
        FitIcon(Glyph.Picture, Accent, Modifier.size(17.dp))
    }
}

@Composable
private fun EditorTools(app:FitApp, d:Draft, canSave: Boolean) {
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
    val compact = compactForm()
    Line {
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            DateLine(d.at, arrows = !compact) { d.at=it; d.changed() }
        }
        if (canSave && !compact) Chip("保存", true) { d.save() }
        InsertPictureButton { open("图片") }
    }
    Line {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            formats.forEach { op ->
                Chip(op) {
                    if(op=="分割线") d.insert(d.positions.track(d.value.selection.min),"---")
                    else d.edit(formatSelection(d.value,op))
                }
            }
            Chip("引用记录") { open("引用记录") }
        }
        if (canSave && compact) Chip("保存", true) { d.save() }
    }
    when(sheet) {
        "图片" -> DiaryPictureSheet(::dismiss, upload = { sheet=""; pick() }, album = { sheet="相册" })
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
