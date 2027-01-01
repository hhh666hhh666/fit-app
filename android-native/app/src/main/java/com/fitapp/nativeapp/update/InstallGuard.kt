package com.fitapp.nativeapp.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fitapp.nativeapp.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/** One per FitApplication. The main thread owns UI state and revocation. The mutex
 * serializes the durable transitions, including across suspensions on IO. */
internal class InstallGuard(private val context: Context) {
    private val enabled = BuildConfig.NATIVE_UPDATES_ENABLED
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serial = Mutex()
    private val journal by lazy { InstallJournal(context.noBackupFilesDir) }
    private val installer = AndroidInstaller(context)
    private val recovery = InstallRecovery()
    private var record: InstallRecord? = null
    private var foreground: Activity? = null
    private var submission = InstallSubmission()
    private var inProcess: String? = null
    private var terminalFailure = false
    private var query: Deferred<*>? = null
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var deadline = 0L
    private var timer: Job? = null

    var blocked by mutableStateOf(enabled)
        private set
    var pending by mutableStateOf(enabled)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    init {
        if (enabled) scope.launch {
            serial.withLock {
                record = read()
                publish()
            }
            for (request in requests) {
                timer?.cancel()
                serial.withLock {
                    try {
                        reconcile()
                    } catch (_: Exception) {
                        recovery.reset()
                        message = "暂时无法核对安装状态，请稍后重试"
                    } finally {
                        publish()
                    }
                }
                if (pending && foreground != null) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining > 0) {
                        timer = scope.launch {
                            delay(minOf(2_000L, remaining))
                            requests.trySend(Unit)
                        }
                    } else if (blocked) {
                        if (submission.permission != null) {
                            // The pending-action callback never arrived. Revoke the
                            // foreground launch and try to cancel, without assuming success.
                            submission.cancel()
                            requests.trySend(Unit)
                        }
                        message = "请回到系统安装器完成或取消，再重新核对。仍无法确认时可重启设备后重试"
                    }
                }
            }
        }
    }

    private fun publish() {
        blocked = submission.writing || protectsWrites(record)
        pending = submission.writing || record?.stage != InstallStage.IDLE
    }

    fun clearMessage() { message = null }

    fun resume(activity: Activity) {
        if (!enabled) return
        foreground = activity
        recheck()
    }

    fun pause() {
        val interrupted = submission.pause()
        foreground = null
        timer?.cancel()
        if (interrupted) recheck()
    }

    fun cancel() {
        if (!enabled) return
        submission.cancel()
        recheck()
    }

    fun recheck() {
        if (!enabled) return
        deadline = SystemClock.elapsedRealtime() + 30_000L
        timer?.cancel()
        requests.trySend(Unit)
    }

    fun canInstall(): Boolean = enabled && context.packageManager.canRequestPackageInstalls()

    fun settings(): Intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)
    )

    private suspend fun read(): InstallRecord? = withContext(Dispatchers.IO) {
        runCatching { journal.read() }.getOrNull()?.takeIf {
            val task = it.task
            task == null || task.source == BuildConfig.API && task.applicationId == context.packageName &&
                task.target.signerSha256 == BuildConfig.UPDATE_SIGNER_SHA256
        }
    }

    private suspend fun persist(next: InstallRecord) {
        // Once a disk transition begins, cancellation must not leave the in-memory
        // and on-disk generation out of sync. The caller checks cancellation again.
        withContext(NonCancellable) {
            try {
                withContext(Dispatchers.IO) { journal.write(next) }
                record = next
            } catch (e: Exception) {
                val actual = read()
                record = if (actual != null && (actual == record || actual == next)) actual
                         else next.copy(stage = InstallStage.CONFLICT)
                throw e
            }
        }
    }

    private suspend fun conflict() {
        submission.takePermission()
        recovery.reset()
        message = "安装记录与系统不一致，请核实安装状态"
        val previous = record
        val damaged = InstallRecord(previous?.generation ?: 0L, InstallStage.CONFLICT, previous?.task)
        record = damaged
        publish()
        persist(damaged)
    }

    // Binder calls need not be interruptible. Stop waiting without blocking Main
    // or accumulating a queue of queries, and never reuse a timed-out response.
    private suspend fun <T : Any> bounded(block: () -> T): T? {
        if (query?.isCompleted == false) return null
        val work = scope.async(Dispatchers.IO) { runCatching(block).getOrNull() }
        query = work
        return withTimeoutOrNull(3_000L) { work.await() }
    }

    private suspend fun reconcile() {
        val current = record
        if (read() != current) return conflict()
        // A specifically approved higher signed repair cannot be overwritten by
        // the older, non-debuggable target, even if PackageInstaller is unavailable.
        if (current != null && current.committed &&
            BuildConfig.VERSION_CODE.toLong() > requireNotNull(current.task).target.versionCode &&
            bounded { installer.verifiedRepair(current) } == true) {
            finish(current, original = false)
            return
        }
        val snapshot = bounded { installer.snapshot(current) }
        val decision = recovery.decide(
            current, snapshot, SystemClock.elapsedRealtime(), submission.cancelRequested, terminalFailure,
            restarted = inProcess == null || current?.task?.id != inProcess,
        )
        when (decision) {
            InstallDecision.IDLE, InstallDecision.WAIT, InstallDecision.SAMPLE_AGAIN -> Unit
            InstallDecision.CONFLICT -> if (current?.stage != InstallStage.CONFLICT) conflict()
            InstallDecision.ABANDON -> {
                val session = requireNotNull(snapshot).all.single()
                if (current?.stage == InstallStage.PREPARING && current.task?.installerId == null) {
                    persist(current.copy(task = requireNotNull(current.task).copy(installerId = session.id)))
                }
                if (bounded { installer.abandon(session) } != null) {
                    terminalFailure = true
                    // API 26–28 cannot distinguish a retiring sealed session from a
                    // committed one. Let the regular foreground poll check cleanup
                    // instead of racing Android's asynchronous removal. No timeout
                    // counts as evidence of absence.
                    if (current?.stage != InstallStage.PREPARING || Build.VERSION.SDK_INT >= 29) {
                        requests.trySend(Unit)
                    }
                }
            }
            InstallDecision.FINISH -> finish(current, requireNotNull(snapshot?.installed) == current?.task?.previous)
        }
    }

    private suspend fun finish(current: InstallRecord?, original: Boolean) {
        persist(InstallRecord(current?.generation ?: 0L, InstallStage.IDLE, null))
        message = if (original) {
            if (submission.cancelRequested) "安装已取消，可继续使用当前版本"
            else message ?: "仍在使用原版本，可重新检查更新"
        } else null
        submission = InstallSubmission()
        inProcess = null
        terminalFailure = false
    }

    suspend fun install(
        file: File,
        update: UpdateManifest,
        source: String,
        session: String,
        safe: () -> Boolean,
        revalidate: suspend () -> Unit,
    ): Unit = coroutineScope {
        if (!enabled || blocked || pending || !serial.tryLock()) {
            throw UpdateException("正在核对上次安装，请稍后重试")
        }
        val attempt = InstallSubmission(coroutineContext.job)
        submission = attempt
        publish()
        terminalFailure = false
        var submitted = false
        clearMessage()

        fun checkpoint() {
            coroutineContext.ensureActive()
            if (!blocked || attempt.cancelRequested || foreground == null || !safe() || !canInstall()) {
                throw UpdateException("安装条件已变化，请在前台重新检查")
            }
            update.checkTime(System.currentTimeMillis() / 1000)
        }

        try {
            checkpoint()
            val idle = requireNotNull(record)
            require(idle.stage == InstallStage.IDLE && source == BuildConfig.API && source == update.apiOrigin + "/api")
            if (read() != idle) {
                conflict()
                throw UpdateException("安装记录异常，请重新核对")
            }
            val snapshot = bounded { installer.snapshot(idle) }
                ?: throw UpdateException("系统安装服务暂不可用，请稍后重试")
            if (recovery.decide(idle, snapshot, SystemClock.elapsedRealtime()) != InstallDecision.IDLE) {
                conflict()
                throw UpdateException("系统仍有待处理的安装，请先核对")
            }
            val previous = withContext(Dispatchers.IO) { verifyArchive(context, file, update) }
            val target = InstalledApk(update.versionCode, update.versionName, update.apkSha256, update.signerSha256)
            val task = InstallTask(
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), source, session, update.applicationId,
                previous, target, update.envelopeSha256, update.sequence, System.currentTimeMillis(), null
            )
            val preparing = InstallRecord(idle.generation + 1L, InstallStage.PREPARING, task)
            checkpoint()
            persist(preparing)
            checkpoint()
            val id = withContext(Dispatchers.IO) { installer.create(update) }
            val staged = preparing.copy(task = task.copy(installerId = id))
            persist(staged)
            checkpoint()
            installer.submit(staged, file, update, attempt) {
                // Streams have been synced and closed. No cached or coalesced GET here.
                attempt.authorize(
                    checkpoint = ::checkpoint,
                    revalidate = {
                        revalidate()
                        check(withContext(Dispatchers.IO) { installedApk(context) } == previous)
                        if (record != staged || read() != staged) {
                            conflict()
                            throw UpdateException("安装记录异常，请重新核对")
                        }
                    },
                    markCommitting = { persist(staged.copy(stage = InstallStage.COMMITTING)) },
                    canConfirm = safe,
                )
                inProcess = task.id
            }
            submitted = true
        } catch (e: Exception) {
            if (e is CancellationException || e is UpdateException) throw e
            throw UpdateException("未能提交安装，请检查系统限制和可用空间后重试")
        } finally {
            attempt.writerFinished(submitted)
            publish()
            serial.unlock()
            recheck()
        }
    }

    fun receive(intent: Intent, finish: () -> Unit) {
        scope.launch {
            try {
                // A stale broadcast must not wait for an unrelated copy or online GET.
                val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (record?.accepts(intent.action, id) == false) return@launch
                val name = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
                if (name != null && name != context.packageName) return@launch
                withTimeoutOrNull(7_500L) {
                    serial.withLock { handleResult(id, intent) }
                }
            } catch (_: Exception) {
                recheck()
            } finally {
                finish()
            }
        }
    }

    private suspend fun handleResult(id: Int, intent: Intent) {
        val current = record ?: return
        if (!current.accepts(intent.action, id)) return
        if (read() != current) return conflict()
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> present(current, intent)
            PackageInstaller.STATUS_SUCCESS -> submission.takePermission()
            else -> {
                val failure = installFailure(status) ?: return
                submission.takePermission()
                terminalFailure = true
                message = failure
            }
        }
        recheck()
    }

    private suspend fun present(current: InstallRecord, intent: Intent) {
        if (current.stage == InstallStage.PRESENTED || terminalFailure) return
        val allowed = submission.takePermission()
        val host = foreground
        if (host != null && !host.isFinishing && !host.isDestroyed && !submission.cancelRequested && allowed?.invoke() == true &&
            runCatching { check(canInstall()); host.confirmInstallation(intent) }.isSuccess) {
            persist(current.copy(stage = InstallStage.PRESENTED))
        } else {
            submission.cancel()
            message = "已无法打开本次系统确认，请等待核对后重试"
        }
    }
}
