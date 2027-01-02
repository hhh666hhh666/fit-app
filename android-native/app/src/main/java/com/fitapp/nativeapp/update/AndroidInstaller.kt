package com.fitapp.nativeapp.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionInfo
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.fitapp.nativeapp.BuildConfig
import com.fitapp.nativeapp.FitApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** System calls and durable evidence used by the process-wide install controller. */
internal interface InstallDevice {
    val packageName: String
    fun readRecord(): InstallRecord?
    fun writeRecord(record: InstallRecord)
    suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean = false): SessionSnapshot
    fun verifiedRepair(record: InstallRecord): Boolean
    suspend fun abandon(record: InstallRecord, expected: OwnedSession): AbandonResult
    fun canInstall(): Boolean
    fun settings(): Intent
    fun verify(file: File, update: UpdateManifest): InstalledApk
    fun installed(): InstalledApk
    fun create(update: UpdateManifest): Int
    suspend fun submit(
        record: InstallRecord, file: File, update: UpdateManifest,
        submission: InstallSubmission, authorize: suspend () -> Unit,
    )
}

internal class AndroidInstaller(private val app: Context) : InstallDevice {
    private val journal by lazy { InstallJournal(app.noBackupFilesDir) }
    private val installer get() = app.packageManager.packageInstaller
    private val client by lazy { UpdateClient(app) }
    private val approvedRepairs = emptyList<InstallRepair>()

    override val packageName get() = app.packageName
    override fun readRecord() = runCatching { journal.read() }.getOrNull()?.takeIf {
        val task = it.task
        task == null || task.source == BuildConfig.API && task.applicationId == app.packageName &&
            task.target.signerSha256 == BuildConfig.UPDATE_SIGNER_SHA256
    }
    override fun writeRecord(record: InstallRecord) = journal.write(record)
    override fun canInstall() = app.packageManager.canRequestPackageInstalls()
    override fun settings() = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", app.packageName, null)
    )
    override fun verify(file: File, update: UpdateManifest) = verifyArchive(app, file, update)
    override fun installed() = installedApk(app)

    override fun verifiedRepair(record: InstallRecord): Boolean {
        val plan = approvedRepairs.singleOrNull { it.repairVersion == BuildConfig.VERSION_CODE.toLong() }
            ?: return false
        return plan.permits(record, client.recoveryIdentity(), trustedInstallSource(app))
    }

    private fun SessionInfo.ownedSession() = OwnedSession(
        sessionId,
        installerPackageName == app.packageName && appPackageName == app.packageName,
        isSealed,
        if (Build.VERSION.SDK_INT >= 29) isCommitted else null,
    )

    private fun sessions(record: InstallRecord?, terminalFailure: Boolean) = SessionSnapshot.read(
        record, terminalFailure, installer.mySessions.map { it.ownedSession() }
    ) { id -> installer.getSessionInfo(id)?.ownedSession() }

    override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
        val result = sessions(record, terminalFailure)
        // Ordinary idle foreground checks never hash the APK or gate business startup.
        if (result.all.isNotEmpty() || result.byId != null || record?.stage == InstallStage.IDLE) return result
        val actual = if (record == null || record.stage == InstallStage.CONFLICT) client.recoveryIdentity()
            else installedApk(app)
        val needsSource = record?.task == null || record.stage == InstallStage.CONFLICT ||
            BuildConfig.VERSION_CODE.toLong() > record.task.target.versionCode
        return result.copy(installed = actual, trustedSource = needsSource && trustedInstallSource(app))
    }

    override suspend fun abandon(record: InstallRecord, expected: OwnedSession): AbandonResult {
        val context = currentCoroutineContext()
        return sessions(record, terminalFailure = false).abandonIfUnchanged(record, expected) {
            context.ensureActive()
            installer.abandonSession(it)
        }
    }

    override fun create(update: UpdateManifest): Int {
        require(update.applicationId == app.packageName && app.packageName == BuildConfig.APPLICATION_ID)
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(update.apkBytes)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(SessionParams.USER_ACTION_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        return installer.createSession(params)
    }

    override suspend fun submit(
        record: InstallRecord,
        file: File,
        update: UpdateManifest,
        submission: InstallSubmission,
        authorize: suspend () -> Unit,
    ) = withContext(Dispatchers.IO) {
        val task = requireNotNull(record.task)
        val id = requireNotNull(task.installerId)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, update.apkBytes).use { output ->
                    val digest = digestApk(input, update.apkBytes, output) { ensureActive() }
                    require(digest == update.apkSha256)
                    session.fsync(output)
                }
            }
            val callback = Intent(app, InstallReceiver::class.java).setAction(task.action(record.generation))
            // The installer must fill in status, session ID and its own confirmation Intent.
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val sender = PendingIntent.getBroadcast(app, id, callback, flags).intentSender
            withContext(Dispatchers.Main.immediate) { authorize() }
            ensureActive()
            submission.commit { session.commit(sender) }
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.NATIVE_UPDATES_ENABLED) return
        val guard = (context.applicationContext as FitApplication).app.installGuard
        val result = goAsync()
        guard.receive(intent) { result.finish() }
    }
}

@Suppress("DEPRECATION")
internal fun Activity.confirmInstallation(callback: Intent) {
    val intent = if (Build.VERSION.SDK_INT >= 33) callback.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                 else callback.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
    requireNotNull(intent)
    val id = callback.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
    require(id >= 0 && intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, id) == id)
    val info = requireNotNull(intent.resolveActivityInfo(packageManager, PackageManager.MATCH_SYSTEM_ONLY))
    require(info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0)
    intent.component = ComponentName(info.packageName, info.name)
    startActivity(intent)
}

internal fun installFailure(status: Int): String? = when (status) {
    PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消或被拒绝，可继续使用当前版本"
    PackageInstaller.STATUS_FAILURE_BLOCKED -> "系统限制安装，请检查安装来源和设备策略"
    PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装包与现有应用冲突，请保留原应用并联系维护者"
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前设备不兼容"
    PackageInstaller.STATUS_FAILURE_INVALID -> "系统未能验证安装包，请重新下载"
    PackageInstaller.STATUS_FAILURE_STORAGE -> "安装空间不足，请清理存储后重试"
    PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_TIMEOUT -> "安装失败，请重新检查更新"
    else -> null
}
