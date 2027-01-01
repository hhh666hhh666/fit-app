package com.fitapp.nativeapp.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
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

private const val POLL_MS = 2_000L

/** Main-thread request queue. The delay only schedules a fresh query, never an unlock. */
internal class InstallRechecks(private val scope: CoroutineScope, private val now: () -> Long) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var timer: Job? = null
    private var earliestQuery = 0L

    fun pause() { timer?.cancel() }

    fun request() {
        pause()
        requests.trySend(Unit)
    }

    fun schedule(remaining: Long) {
        pause()
        timer = scope.launch {
            delay(minOf(POLL_MS, remaining))
            requests.trySend(Unit)
        }
    }

    fun abandoned(stage: InstallStage, sdk: Int) {
        if (stage == InstallStage.PREPARING && sdk < 29) {
            // Older systems do not expose isCommitted. A resume may already be
            // queued while abandonSession is running, so gate consumption too.
            earliestQuery = now() + POLL_MS
        } else request()
    }

    suspend fun awaitRequest(inForeground: () -> Boolean) {
        while (true) {
            requests.receive()
            pause()
            val remaining = earliestQuery - now()
            if (remaining <= 0) return
            if (inForeground()) schedule(remaining)
        }
    }
}

/** One per FitApplication. The main thread owns UI state and revocation. The mutex
 * serializes the durable transitions, including across suspensions on IO. */
