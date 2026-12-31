package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.runtime.*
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
    // 仅供悬浮窗在页面与弹层间交接，随队列释放。
    internal var panelState: UploadBarState? = null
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
    if (installGuard.blocked) {
        toast("正在核对安装，请稍后再上传")
        onRemove()
        return -1
    }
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

internal val LocalPanelApp=staticCompositionLocalOf<FitApp?> { null }

// Material 3 的普通底部弹层和页面共用 applicationWindowToken。上传 Popup 在其上层，
// 开关弹层时保留原窗口和过渡。只有独立 Dialog 需要在自己的窗口内接管上传控件。
@Composable internal fun DialogUploads() {
    val app=LocalPanelApp.current ?: return
    val owner=remember { Any() }
    DisposableEffect(app,owner) {
        app.sheetHosts.add(owner)
        onDispose { app.sheetHosts.remove(owner) }
    }
    if(app.sheetHosts.lastOrNull()===owner) UploadPanel(app)
}

@Composable fun UploadPanel(app: FitApp) {
    UploadBar(app.uploads, onRetry = { app.retry(it) }, onDiscard = { app.discard(it) })
}
