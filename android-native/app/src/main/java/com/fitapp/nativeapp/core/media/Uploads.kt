package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicLong

private val sequence=AtomicLong()
class Upload internal constructor(
    val path:String,val uri:Uri,val label:String,val fields:Map<String,String>,
    val group:String,val ai:Boolean,val operation:String,
    val onRemove:()->Unit,val onResult:(Any?)->Unit
) {
    val id=sequence.incrementAndGet()
    var job:Job?=null
    var state by mutableStateOf("等待")
    var percent by mutableIntStateOf(0)
    var failure by mutableStateOf("")
    var uncertain by mutableStateOf(false)
    val success get()=state=="完成"
    val scanning get()=state=="识别中" && failure.isEmpty()
}

fun FitApp.queued(group:String)=uploads.any { it.group==group && !it.success }

private fun FitApp.discard(task:Upload) {
    if(uploads.remove(task)) {
        task.job?.cancel()
        if(!task.success) task.onRemove()
        if(uploads.all { it.success }) uploads.clear()
    }
}

fun FitApp.cancelUploads(group:String) {
    uploads.filter { it.group==group && !it.success }.forEach { discard(it) }
}

fun FitApp.upload(path:String,uri:Uri,label:String,fields:Map<String,String> = emptyMap(),
                  group:String="",ai:Boolean=false,onRemove:()->Unit={},onResult:(Any?)->Unit):Long {
    if((group=="avatar" || group.startsWith("cover-")) && queued(group)) {
        toast("请先完成或移除上一张图片")
        onRemove()
        return -1
    }
    val crop=if(group=="avatar" || group.startsWith("cover-")) crops.remove(uri.toString()) else null
    val params=fields.toMutableMap()
    crop?.let { for(k in listOf("x","y","size")) params[k]=it.getInt(k).toString() }
    if(uploads.all { it.success }) uploads.clear()
    val batch=uploads.lastOrNull { it.group==group && group.isNotEmpty() && !ai && it.state=="等待" }
    val task=Upload(path,uri,label,params,group,ai,batch?.operation ?: operationId(),onRemove,onResult)
    uploads.add(task)
    scope.launch { yield(); drain() }
    return task.id
}

private fun FitApp.drain() {
    while(uploads.count { it.job!=null }<2) {
        val item=uploads.firstOrNull { it.state=="等待" } ?: return
        item.state="准备中"
        val owner=epoch
        val session=scope
        val job=session.launch(start=CoroutineStart.LAZY) {
            val dir=File(context.cacheDir,"sending/"+java.util.UUID.randomUUID())
            try {
                val album=item.path.startsWith("/diet/photos") || item.path=="/diary/photos"
                val settings=if(album) actionSettings() else null
                val body=withContext(Dispatchers.IO) {
                    check(dir.mkdirs()) { "请检查存储空间" }
                    prepare(context,item,settings,dir) { n ->
                        session.launch {
                            if(item.job?.isActive==true && item.failure.isEmpty() && !item.success) {
                                item.percent=minOf(n,99)
                                if(n==100) item.state=if(item.ai)"识别中" else "保存中"
                            }
                        }
                    }
                }
                item.state="上传中"
                val data=request("POST",item.path,body,item.operation)
                if(owner!=epoch || item !in uploads) return@launch
                item.state="完成"
                item.percent=100
                try { item.onResult(data) } catch(_:Exception) { toast("上传已成功，请核对目标记录") }
            } catch(e:CancellationException) {
                if(owner==epoch && item in uploads) item.failure="任务已中断，请核对后重试"
                throw e
            }
            catch(e:Exception) {
                item.uncertain=e is ApiError && e.code==-1
                item.failure=when(e) {
                    is ApiError,is IllegalArgumentException,is IllegalStateException -> e.message.orEmpty().ifEmpty { "操作失败" }
                    else -> "请检查选图权限、可用空间和网络"
                }
            } finally {
                withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
                item.job=null
                if(owner==epoch) {
                    drain()
                    if(uploads.all { it.success }) {
                        delay(1100)
                        if(uploads.all { it.success } && item in uploads) uploads.clear()
                    }
                }
            }
        }
        item.job=job
        job.start()
    }
}

