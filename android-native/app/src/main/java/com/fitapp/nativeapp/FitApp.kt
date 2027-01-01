package com.fitapp.nativeapp

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.room.withTransaction
import com.fitapp.nativeapp.update.InstallGuard
import com.fitapp.nativeapp.update.ForegroundReplay
import com.fitapp.nativeapp.update.installedHttps
import com.fitapp.nativeapp.update.UpdateCoordinator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.RequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import javax.crypto.AEADBadTagException
import android.security.keystore.KeyPermanentlyInvalidatedException

class FitApplication:Application() {
    val app by lazy { FitApp(this) }
    // One immutable decision per installed process. Failure is sticky and never means ordinary TLS.
    private val connections by lazy { runCatching { installedHttps(this) } }
    internal fun https() = connections.getOrElse { throw ApiError(-2, "隔离连接配置无效，已停止联网") }
}

data class Destination(val route:String,val id:Long=0,val arg:String="",val instance:Long=0)
internal fun fingerprint(text:String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

private val foodView = Regex("/foods/[0-9]+/view")

internal fun invalidatesSnapshots(method:String,path:String):Boolean =
    method!="GET" && method!="TEXT" && !path.startsWith("/auth/") &&
        !(method=="POST" && foodView.matches(path))

@Stable
class FitApp(val context:Context) {
    private val origin=fingerprint(BuildConfig.API)
    private val vault=SessionVault(context,origin)
    private val database=Room.databaseBuilder(context,LocalData::class.java,"native.db").build()
    private val records=database.records()
    private val transport=Transport(BuildConfig.API, https = { (context.applicationContext as FitApplication).https() })
    private val process=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    internal val installGuard = InstallGuard(context)
    internal var scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        private set
    var userId by mutableLongStateOf(0L)
        private set
    var username by mutableStateOf("")
        private set
    var epoch by mutableIntStateOf(0)
        private set
    var ready by mutableStateOf(false)
        private set
    var locked by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    internal var pullRevision by mutableIntStateOf(-1)
        private set
    private var pullReads: MutableIntState? = null
    var day by mutableStateOf(LocalDate.now())
        private set
    var report by mutableStateOf<String?>(null)
    private var token=""
    internal val updates = UpdateCoordinator(this, process) { token }
    private val owner get()="$origin/$userId"
    private var serial=0L
    val stack=mutableStateListOf(Destination("home"))
    internal val images by lazy { loader() }
    internal val sheetHosts=mutableStateListOf<Any>()
    val uploads=mutableStateListOf<Upload>()
    internal val crops=mutableMapOf<String,Obj>()
    internal var bodyUpdates = BodyRecordUpdates()
        private set
    internal var foodUpdates = FoodUpdates(::get, ::put)
        private set
    internal var trashUpload = AbandonedWorkoutUpload()
        private set
    private val prefs=mutableStateMapOf<String,String>()
    private val writes=Mutex()
    internal var busy by mutableIntStateOf(0)
        private set
    internal var activityRevision by mutableLongStateOf(0)
        private set
    private val cache=mutableMapOf<String,Any?>()
    private val inflight=mutableMapOf<String,Deferred<Any?>>()
    private val cachedRoutes=setOf("/settings","/account","/workouts/month-summary","/workouts/totals","/schedule","/diet/storage","/foods/count","/exercises/count")

    init {
        process.launch(Dispatchers.IO) {
            val start=System.currentTimeMillis()
            val cache=context.cacheDir
            File(cache,"media").walkTopDown().filter {
                it.isFile && it.extension=="part" && it.lastModified()<start
            }.forEach { it.delete() }
            for(name in listOf("camera","sending")) {
                File(cache,name).listFiles()?.filter { it.lastModified()<start }?.forEach { it.deleteRecursively() }
            }
        }
        restore()
        // The receiver can start this process before an Activity exists. One leading edge
        // covers cold start, login, return to foreground and deferred recovery after install.
        process.launch {
            val replay = ForegroundReplay()
            snapshotFlow {
                epoch.takeIf { ready && userId > 0 && updates.foreground && !installGuard.blocked }
            }.collect { session ->
                if (session != null) {
                    this@FitApp.run {
                        replay.resume(session,
                            recover = { recoverTraining(this@FitApp) },
                            flush = { flushWorkouts(this@FitApp) })
                    }
                    updates.check(manual = false)
                }
            }
        }
    }
    fun restore() {
        ready=false
        process.launch {
            try {
                val options=context.options.data.first()
                options.asMap().forEach { (k,v) -> prefs[k.name]=v.toString() }
                val data=withContext(Dispatchers.IO) { vault.read() }
                if (data!=null) begin(data)
                locked=false
            } catch (e:Exception) {
                if(e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || e is org.json.JSONException || e is IllegalArgumentException) {
                    runCatching { vault.resetKey() }
                    toast("本机登录已失效，请重新登录")
                    locked=false
                } else locked=true
            } finally { ready=true }
        }
    }

    private fun begin(data:Obj) {
        val name=data.getString("username")
        val uid=data.getLong("userId")
        val key=data.getString("token")
        require(uid>0 && key.isNotBlank())
        reset()
        username=name; userId=uid; token=key
    }
    fun login(data:Obj) {
        require(data.optLong("userId")>0 && data.str("token").isNotBlank() && data.str("username").isNotEmpty())
        vault.write(data)
        begin(data)
    }
    fun rename(username:String) {
        vault.write(json("token" to token,"userId" to userId,"username" to username))
        this.username=username
    }
    private fun reset() {
        updates.reset()
        epoch++
        pullRevision = -1
        pullReads = null
        scope.cancel()
        scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        clearDiaryMemory()
        bodyUpdates = BodyRecordUpdates()
        foodUpdates = FoodUpdates(::get, ::put)
        trashUpload = AbandonedWorkoutUpload()
        sheetHosts.clear()
        uploads.clear()
        crops.clear()
        cache.clear()
        inflight.clear()
        report=null
        token=""; username=""; userId=0
        stack.clear(); stack.add(Destination("home"))
    }
    fun logout(erase:Boolean=false) {
        val previous=owner
        val folder=mediaDir
        vault.clear()
        reset()
        val keys=prefs.keys.filter { it.startsWith("$previous/") && erase }
        keys.forEach(prefs::remove)
        process.launch {
            writes.withLock {
                if(erase) {
                    records.erase(previous)
                    context.options.edit { p -> keys.forEach { p.remove(stringPreferencesKey(it)) } }
                } else records.expire(previous)
            }
            withContext(Dispatchers.IO) { folder.deleteRecursively() }
        }
    }
    fun tick() {
        val next=LocalDate.now()
        if(day!=next){day=next;refresh()}
    }
    fun refresh() {
        cache.clear(); inflight.clear(); revision++
        val account=owner
        scope.launch { writes.withLock { records.expire(account) } }
    }
    // Only user-initiated refreshes may retain the previous read-only snapshot.
    // Writes and changes of account must never re-use it.
    internal suspend fun refreshFromPull() {
        val reads = mutableIntStateOf(0)
        pullReads = reads
        refresh()
        val version = revision
        pullRevision = version
        try {
            // Give the new composition and dependent loaders time to register.
            withFrameNanos { }
            do {
                withFrameNanos { }
                snapshotFlow { version != revision || reads.intValue == 0 }.first { it }
                withFrameNanos { }
            } while (version == revision && reads.intValue != 0)
        } finally {
            if (pullReads === reads) pullReads = null
        }
    }
    fun pref(key:String,default:String="")=prefs["$owner/$key"] ?: default
    fun setPref(key:String,value:String) {
        if (installGuard.blocked) return
        val name="$owner/$key"
        prefs[name]=value
        process.launch {
            try {
                trackWork { writes.withLock { context.options.edit { it[stringPreferencesKey(name)] = value } } }
            } catch (_: IOException) {
                // Keep the process-local cooldown if the device is full. A background
                // probe must not crash the app or interrupt an editor with a toast.
                if (!key.startsWith("native.updates.")) toast("本机偏好未能保存，请检查可用空间")
            }
        }
    }
    // All business work enters on Main. A change during the suspended storage check
    // invalidates its result, even if the new operation has already finished.
    private suspend fun <T> trackWork(block: suspend () -> T): T {
        if (!BuildConfig.NATIVE_UPDATES_ENABLED) return block()
        check(!installGuard.blocked) { "正在核对安装，暂时无法写入" }
        busy++
        activityRevision++
        return try { block() } finally { busy-- }
    }
    suspend fun store(key:String,data:String?) = trackWork {
        currentCoroutineContext().ensureActive()
        val account=owner
        writes.withLock {
            if(data==null) records.remove(account,key)
            else records.put(LocalRecord(account,key,data))
        }
    }
    suspend fun storeAll(items: Map<String,String?>) = trackWork {
        currentCoroutineContext().ensureActive()
        val account=owner
        writes.withLock {
            database.withTransaction {
                for((name,value) in items) {
                    if(value==null) records.remove(account,name)
                    else records.put(LocalRecord(account,name,value))
                }
            }
        }
    }
    suspend fun load(key:String):String? {
        currentCoroutineContext().ensureActive()
        return records.load(owner,key)
    }
    internal suspend fun pendingLocalWork(): String? {
        val training = readWorkout()
        if (training.active != null || training.pending != null) return "请先结束训练并核对提交结果。"
        if (training.abandoned.isNotEmpty()) return "还有训练等待补传，请在回收站核对。"
        if (loadCounter() != null) return "请先完成「边吃边数」。"
        if (load("trash.restoring") != null || load("trash.received") != null) return "请先在回收站处理训练恢复。"
        if (records.hasPendingMeal(owner)) return "请先在饮食记录中核对上一笔操作。"
        val drafts = records.diaryDrafts(owner)
        if (withContext(Dispatchers.Default) { drafts.any { Obj(it).optBoolean("pending") } })
            return "请先核对日记保存结果。"
        return null
    }
    internal suspend fun storedDiaryPhotoIds():Set<Long> {
        val account=owner
        val issued=epoch
        val snapshots=writes.withLock { records.diaryDrafts(account) }
        val ids=withContext(Dispatchers.Default) { draftPhotoIds(snapshots) }
        if(issued!=epoch || account!=owner) throw CancellationException()
        return ids
    }
    fun toast(message:String) {
        if(message.isNotBlank()) Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
    }
    fun run(block:suspend ()->Unit) {
        val issued=epoch
        scope.launch {
            try { trackWork(block) }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                if(issued==epoch) toast(when(e) {
                    is ApiError, is IllegalArgumentException, is IllegalStateException -> e.message ?: "操作失败"
                    else -> "未能完成，请重试"
                })
            }
        }
    }

    fun tab(route:String) { stack.clear(); stack.add(Destination(route)) }
    fun home() = tab("home")
    fun go(route:String,id:Long=0,arg:String="") {
        if(route in listOf("home","log","stats","profile")) return tab(route)
        if(route=="session" || route=="summary") {
            val index=stack.indexOfFirst { it.route=="session" || it.route=="start" }
            if(index>0) while(stack.size>index) stack.removeAt(stack.lastIndex)
        }
        stack.add(Destination(route,id,arg,++serial))
    }
    fun back() { if(stack.size>1) stack.removeAt(stack.lastIndex) else home() }

    private suspend fun <T> checked(op:String, kind:RequestKind, block:suspend (String)->T):T {
        currentCoroutineContext().ensureActive()
        val issued=epoch
        return try {
            val result=block(token)
            if(epoch!=issued) throw CancellationException()
            result
        } catch (e:IOException) {
            if(epoch!=issued) throw CancellationException()
            currentCoroutineContext().ensureActive()
            val err=kind.failure(e)
            if(err.code==401 && userId!=0L) { logout(); toast("登录已失效，请重新登录") }
            else if(kind==RequestKind.WRITE && err.code==-1 && op.isNotEmpty()) {
                report=diagnosticSummary(op)
                if (BuildConfig.NATIVE_UPDATES_ENABLED) setPref("native.updates.review", "pending")
            }
            throw err
        }
    }
    // Cache-backed reads belong to UI loaders that restart on revision changes.
    // One-shot actions must survive unrelated writes but still respect session cancellation.
    internal suspend fun actionSettings() = request("GET","/settings") as Obj

    suspend fun get(path:String):Any? {
        val reads = pullReads?.takeIf { revision == pullRevision } ?: return read(path)
        reads.intValue++
        return try { read(path) } finally { reads.intValue-- }
    }

    private suspend fun read(path:String):Any? {
        if(path !in cachedRoutes) return request("GET",path)
        val key="cache:${BuildConfig.VERSION_CODE}:$day:$path"
        if (cache.containsKey(key)) return cache[key]
        inflight[key]?.let { return it.await() }
        val version=revision
        val issued=epoch
        val account=owner
        val job=scope.async {
            val item=writes.withLock { records.load(account,key) }
            if(revision!=version || issued!=epoch) throw CancellationException()
            if(item!=null && revision==version) Protocol.decode(200,item)
            else request("GET",path).also { data ->
                if(version==revision && issued==epoch && data!=null) {
                    val snapshot=json("code" to 0,"data" to data).toString()
                    if(snapshot.length<32000) writes.withLock {
                        if(version==revision && issued==epoch) records.put(LocalRecord(account,key,snapshot))
                    }
                }
            }
        }
        inflight[key]=job
        return try {
            val result=job.await()
            if(issued!=epoch || version!=revision) throw CancellationException()
            cache[key]=result
            result
        } finally { if(inflight[key]===job) inflight.remove(key) }
    }
    suspend fun text(path:String)=request("TEXT",path) as String
    suspend fun post(path:String,body:Obj=json()):Any? = request("POST",path,body.asBody())
    suspend fun put(path:String,body:Obj=json()):Any? = request("PUT",path,body.asBody())
    suspend fun delete(path:String):Any? = request("DELETE",path)
    internal suspend fun request(method:String,path:String,body:RequestBody?=null,op:String=if(path.startsWith("/auth/") || path=="/agent/docs") "" else operationId()):Any? {
        val kind = RequestKind.forRequest(method,path)
        val result = if (method == "GET" || method == "TEXT") {
            checked(op,kind) { transport.execute(it,method,path,body,op) }
        } else trackWork { checked(op,kind) { transport.execute(it,method,path,body,op) } }
        if(invalidatesSnapshots(method,path)) {
            if(path.startsWith("/account/avatars") || path.startsWith("/trash")) {
                setPref("avatarVersion",operationId())
            }
            refresh()
        }
        return result
    }

    internal val mediaDir get()=File(context.cacheDir,"media/$origin/$userId")
    private val imageLocks=Array(16){Mutex()}
    internal suspend fun picture(path:String,validateCached:(suspend ()->Unit)?=null):File {
        val name=fingerprint(path)
        val target=File(mediaDir,name)
        val issued=epoch
        return imageLocks[name.first().code%imageLocks.size].withLock {
            if(issued!=epoch) throw CancellationException()
            if(target.isFile && target.length()>0) {
                validateCached?.invoke()
                if(issued!=epoch) throw CancellationException()
                return@withLock target
            }
            target.parentFile!!.mkdirs()
            val temp=File.createTempFile("load",".part",target.parentFile)
            try {
                checked("",RequestKind.PICTURE) { transport.download(it,path,temp) }
                check(temp.renameTo(target)) { "无法保存图片缓存" }
                target
            } finally { temp.delete() }
        }
    }
}
