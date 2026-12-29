package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*
import kotlinx.coroutines.CancellationException

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
private fun AgentLink(text: String, click: () -> Unit) {
    Label(text, Modifier.fitClick(press = PressStyle.Text, role = Role.Button, onClick = click)
        .padding(horizontal = 4.dp, vertical = 4.dp), size = 13, color = Muted, bold = true)
}

internal data class AgentActionDialog(
    val title: String,
    val message: String,
    val confirmText: String,
    val destructive: Boolean
)

internal fun agentActionDialog(action: String): AgentActionDialog = when (action) {
    "生成" -> AgentActionDialog(
        title = "生成令牌？",
        message = "令牌用于让外部工具只读查询训练、饮食和身体数据。仅显示一次，请妥善保管并只提供给可信工具。",
        confirmText = "生成",
        destructive = false
    )
    "重新生成" -> AgentActionDialog(
        title = "重新生成令牌？",
        message = "已有令牌将立即失效，使用它的工具需要换成新令牌。新令牌仅显示一次，请妥善保管。",
        confirmText = "重新生成",
        destructive = true
    )
    "吊销" -> AgentActionDialog(
        title = "吊销令牌？",
        message = "吊销后工具将无法再读取数据。",
        confirmText = "吊销令牌",
        destructive = true
    )
    else -> error("无效的令牌操作")
}

internal fun maskToken(secret: String): String =
    if (secret.isEmpty()) "" else "•".repeat(12)

internal fun copyableToken(secret: String): String? =
    secret.takeIf { it.isNotBlank() }

// created_at has second precision. A GET can describe a different token issued
// in the same second, so a one-time value belongs only to its POST response.
internal class AgentTokenPreview(created: Obj, private val revision: Int) {
    val status = json("exists" to true, "createdAt" to created.str("createdAt"))
    private var value = copyableToken(created.str("token"))

    fun read(currentRevision: Int): String? = value.takeIf { currentRevision == revision }

    fun clear() { value = null }
}

@Composable
internal fun AgentPage(app:FitApp) {
    val clipboard=LocalClipboardManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var action by remember(app.epoch) { mutableStateOf("") }
    var preview by remember(app.epoch) { mutableStateOf<AgentTokenPreview?>(null) }
    var secretVisible by remember(app.epoch) { mutableStateOf(false) }
    var busy by remember(app.epoch) { mutableStateOf(false) }
    fun discardPreview() {
        preview?.clear()
        preview = null
        secretVisible = false
    }
    DisposableEffect(lifecycle, app.epoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) secretVisible = false
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            discardPreview()
        }
    }
    var refresh by remember { mutableIntStateOf(0) }
    val origin=BuildConfig.API.removeSuffix("/api")
    Page(app,"外部 agent") {
        Label("向自己的工具开放训练、饮食和身体数据的只读访问。不能修改数据或读取日记。",size=13,color=Muted)
        @Composable fun statusCard(status: Obj) {
            val exists = status.opt("exists") as? Boolean
            Glass(verticalInset = 12.dp) {
                Line {
                    Label("令牌",Modifier.weight(1f),bold=true)
                    if (!busy && exists != false) AgentLink("刷新") {
                        discardPreview()
                        refresh++
                    }
                }
                if (exists == null) {
                    Label("令牌状态未确认", color = Muted)
                    return@Glass
                }
                Label(when {
                    !exists -> "还没有令牌"
                    status.str("lastUsedAt").isBlank() -> "已生成，尚未使用"
                    else -> "最后使用  "+status.str("lastUsedAt").replace('T',' ').take(16)
                },size=14,bold=true)
                if(exists) Label("生成于 "+status.str("createdAt").replace('T',' ').take(16),size=13,color=Muted)
                Line {
                    CompactAction(if (exists) "重新生成" else "生成令牌", enabled = !busy) {
                        action = if (exists) "重新生成" else "生成"
                    }
                    if(exists && !busy) Chip("吊销") { action="吊销" }
                }
            }
        }
        val issued = preview
        val secret = issued?.read(app.revision)
        if (issued != null && secret != null) {
            statusCard(issued.status)
        } else {
            if (issued != null) SideEffect { if (preview === issued) discardPreview() }
            LoadLife(app, refresh, { app.get("/agent/token") as Obj }, retryLabel = "刷新") { statusCard(it) }
        }
        if (secret != null) Glass(verticalInset = 12.dp) {
            Label("仅本次生成时可查看。刷新或离开后无法再查看，请先妥善保管。", color = Danger)
            if (secretVisible) Label(secret) else Label(maskToken(secret), color = Muted)
            LifeOptions {
                Chip("复制令牌") {
                    val value = preview?.takeIf { it === issued }?.read(app.revision)
                    if (value != null) {
                        // Mark clipboard previews as sensitive, including on builds before API 33.
                        val clip = ClipData.newPlainText("令牌", value)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        val manager = app.context.getSystemService(ClipboardManager::class.java)
                        if (manager == null) app.toast("剪贴板不可用") else {
                            manager.setPrimaryClip(clip)
                            app.toast("已复制")
                        }
                    } else app.toast("暂无可复制的令牌")
                }
                Chip(if (secretVisible) "遮住" else "显示") { secretVisible = !secretVisible }
                Chip("不再显示") { discardPreview() }
            }
        }
        Glass(verticalInset = 12.dp) {
            Line {
                Label("接口基址",Modifier.weight(1f),bold=true)
                AgentLink("复制基址") {
                    if (origin.isNotBlank()) {
                        clipboard.setText(AnnotatedString(origin))
                        app.toast("已复制")
                    }
                }
            }
            SelectionContainer { Label(origin,size=13,color=Muted) }
        }
        Glass(verticalInset = 12.dp) {
            LoadLife(app,"agent-help",{app.text("/agent/docs")}) { doc ->
                Line {
                    Label("接口文档",Modifier.weight(1f),bold=true)
                    AgentLink("复制全文") {
                        if (doc.isNotBlank()) {
                            clipboard.setText(AnnotatedString("接口基址：$origin\n\n$doc"))
                            app.toast("已复制，不含令牌")
                        }
                    }
                }
                LifeMarkdown(app,doc,agentGuide=true)
            }
        }
    }
    if(action.isNotEmpty()) {
        val requested = action
        val dialog = agentActionDialog(requested)
        Confirm(dialog.title, dialog.message, { action = "" },
            confirmText = dialog.confirmText, destructive = dialog.destructive) {
            if (action != requested) return@Confirm
            val generate = requested == "生成" || requested == "重新生成"
            action = ""
            if(!busy) {
                busy = true
                discardPreview()
                app.run {
                    try {
                        if (generate) {
                            val created = app.post("/agent/token") as Obj
                            preview = AgentTokenPreview(created, app.revision)
                        } else { app.delete("/agent/token"); app.toast("已吊销") }
                    } catch(e:ApiError) {
                        if(e.code == -1) app.toast("结果未确认，请刷新令牌状态") else throw e
                    } finally { busy = false; refresh++ }
                }
            }
        }
    }
}