private fun FitApp.retry(task:Upload) {
    if(task.job!=null || !uploads.remove(task)) return
    task.failure=""
    task.uncertain=false
    task.percent=0
    task.state="等待"
    uploads.add(task)
    drain()
}

@Composable private fun Meter(scan:Boolean,value:Int) {
    if(scan && !android.animation.ValueAnimator.areAnimatorsEnabled()) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(Teal,CircleShape))
    } else if(scan) LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=Teal,trackColor=Water.copy(.24f))
    else LinearProgressIndicator(progress={value/100f},modifier=Modifier.fillMaxWidth(),
        color=if(value==100)Teal else Accent,trackColor=Tint)
}

internal val LocalPanelApp=staticCompositionLocalOf<FitApp?> { null }
private object PanelPosition:PopupPositionProvider {
    override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,
                                   popupContentSize:IntSize)=IntOffset((windowSize.width-popupContentSize.width)/2,0)
}

// A modal sheet has its own Android window. Only its topmost host presents the queue.
@Composable internal fun SheetUploads() {
    val app=LocalPanelApp.current ?: return
    val owner=remember { Any() }
    DisposableEffect(app,owner) {
        app.sheetHosts.add(owner)
        onDispose { app.sheetHosts.remove(owner) }
    }
    if(app.sheetHosts.lastOrNull()===owner) UploadPanel(app)
}

private fun Upload.detail():String = when {
    failure.isEmpty() -> if(scanning) state else "$state $percent%"
    uncertain -> "结果未确认"
    state=="识别中" -> "识别失败"
    state=="保存中" -> "保存失败"
    else -> "上传失败"
}

@Composable fun UploadPanel(app:FitApp) {
    val tasks=app.uploads
    if(tasks.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Upload?>(null) }
    val scanning=tasks.any { it.scanning }
    val failed=tasks.count { it.failure.isNotEmpty() }
    val done=tasks.all { it.success }
    val percent=tasks.sumOf { it.percent }/tasks.size
    val title=when {
        done -> "✓ 全部完成"
        scanning -> "正在识别"
        failed>0 -> "$failed 项待处理"
        else -> "上传 ${tasks.count { it.success }}/${tasks.size} · $percent%"
    }
    Popup(popupPositionProvider=PanelPosition,onDismissRequest={open=false},
        properties=PopupProperties(focusable=open,dismissOnClickOutside=true)) {
        Column(Modifier.statusBarsPadding().padding(top=52.dp).width(if(open) 316.dp else 152.dp)
            .shadow(9.dp,FitRound).background(Surface,FitRound).padding(horizontal=16.dp,vertical=10.dp),
            Arrangement.spacedBy(6.dp)) {
            Label(title,Modifier.fillMaxWidth().fitClick(press = PressStyle.Text) { open=!open }.padding(vertical=3.dp),14,
                if(done || scanning) Teal else if(failed>0) Danger else Ink,true)
            if(failed==0 || tasks.any { !it.success && it.failure.isEmpty() }) Meter(scanning,percent)
            if(open) Column(Modifier.heightIn(max=330.dp).verticalScroll(rememberScrollState())) {
                tasks.forEach { t ->
                    Line {
                        Label(t.label+" · "+t.detail(),Modifier.weight(1f),13)
                        if(t.failure.isNotEmpty()) TextButton(onClick={
                            if(t.uncertain || t.ai) confirm=t else app.retry(t)
                        }) { Text("重试") }
                        if(!t.success && (t.failure.isNotEmpty() || t.state!="保存中"))
                            IconButton(onClick={app.discard(t)}) { Icon(Icons.Rounded.Close,"移除任务",tint=Muted) }
                    }
                    if(t.failure.isNotEmpty()) Label(t.failure,size=12,color=Danger)
                    else Meter(t.scanning,t.percent)
                }
                Label("取消仅停止本机任务，服务端可能已处理。",Modifier.padding(top=12.dp),12,Muted)
            }
        }
    }
    confirm?.let { task ->
        Confirm("重新上传？","请先核对结果。重复识别可能再次消耗额度，重复上传会新增照片。",{confirm=null}) {
            confirm=null
            app.retry(task)
        }
    }
}
