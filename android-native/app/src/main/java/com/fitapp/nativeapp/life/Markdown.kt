package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*

import android.net.Uri
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

internal data class MdBlock(val kind:String,val body:String,val key:String="")

internal val diaryLineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private val imageLine=Regex("""!\[[^]]*]\((diary|meal)-photo:(\d+)\)\s*""")
private val refLine=Regex("""\[([^]]*)]\(fit-ref:([^\s)]+)\)\s*""")

// Match inline references too, just like DiaryPhotoService. Meal photos have separate IDs.
internal fun diaryPhotoIds(content: String): Set<Long> = imageLine.findAll(content)
    .filter { it.groupValues[1] == "diary" }
    .mapNotNull { it.groupValues[2].toLongOrNull() }
    .toSet()

/** An asynchronous insertion must never turn a complete local attachment into plain text. */
internal fun attachmentBoundary(text:String, at:Int):Int {
    if(at==0 || at==text.length || text[at-1]=='\n' || text[at]=='\n') return at
    val start=text.lastIndexOf('\n',at-1)+1
    if(text[start]!='!' && text[start]!='[') return at
    val end=text.indexOf('\n',at).let { if(it<0) text.length else it }
    val line=text.substring(start,end)
    return if(imageLine.matches(line) || refLine.matches(line)) start else at
}

private val inline=Regex("""`([^`\n]+)`|\*\*([^*\n]+)\*\*|\*([^*\n]+)\*|\[([^]\n]+)]\(((?:https?://|mailto:)[^\s)]+)\)""")
private val heading=Regex("""(#{1,6}) (.*)""")

private val numberedLine = Regex("""^(\d+)\. """)

/** Only recognized local identifiers become media. No HTML execution or external fetching. */
internal fun parseDiary(source:String, rich:Boolean=true):List<MdBlock> = buildList {
    val lines=source.lines()
    var index=0
    var ordered:Int?=null
    val bullet=Regex("""^[-*] """)
    while(index<lines.size) {
        val line=lines[index++]
        val number=numberedLine.find(line)
        if(number==null) ordered=null
        if(line.isBlank()) continue
        val image=if(rich) imageLine.matchEntire(line) else null
        val ref=if(rich) refLine.matchEntire(line) else null
        val header=heading.matchEntire(line)
        when {
            line.startsWith("```") -> {
                val start=index
                while(index<lines.size && !lines[index].startsWith("```")) index++
                add(MdBlock("code",lines.subList(start,index).joinToString("\n")))
                index++
            }
            image!=null && image.groupValues[2].toLongOrNull()!=null ->
                add(MdBlock("photo",if(image.groupValues[1]=="meal") "diet" else "diary",image.groupValues[2]))
            ref!=null -> add(MdBlock("ref",ref.groupValues[1],ref.groupValues[2]))
            header!=null -> add(MdBlock("header",header.groupValues[2],header.groupValues[1].length.toString()))
            line.trimEnd().matches(Regex("""-{3,}|\*{3,}""")) -> add(MdBlock("line",""))
            line.startsWith(">") -> add(MdBlock("quote",line.drop(1).trimStart()))
            number!=null -> {
                val n=ordered ?: number.groupValues[1].toIntOrNull() ?: 1
                add(MdBlock("text","$n. "+line.drop(number.value.length)))
                ordered=n+1
            }
            bullet.containsMatchIn(line) -> add(if (rich) MdBlock("bullet", line.drop(2))
                else MdBlock("text", "• " + line.drop(2)))
            else -> add(MdBlock("text",line))
        }
    }
}

private fun markup(raw:String, agentGuide: Boolean) = buildAnnotatedString {
    var start=0
    inline.findAll(raw).forEach { match ->
        append(raw.substring(start,match.range.first))
        val (code,bold,italics,label,url)=match.groupValues.drop(1)
        when {
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily=FontFamily.Monospace,background=if (agentGuide) Tint else Wash)) { append(code) }
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight=FontWeight.Bold)) { append(bold.replace("`","")) }
            italics.isNotEmpty() -> withStyle(SpanStyle(fontStyle=FontStyle.Italic)) { append(italics) }
            else -> {
                pushStringAnnotation("copy",url)
                withStyle(SpanStyle(color=Accent,textDecoration=TextDecoration.Underline)) { append(label) }
                pop()
            }
        }
        start=match.range.last+1
    }
    append(raw.substring(start))
}

internal fun plainTitle(raw:String):String = parseDiary(raw).joinToString(" ") {
    when(it.kind) {
        "photo" -> "[图片]"
        else -> it.body.replace(inline) { m -> m.groupValues.drop(1).firstOrNull(String::isNotEmpty).orEmpty() }
    }
}.trim().take(120)

internal fun refTitle(row:Obj):String {
    val text=when(row.str("kind")) {
        "workout" -> row.str("title").ifBlank { "训练" }
        "meal" -> mapOf("breakfast" to "早餐","lunch" to "午餐","dinner" to "晚餐","snack" to "加餐")[row.str("meal")] ?: "饮食"
        else -> "全天饮食"
    }
    val day=runCatching { LocalDate.parse(row.str("date")) }.getOrNull()
    return if(day!=null) "$text · ${day.monthValue}月${day.dayOfMonth}日" else text
}