private val releaseDatePattern = Regex("""^(?:>\s*)?(?:发布日期|日期)?[:：]?\s*(\d{4}-\d{2}-\d{2})\s*$""")
private val releaseBulletPattern = Regex("""^(?:[-*]|\d+\.)\s+.+""")

internal data class Release(val number:String,val lines:List<String>) {
    fun body(dev:Boolean):String {
        var hidden=false
        return lines.filter { line ->
            if(line.startsWith("### ")) hidden=line.removePrefix("### ").trim()=="开发细节"
            dev || !hidden
        }.joinToString("\n").trim()
    }

    fun releaseDate(): String {
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val match = releaseDatePattern.matchEntire(trimmed)
            if (match != null) return match.groupValues[1]
            break
        }
        return ""
    }

    fun changeCount(dev: Boolean): Int {
        var inCode = false
        var count = 0
        for (raw in body(dev).lines()) {
            val line = raw.trim()
            if (line.startsWith("```")) {
                inCode = !inCode
                continue
            }
            if (!inCode && releaseBulletPattern.matches(line)) count++
        }
        return count
    }

    fun collapsedMeta(dev: Boolean): String = buildList {
        releaseDate().takeIf { it.isNotEmpty() }?.let(::add)
        val count = changeCount(dev)
        if (count > 0) add("$count 条改动")
    }.joinToString(" · ")
}

internal fun parseNotes(source:String):List<Release> {
    val headers=Regex("""(?m)^## (\d+\.\d+\.\d+)[ \t]*\r?$""").findAll(source).toList()
    return headers.mapIndexed { i, m ->
        val end=headers.getOrNull(i+1)?.range?.first ?: source.length
        Release(m.groupValues[1],source.substring(m.range.last+1,end).trim().lines())
    }
}

private const val SEEN="native.notes.seen"
private const val DEV="native.notes.details"

@Composable
private fun notes(app:FitApp) = remember {
    app.context.assets.open("CHANGELOG.md").bufferedReader().use { parseNotes(it.readText()) }
}

internal suspend fun FitApp.readChangesAdmin():Boolean =
    (request("GET","/account") as Obj).optBoolean("admin")