internal class InstallGuard(
    private val installer: InstallDevice,
    private val enabled: Boolean,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
) {
    constructor(context: Context) : this(
        AndroidInstaller(context), BuildConfig.NATIVE_UPDATES_ENABLED,
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), Dispatchers.IO, SystemClock::elapsedRealtime,
    )

    private val serial = Mutex()
    @Volatile private var failedRepair = 0L
    private val recovery = InstallRecovery()
    private var record: InstallRecord? = null
    private var foreground: Activity? = null
    private var submission = InstallSubmission()
    private var inProcess: String? = null
    private var terminalFailure = false
    private var query: Deferred<*>? = null
    private val rechecks = InstallRechecks(scope, now)
    private var deadline = 0L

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
            while (isActive) {
                rechecks.awaitRequest { foreground != null }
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
                    val remaining = deadline - now()
                    if (remaining > 0) {
                        rechecks.schedule(remaining)
                    } else if (blocked) {
                        if (submission.permission != null) {
                            // The pending-action callback never arrived. Revoke the
                            // foreground launch and try to cancel, without assuming success.
                            submission.cancel()
                            rechecks.request()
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
        rechecks.pause()
        if (interrupted) recheck()
    }

    fun cancel() {
        if (!enabled) return
        submission.cancel()
        recheck()
    }

    fun recheck() {
        if (!enabled) return
        deadline = now() + 30_000L
        rechecks.request()
    }

    fun canInstall(): Boolean = enabled && installer.canInstall()

    fun settings(): Intent = installer.settings()

    private suspend fun read(): InstallRecord? = withContext(io) { installer.readRecord() }

    /**
     * A repair is allowed only after reconciliation. The final online check runs inside
     * install()'s lock and may observe only its own, still uncommitted, staged session.
     * Queued callers share a failed attempt, never its permission to retry.
     */
    suspend fun <T> prepareRepair(staged: InstallRecord?, prepare: () -> T): T {
        val observed = failedRepair
        suspend fun checked(): T {
            if (observed != failedRepair) invalidUpdate()
            try {
                val current = record ?: invalidUpdate()
                if (current != read()) {
                    protectIfCurrent(current)
                    invalidUpdate()
                }
                if (staged == null) {
                    if (current.stage != InstallStage.IDLE) invalidUpdate()
                } else if (current != staged || current.stage != InstallStage.PREPARING) invalidUpdate()
                val snapshot = bounded<SessionSnapshot>({ it.conflicts(current, false) }) {
                    installer.snapshot(current)
                } ?: invalidUpdate()
                if (snapshot.conflicts(current, false)) invalidUpdate()
                if (staged != null) {
                    val session = snapshot.all.singleOrNull() ?: invalidUpdate()
                    if (session.id != staged.task?.installerId || session != snapshot.byId) invalidUpdate()
                }
                return prepare()
            } catch (failure: Throwable) {
                failedRepair++
                throw failure
            }
        }
        if (staged == null) return serial.withLock { checked() }
        if (!serial.isLocked || !submission.writing) invalidUpdate()
        return checked()
    }

    private suspend fun persist(next: InstallRecord) {
        // Once a disk transition begins, cancellation must not leave the in-memory
        // and on-disk generation out of sync. The caller checks cancellation again.
        withContext(NonCancellable) {
            try {
                withContext(io) { installer.writeRecord(next) }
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

    // A late result can only tighten protection for the exact record that was
    // queried. A timely conflict has already replaced that record under serial.
    private fun protectIfCurrent(observed: InstallRecord) {
        scope.launch {
            serial.withLock {
                if (record !== observed) return@withLock
                try {
                    conflict()
                } catch (_: Exception) {
                    // conflict() publishes protection before attempting the journal write.
                    message = "暂时无法核对安装状态，请稍后重试"
                }
                recheck()
            }
        }
    }

    // Binder calls need not be interruptible. Never reuse a late result to
    // authorize an operation, release protection or establish absence.
    private suspend fun <T : Any> bounded(
        contradicts: (T) -> Boolean = { false },
        block: suspend () -> T,
    ): T? {
        if (query?.isCompleted == false) return null
        val observed = record
        val work = scope.async(io) {
            val result = runCatching { block() }.getOrNull()
            if (observed != null && !protectsWrites(observed) && result != null && contradicts(result)) {
                protectIfCurrent(observed)
            }
            result
        }
        query = work
        try {
            return withTimeoutOrNull(3_000L) { work.await() }
        } finally {
            // A blocked Binder call can outlive the timeout. Revoke its right to
            // start a subsequent operation, but keep tracking it until it exits.
            work.cancel()
        }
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
        val failed = terminalFailure
        val snapshot = bounded<SessionSnapshot>({ it.conflicts(current, failed) }) {
            installer.snapshot(current, failed)
        }
        val decision = recovery.decide(
            current, snapshot, now(), submission.cancelRequested, terminalFailure,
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
                val tracked = requireNotNull(record)
                when (bounded<AbandonResult>({ it == AbandonResult.CONFLICT }) { installer.abandon(tracked, session) }) {
                    AbandonResult.CONFLICT -> conflict()
                    AbandonResult.ABANDONED -> {
                        terminalFailure = true
                        rechecks.abandoned(tracked.stage, Build.VERSION.SDK_INT)
                    }
                    AbandonResult.RECHECK, null -> Unit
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
        revalidate: suspend (InstallRecord) -> Unit,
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
            val snapshot = bounded<SessionSnapshot>({ it.conflicts(idle, false) }) { installer.snapshot(idle) }
                ?: throw UpdateException("系统安装服务暂不可用，请稍后重试")
            if (recovery.decide(idle, snapshot, now()) != InstallDecision.IDLE) {
                conflict()
                throw UpdateException("系统仍有待处理的安装，请先核对")
            }
            val previous = withContext(io) { installer.verify(file, update) }
            val target = InstalledApk(update.versionCode, update.versionName, update.apkSha256, update.signerSha256)
            val task = InstallTask(
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), source, session, update.applicationId,
                previous, target, update.envelopeSha256, update.sequence, System.currentTimeMillis(), null
            )
            val preparing = InstallRecord(idle.generation + 1L, InstallStage.PREPARING, task)
            checkpoint()
            persist(preparing)
            checkpoint()
            val id = withContext(io) { installer.create(update) }
            val staged = preparing.copy(task = task.copy(installerId = id))
            persist(staged)
            checkpoint()
            installer.submit(staged, file, update, attempt) {
                // Streams have been synced and closed. No cached or coalesced GET here.
                attempt.authorize(
                    checkpoint = ::checkpoint,
                    revalidate = {
                        revalidate(staged)
                        check(withContext(io) { installer.installed() } == previous)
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
                if (name != null && name != installer.packageName) return@launch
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