internal fun refDescription(row:Obj):String {
    if(row.str("kind")!="workout") return "${row.optDouble("kcal",0.0).roundToInt()} 大卡 · ${row.optInt("itemCount")} 条"
    val metric=when {
        row.optBoolean("hasStrength",true) -> "${row.str("totalVolume","0")} kg"
        row.optInt("totalFloors")>0 -> "${row.str("totalFloors")} 层"
        else -> "—"
    }
    val time=row.optInt("durationSec")
    return "${time/60} 分 ${time%60} 秒 · $metric"
}

@Composable
internal fun DiaryPhoto(
    app: FitApp, load: suspend () -> File, ready: () -> Unit = {}, missing: () -> Unit = {}, open: () -> Unit
) {
    var retry by remember { mutableIntStateOf(0) }
    // 刷新仍需重新核对原图是否存在。仅保留预览比例，避免加载时整页文字先上移再跳回。
    var ratio by remember(app.epoch) { mutableFloatStateOf(0f) }
    // Coil may measure a cached drawable before delivering onSuccess. Keep the actual
    // layout height as well, so revalidation never falls back to the spinner's height.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var measured by remember(app.epoch, density) { mutableStateOf(0.dp) }
    key(app.epoch, app.revision, retry) {
        var file by remember { mutableStateOf<File?>(null) }
        var failed by remember { mutableStateOf(false) }
        var gone by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try { file = load() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is ApiError && e.code == 404) {
                    gone = true
                    missing()
                } else failed = true
            }
        }
        val photoClick = if (file != null && !failed && !gone) {
            Modifier.fitClick(PressStyle.Card, role = Role.Button, onClick = open)
        } else Modifier
        BoxWithConstraints(Modifier.fillMaxWidth().then(photoClick).clip(RoundedCornerShape(10.dp)).background(Tint),
            contentAlignment = Alignment.Center) {
            val preview = if (ratio > 0f) Modifier.height((maxWidth / ratio).coerceIn(48.dp, 1200.dp)) else Modifier
            when {
                gone -> DeletedDiaryPhoto()
                failed -> Chip("重试", modifier = Modifier.padding(12.dp)) { retry++ }
                file == null -> Box(
                    if (measured > 0.dp) Modifier.height(measured) else preview,
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(Modifier.padding(18.dp).size(18.dp), strokeWidth = 2.dp)
                }
                else -> AsyncImage(model = file, imageLoader = app.images, contentDescription = "照片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                        // 长截图和全景图保留完整内容，限制预览高度并为点按留出空间。
                        .then(if (ratio > 0f) preview else Modifier.heightIn(min = 64.dp, max = 1200.dp))
                        .onSizeChanged { measured = with(density) { it.height.toDp() } },
                    onSuccess = { state ->
                        ready()
                        val image = state.result.drawable
                        if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
                            ratio = image.intrinsicWidth.toFloat() / image.intrinsicHeight
                        }
                    },
                    onError = { failed = true })
            }
        }
    }
}

@Composable
private fun DeletedDiaryPhoto() {
    Label("图片已删除", Modifier.fillMaxWidth().padding(16.dp), color = Muted, size = 14)
}

internal data class DiaryViewer(val positions: List<Int>, val index: Int) {
    fun move(delta: Int) = positions.getOrNull(index + delta) ?: positions[index]
}

// A repeated image is still a separate reading position. Load completion order is arbitrary.
internal fun diaryViewer(ready: Map<Int, AlbumRow>, clicked: Int): DiaryViewer? {
    val positions = ready.keys.sorted()
    val index = positions.indexOf(clicked)
    return if (index < 0) null else DiaryViewer(positions, index)
}

internal class DiaryPhotoSession(
    val ready: MutableMap<Int, AlbumRow>, position: MutableState<Int?>
) {
    var viewer by position
    val removed = mutableStateMapOf<String, Boolean>()

    fun deleted(path: String) {
        removed[path] = true
        if (viewer?.let { ready[it]?.path } == path) viewer = null
        ready.filterValues { it.path == path }.keys.forEach { ready.remove(it) }
    }
}

@Composable
internal fun rememberDiaryPhotos(doc: List<MdBlock>, epoch: Int, revision: Int): DiaryPhotoSession {
    // Refresh cached originals on every revision. A background upload must not reset the
    // current image or its zoom. Only a different document, account or confirmed loss closes it.
    val ready = remember(doc, epoch) { mutableStateMapOf<Int, AlbumRow>() }
    val viewer = remember(doc, epoch) { mutableStateOf<Int?>(null) }
    return remember(doc, epoch, revision) { DiaryPhotoSession(ready, viewer) }
}