private enum class Access { LOADING, REGULAR, ADMIN, FAILED }

@Composable
private fun changesAccess(app:FitApp,attempt:Int):Access {
    var access by remember(app.epoch,attempt) { mutableStateOf(Access.LOADING) }
    LaunchedEffect(app.epoch,attempt) {
        access=try {
            if(app.readChangesAdmin()) Access.ADMIN else Access.REGULAR
        } catch(e:CancellationException) {
            throw e
        } catch(_:Exception) {
            Access.FAILED
        }
    }
    return access
}

@Composable
fun AutoChanges(app:FitApp) {
    val all=notes(app)
    val current=BuildConfig.VERSION_NAME.substringBefore('-')
    val last=app.pref(SEEN)
    if(last==current) return
    val start=all.indexOfFirst { it.number==current }
    if(start<0) return
    val end=all.indexOfFirst { it.number==last }
    if(end in 0..start) return
    val unseen=all.subList(start,if(end<0) start+1 else end)
    val close={ app.setPref(SEEN,current) }
    var attempt by remember { mutableIntStateOf(0) }
    val access=changesAccess(app,attempt)
    Sheet("这次更新了什么",{close()}, footer = {
        Line(Modifier.fillMaxWidth().padding(vertical=12.dp)) {
            Chip("查看历史") { close(); app.go("changelog") }
            Action("知道了",Modifier.weight(1f)) { close() }
        }
    }) {
        if(access==Access.FAILED) Chip("账号信息读取失败，重试") { attempt++ }
        unseen.forEach {
            DisplayNum("v${it.number}",size=17)
            LifeMarkdown(app,it.body(access==Access.ADMIN && app.pref(DEV)!="off"))
        }
    }
}

private val historyVersion = BuildConfig.VERSION_NAME.substringBefore('-')

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChangelogHeader(admin: Boolean, dev: Boolean, onBack: () -> Unit, toggle: () -> Unit) {
    Layout(
        modifier = Modifier.fillMaxWidth().padding(start = 9.dp, end = PageGutter, top = 16.dp, bottom = 10.dp),
        content = {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ChevronLeft, "返回", tint = Ink) }
            Label("当前 v$historyVersion", size = 14, color = Muted)
            Label("更新日志", size = 31, bold = true)
            if (admin) Chip("开发细节", dev, onClick = toggle)
        }
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val back = children[0].measure(loose)
        val gap = 8.dp.roundToPx()
        val start = back.width + gap
        val space = loose.copy(maxWidth = (loose.maxWidth - start).coerceAtLeast(0))
        val version = children[1].measure(space)
        val title = children[2].measure(space)
        val action = children.getOrNull(3)?.measure(space)
        val stacked = action != null && maxOf(title.width, version.width) + gap + action.width > space.maxWidth
        val row = maxOf(back.height, title.height, if (stacked) 0 else action?.height ?: 0)
        val height = version.height + row + if (stacked) gap + action!!.height else 0
        layout(loose.maxWidth, height) {
            version.placeRelative(start, 0)
            back.placeRelative(0, version.height + (row - back.height) / 2)
            title.placeRelative(start, version.height + (row - title.height) / 2)
            action?.placeRelative(loose.maxWidth - action.width,
                if (stacked) height - action.height else version.height + (row - action.height) / 2)
        }
    }
}

@Composable
internal fun ChangesPage(app:FitApp) {
    val all=notes(app)
    var attempt by remember { mutableIntStateOf(0) }
    val access=changesAccess(app,attempt)
    val admin=access==Access.ADMIN
    val dev=admin && app.pref(DEV)!="off"
    LaunchedEffect(app.userId) { app.setPref(SEEN,historyVersion) }
    Page(app,"更新日志",showHeader=false,dock={
        ChangelogHeader(admin,dev,app::back) { app.setPref(DEV,if(dev)"off" else "on") }
    }) {
        if(access==Access.FAILED) Chip("账号信息读取失败，重试") { attempt++ }
        all.forEachIndexed { i,release ->
            var show by rememberSaveable(release.number) { mutableStateOf(i==0) }
            val meta = remember(release, dev) { release.collapsedMeta(dev) }
            Glass {
                Line(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .fitClick(role = Role.Button, onClickLabel = if (show) "收起" else "展开") {
                            show = !show
                        }
                        .padding(vertical = 2.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        DisplayNum("v${release.number}", size = 19)
                        if (meta.isNotEmpty()) Label(meta, size = 12, color = Muted)
                    }
                    Label(if(show)"收起" else "展开",size=13,color=Muted)
                }
                if(show) LifeMarkdown(app, release.body(dev), changelog = true)
            }
        }
    }
}
