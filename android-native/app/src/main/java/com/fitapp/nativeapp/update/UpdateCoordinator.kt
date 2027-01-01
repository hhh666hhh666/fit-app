package com.fitapp.nativeapp.update

import android.app.Activity
import android.os.SystemClock
import androidx.compose.runtime.*
import com.fitapp.nativeapp.BuildConfig
import com.fitapp.nativeapp.FitApp
import com.fitapp.nativeapp.fingerprint
import com.fitapp.nativeapp.unsafeDraft
import kotlinx.coroutines.*
import java.io.File

internal sealed interface UpdateScreen {
    data object Checking : UpdateScreen
    data class Result(val text: String, val retry: Boolean = true) : UpdateScreen
    data class Offer(val target: UpdateManifest) : UpdateScreen
    data class Download(val target: UpdateManifest, val bytes: Long = 0) : UpdateScreen
    data object Verifying : UpdateScreen
    data class Ready(val target: UpdateManifest, val permission: Boolean = false) : UpdateScreen
    data object Preparing : UpdateScreen
    data object Installing : UpdateScreen
}

/** One foreground flow per application. Only download notifications originate off Main. */
internal class UpdateCoordinator(
    private val app: FitApp,
    private val process: CoroutineScope,
    private val token: () -> String
) {
    private val guard get() = app.installGuard
    private val client by lazy { UpdateClient(app.context, guard) }
    private var cleanup = if (BuildConfig.NATIVE_UPDATES_ENABLED) process.async {
        runCatching { client.cleanup() }
    } else null

    private suspend fun prepare() {
        val startup = cleanup ?: return
        val waitingForRepair = BuildConfig.UPDATE_REPAIR_ROLE == "B" && !startup.isCompleted
        val result = startup.await()
        if (waitingForRepair) result.getOrThrow()
        if (result.isFailure) client.cleanup()
        cleanup = null
    }
    private val checks = UpdateChecks({ app.pref(it) }, app::setPref, BuildConfig.UPDATE_TRUST_EPOCH)
    private var generation = 0L
    private var foregroundVisit = 0L
    private var activity by mutableStateOf<Activity?>(null)
    val foreground get() = activity != null
    fun owns(host: Activity) = activity === host
    private var task: Job? = null
    private var expiry: Job? = null
    private var background: Job? = null
    private var archive: File? = null
    private var archiveDeadline = 0L
    private var returningFromSettings = false
    var screen by mutableStateOf<UpdateScreen?>(null)
        private set
    var pending by mutableStateOf<UpdateManifest?>(null)
        private set
    var dialogs by mutableIntStateOf(0)
    var dirtySettings by mutableIntStateOf(0)

    fun resume(host: Activity) {
        // Multi-window may resume another host before its predecessor pauses.
        if (activity != null && activity !== host) guard.pause()
        activity = host
        background?.cancel()
        foregroundVisit++
        guard.resume(host)
        // Coroutine delays can pause in deep sleep. Recheck the elapsed lifetime
        // before showing a retained file or returning from system settings.
        if (archive != null && screen !is UpdateScreen.Installing &&
            SystemClock.elapsedRealtime() >= archiveDeadline) {
            expired()
            return
        }
        if (returningFromSettings) {
            returningFromSettings = false
            val ready = screen as? UpdateScreen.Ready ?: return
            screen = UpdateScreen.Verifying
            launch {
                client.recheck(token(), ready.target)
                if (guard.canInstall()) screen = ready.copy(permission = false)
                else fail("未获安装来源许可。可以继续使用当前版本，稍后再试。")
            }
        }
    }

    fun pause(host: Activity) {
        if (activity !== host) return
        guard.pause()
        activity = null
        // Rotation and brief interruptions retain the same download. No service or background polling.
        if (screen is UpdateScreen.Download || screen is UpdateScreen.Verifying) {
            background = process.launch {
                delay(30_000)
                if (!foreground && (screen is UpdateScreen.Download || screen is UpdateScreen.Verifying)) {
                    reset()
                    screen = UpdateScreen.Result("下载已中断，请在前台重新检查。")
                }
            }
        }
    }

    fun reset() {
        // Revoke the installation through the same decision as the IO commit
        // before invalidating this visit or cancelling the account scope.
        val installing = screen is UpdateScreen.Installing
        if (installing) guard.cancel()
        generation++
        checks.cancel()
        background?.cancel()
        if (!installing) task?.cancel()
        pending = null
        screen = null
        returningFromSettings = false
        discard()
    }

    private fun discard() {
        expiry?.cancel()
        val file = archive ?: return
        archive = null
        process.launch(Dispatchers.IO) { file.delete() }
    }

    private fun fail(message: String) {
        discard()
        screen = UpdateScreen.Result(message)
    }

    private fun expired() {
        reset()
        screen = UpdateScreen.Result("本次下载已过期，请重新检查。")
    }

    private fun Exception.feedback() = when (this) {
        is UpdateException -> message
        is SecurityException -> "系统限制了安装，请核对来源许可和设备策略。"
        else -> "无法完成更新，请检查网络和可用空间后重试。"
    }

    private fun launch(block: suspend CoroutineScope.(Long) -> Unit) {
        val request = ++generation
        task = app.scope.launch {
            try {
                block(request)
            } catch (e: CancellationException) {
                if (generation == request) fail("已取消本次更新。")
                throw e
            } catch (e: Exception) {
                if (generation == request) fail(guard.message ?: e.feedback())
            }
        }
    }

    fun check(manual: Boolean) {
        if (!BuildConfig.NATIVE_UPDATES_ENABLED || !app.ready || app.userId == 0L ||
            !foreground || guard.blocked || (screen != null && screen !is UpdateScreen.Result)) return
        if (!manual && screen != null) return
        if (manual) {
            guard.clearMessage()
            screen = UpdateScreen.Checking
        }
        // A user can make a pending automatic check visible, without issuing another request.
        val request = checks.begin(app.epoch, manual, System.currentTimeMillis()) ?: return
        pending = null
        launch {
            val target = try {
                prepare()
                if (!foreground && !request.manual) {
                    checks.cancel()
                    return@launch
                }
                client.check(token())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (checks.finish(request, app.epoch, false, System.currentTimeMillis()) && request.manual) {
                    fail(e.feedback())
                }
                return@launch
            }
            if (!checks.finish(request, app.epoch, true, System.currentTimeMillis())) return@launch
            when {
                target == null -> if (request.manual) screen = UpdateScreen.Result("暂无可用版本", retry = false)
                target.versionCode == BuildConfig.VERSION_CODE.toLong() ->
                    if (request.manual) screen = UpdateScreen.Result("已是最新版本", retry = false)
                request.manual -> offer(target)
                checks.unseen(target.versionCode) -> pending = target
            }
        }
    }

    private fun offer(target: UpdateManifest) {
        pending = null
        checks.shown(target.versionCode)
        screen = UpdateScreen.Offer(target)
    }

    private fun obstacle(): String? = when {
        !foreground || app.userId == 0L -> "请在前台登录后重试。"
        app.stack.lastOrNull()?.route !in listOf("home", "settings") ||
            app.stack.dropLast(1).any { it.route !in listOf("home", "profile") } ->
            "请先处理当前页面，再到设置中重试。"
        dirtySettings > 0 -> "设置有未保存的改动，请先保存。"
        app.report != null || app.pref("native.updates.review").isNotEmpty() ->
            "请先刷新并核对上次操作结果，再到设置中确认。"
        dialogs > 0 || app.sheetHosts.isNotEmpty() -> "请先处理已打开的弹窗。"
        app.uploads.any { !it.success } -> "请先处理上传任务，包括失败的任务。"
        app.unsafeDraft() -> "请先核对日记草稿是否已保存。"
        app.busy != 0 -> "正在处理其他操作，请稍后再试。"
        else -> null
    }

    val mayPrompt get() = pending != null && screen == null && !guard.blocked &&
        app.stack.singleOrNull()?.route == "home" && obstacle() == null

    suspend fun promptWhenSafe() {
        val target = pending ?: return
        val revision = app.activityRevision
        val risk = try {
            app.pendingLocalWork()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (risk != null || !mayPrompt || revision != app.activityRevision || pending !== target) return
        if (target.expiresAt <= System.currentTimeMillis() / 1000) pending = null else offer(target)
    }

    fun download() {
        val target = (screen as? UpdateScreen.Offer)?.target ?: return
        if (!foreground) return
        screen = UpdateScreen.Download(target)
        launch { request ->
            prepare()
            val file = client.download(token(), target, verifying = {
                launch(Dispatchers.Main.immediate) {
                    if (request == generation && screen is UpdateScreen.Download) screen = UpdateScreen.Verifying
                }
            }) { bytes ->
                launch(Dispatchers.Main.immediate) {
                    if (request == generation && screen is UpdateScreen.Download) {
                        screen = UpdateScreen.Download(target, bytes)
                    }
                }
            }
            if (generation != request) {
                process.launch(Dispatchers.IO) { file.delete() }
                return@launch
            }
            archive = file
            screen = UpdateScreen.Ready(target)
            val lifetime = minOf(DAY_MS, target.expiresAt * 1000 - System.currentTimeMillis())
            archiveDeadline = SystemClock.elapsedRealtime() + lifetime
            expiry = app.scope.launch {
                delay(lifetime)
                if (archive === file && screen !is UpdateScreen.Installing) expired()
            }
        }
    }

    fun permissionSettings(host: Activity) {
        if (activity !== host || (screen as? UpdateScreen.Ready)?.permission != true || returningFromSettings) return
        try {
            returningFromSettings = true
            host.startActivity(guard.settings())
        } catch (_: Exception) {
            returningFromSettings = false
            fail("系统限制了安装来源设置。可继续使用当前版本。")
        }
    }

    fun install() {
        val ready = screen as? UpdateScreen.Ready ?: return
        val file = archive ?: return
        if (!foreground || ready.permission) return
        if (SystemClock.elapsedRealtime() >= archiveDeadline) return expired()
        if (guard.pending || guard.blocked) {
            guard.recheck()
            fail("上一次安装尚未核对完毕，请稍后重试。")
            return
        }
        val target = ready.target
        val visit = foregroundVisit
        val session = app.epoch
        val user = app.userId
        val revision = app.activityRevision
        screen = UpdateScreen.Preparing
        launch { request ->
            fun safe() = generation == request && foregroundVisit == visit && app.epoch == session &&
                app.userId == user && app.activityRevision == revision && obstacle() == null &&
                target.expiresAt > System.currentTimeMillis() / 1000
            val reason = obstacle() ?: app.pendingLocalWork()
            if (reason != null || !safe()) {
                fail(reason ?: "状态已变化，请在前台重新检查。")
                return@launch
            }
            if (!guard.canInstall()) {
                screen = ready.copy(permission = true)
                return@launch
            }
            // Main remains uninterrupted between the last business check and InstallGuard's
            // synchronous write lock. The copied archive is checked online again before commit.
            screen = UpdateScreen.Installing
            guard.install(file, target, BuildConfig.API, fingerprint("${BuildConfig.API}/$user/$session"),
                safe = ::safe, revalidate = { staged -> client.recheck(token(), target, staged) })
            if (request == generation) discard()
        }
    }

    fun installedOrStopped() {
        if (!guard.blocked && screen is UpdateScreen.Installing) {
            discard()
            val title = guard.message
            screen = title?.let { UpdateScreen.Result(it) }
        }
    }
}