@Composable
internal fun LifeMarkdown(
    app: FitApp, source: String, diary: Boolean = false, agentGuide: Boolean = false, changelog: Boolean = false
) {
    val doc=remember(source,diary) { parseDiary(source,diary) }
    val clipboard=LocalClipboardManager.current
    val session = rememberDiaryPhotos(doc, app.epoch, app.revision)
    session.viewer?.let { position ->
        val deck = diaryViewer(session.ready, position) ?: return@let
        val photo = session.ready[position] ?: return@let
        Dialog(onDismissRequest = { session.viewer = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            DialogUploads()
            key(position, photo.path) {
                AlbumViewer(app, photo, deck.index, deck.positions.size,
                    { session.viewer = deck.move(it) }, { session.viewer = null }) {
                    session.deleted(photo.path)
                }
            }
        }
    }
    var refs by remember(doc) { mutableStateOf(emptyMap<String,Obj>()) }
    var error by remember(doc) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(doc,app.revision,attempt) {
        val keys=doc.filter { it.kind=="ref" }.map { it.key }.distinct()
        error=false
        try {
            refs=keys.chunked(15).flatMap { batch ->
                (app.get("/diary/refs?keys="+Uri.encode(batch.joinToString(","))) as Arr).objects()
            }.associateBy { it.str("key") }
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { error=true }
    }
    if(error) Chip("引用加载失败，点此重试") { attempt++ }
    for ((index, block) in doc.withIndex()) {
        if (diary && (index > 0 || error)) {
            val sameList = block.kind == "bullet" && doc.getOrNull(index - 1)?.kind == "bullet"
            Spacer(Modifier.height(if (sameList) 4.dp else 13.dp))
        }
        when(block.kind) {
            "line" -> HorizontalDivider(color=LineColor)
            "code" -> SelectionContainer {
                val frame = if (agentGuide) Modifier.background(Tint, FormRound) else Modifier.background(Wash)
                Text(block.body, Modifier.fillMaxWidth().then(frame).padding(10.dp), color = Ink,
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
            "photo" -> key(index, doc, app.epoch) {
                val id = block.key.toLong()
                if (id <= 0) DeletedDiaryPhoto()
                else {
                    val row = remember { AlbumRow(block.body, id) }
                    if (session.removed[row.path] == true) DeletedDiaryPhoto()
                    else DiaryPhoto(app, load = {
                        // A cached original may outlive its server record. Only a confirmed 404 means deleted.
                        app.picture(row.path) { app.get("${row.path}/details") }
                    }, ready = {
                        if (session.removed[row.path] != true) session.ready[index] = row
                    }, missing = { session.deleted(row.path) }) {
                        session.viewer = index
                    }
                }
            }
            "ref" -> {
                val item=refs[block.key]
                when {
                    item==null -> Label(block.body,color=Muted)
                    !item.optBoolean("exists") -> Label("${block.body} · 记录已删除",color=Muted)
                    else -> Column(Modifier.fillMaxWidth().fitClick(PressStyle.Card) {
                        if(item.str("kind")=="workout") app.go("detail",item.optLong("workoutId"))
                        else app.go("diet",arg=item.str("date"))
                    }.background(Wash).padding(12.dp)) {
                        Label(refTitle(item),bold=true)
                        Label(refDescription(item),size=13,color=Muted)
                    }
                }
            }
            else -> {
                val listed = changelog && block.kind == "text" && !numberedLine.containsMatchIn(block.body)
                val marked = remember(block.body, agentGuide, listed) {
                    markup(if (listed) block.body.removePrefix("• ") else block.body, agentGuide)
                }
                val head=block.kind=="header"
                val quote=block.kind=="quote"
                val size = when {
                    agentGuide && head -> (20 - block.key.toInt() * 2).coerceAtLeast(14)
                    agentGuide -> 13
                    diary -> if (head && block.key == "1") 21 else 17
                    head -> (26 - block.key.toInt() * 2).coerceAtLeast(16)
                    else -> 16
                }
                val lineHeight = if (diary) size * (if (head) 1.35f else 1.7f) else size + 8f
                val style=TextStyle(color=if(quote) Muted else Ink,fontSize=size.sp,lineHeight=lineHeight.sp,
                    lineHeightStyle = if (diary) diaryLineHeightStyle else null,
                    fontWeight = when {
                        diary && head -> FontWeight.Black
                        head -> FontWeight.Bold
                        else -> FontWeight.Normal
                    })
                val mod=if(quote) Modifier.fillMaxWidth().background(Wash).padding(10.dp) else Modifier.fillMaxWidth()
                val body: @Composable () -> Unit = {
                    if(marked.getStringAnnotations("copy",0,marked.length).isEmpty()) Text(marked,mod,style=style)
                    else ClickableText(marked,mod,style=style) { pos ->
                        marked.getStringAnnotations("copy",pos,pos).firstOrNull()?.let {
                            clipboard.setText(AnnotatedString(it.item))
                            app.toast("链接已复制")
                        }
                    }
                }
                if (block.kind == "bullet" || listed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = style.copy(color = if (listed) Carb else Muted))
                    body()
                } else body()
            }
        }
    }
}
