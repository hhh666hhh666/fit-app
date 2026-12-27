package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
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

@Composable
private fun AgentLink(text: String, click: () -> Unit) {
    Label(text, Modifier.clickable(role = Role.Button, onClick = click)
        .padding(horizontal = 4.dp, vertical = 4.dp), size = 13, color = Muted, bold = true)
}

@Composable
internal fun AgentPage(app:FitApp) {
    val clipboard=LocalClipboardManager.current
    var action by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val origin=BuildConfig.API.removeSuffix("/api")
    Page(app,"外部 agent") {
        Label("向自己的工具开放训练、饮食和身体数据的只读访问。不能修改数据或读取日记。",size=13,color=Muted)
        LoadLife(app,refresh,{ app.get("/agent/token") as Obj }) { status ->
            val exists=status.optBoolean("exists")
            Glass(verticalInset = 12.dp) {
                Line {
                    Label("令牌",Modifier.weight(1f),bold=true)
                    if(!busy) AgentLink("刷新") { refresh++ }
                }
                Label(when {
                    !exists -> "还没有令牌"
                    status.str("lastUsedAt").isBlank() -> "已生成，尚未使用"
                    else -> "最后使用  "+status.str("lastUsedAt").replace('T',' ').take(16)
                },size=14,bold=true)
                if(exists) Label("生成于 "+status.str("createdAt").replace('T',' ').take(16),size=13,color=Muted)
                Line {
                    Box(Modifier.clip(CircleShape).background(Ember)
                        .clickable(enabled = !busy, role = Role.Button) { action = "生成" }
                        .padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Label(if (exists) "重新生成" else "生成令牌", color = Surface, size = 13, bold = true)
                    }
                    if(exists && !busy) Chip("吊销") { action="吊销" }
                }
            }
        }
        if(secret.isNotEmpty()) Glass(verticalInset = 12.dp) {
            Label("只显示这一次，离开本页后无法再查看。仅向可信工具提供。",color=Danger)
            SelectionContainer { Label(secret) }
            Line {
                Chip("复制令牌") { clipboard.setText(AnnotatedString(secret)); app.toast("已复制") }
                Chip("隐藏") { secret="" }
            }
        }
        Glass(verticalInset = 12.dp) {
            Line {
                Label("接口基址",Modifier.weight(1f),bold=true)
                AgentLink("复制基址") { clipboard.setText(AnnotatedString(origin)); app.toast("已复制") }
            }
            SelectionContainer { Label(origin,size=13,color=Muted) }
        }
        Glass(verticalInset = 12.dp) {
            LoadLife(app,"agent-help",{app.text("/agent/docs")}) { doc ->
                Line {
                    Label("接口文档",Modifier.weight(1f),bold=true)
                    AgentLink("复制全文") {
                        clipboard.setText(AnnotatedString("接口基址：$origin\n\n$doc"))
                        app.toast("已复制，不含令牌")
                    }
                }
                LifeMarkdown(app,doc,agentGuide=true)
            }
        }
    }
    if(action.isNotEmpty()) Confirm("${action}令牌？",
        if(action=="生成") "已有令牌将立即失效，使用它的工具需要换成新令牌。" else "吊销后工具将无法再读取数据。",
        {action=""}, confirmText = if (action == "吊销") "吊销令牌" else "生成", destructive = action == "吊销") {
        val generate=action=="生成"
        action=""
        if(!busy) {
            busy=true
            secret=""
            app.run {
                try {
                    if(generate) secret=(app.post("/agent/token") as Obj).getString("token")
                    else { app.delete("/agent/token"); app.toast("已吊销") }
                } catch(e:ApiError) {
                    if(e.code == -1) app.toast("结果未确认，请刷新令牌状态") else throw e
                } finally { busy=false; refresh++ }
            }
        }
    }
}

internal data class Release(val number:String,val lines:List<String>) {
    fun body(dev:Boolean):String {
        var hidden=false
        return lines.filter { line ->
            if(line.startsWith("### ")) hidden=line.removePrefix("### ").trim()=="开发细节"
            dev || !hidden
        }.joinToString("\n").trim()
    }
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
    Row(Modifier.fillMaxWidth().padding(start = 9.dp, end = PageGutter, top = 16.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Rounded.ChevronLeft, "返回", tint = Ink) }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.padding(end = 8.dp)) {
                Label("当前 v$historyVersion", size = 14, color = Muted)
                Label("更新日志", size = 31, bold = true)
            }
            if (admin) Chip("开发细节", dev, Modifier.align(Alignment.CenterVertically), onClick = toggle)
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
            Glass(onClick={show=!show}) {
                Line {
                    DisplayNum("v${release.number}",Modifier.weight(1f),size=19)
                    Label(if(show)"收起" else "展开",size=13,color=Muted)
                }
                if(show) LifeMarkdown(app,release.body(dev))
            }
        }
    }
}
