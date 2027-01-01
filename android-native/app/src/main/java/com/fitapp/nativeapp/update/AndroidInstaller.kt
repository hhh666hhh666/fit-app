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
import android.os.Build
import com.fitapp.nativeapp.BuildConfig
import com.fitapp.nativeapp.FitApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal class AndroidInstaller(private val app: Context) {
    private val installer get() = app.packageManager.packageInstaller
    private val client by lazy { UpdateClient(app) }
    private val approvedRepairs = emptyList<InstallRepair>()

    fun verifiedRepair(record: InstallRecord): Boolean {
        val plan = approvedRepairs.singleOrNull { it.repairVersion == BuildConfig.VERSION_CODE.toLong() }
            ?: return false
        return plan.permits(record, client.prepare(), trustedInstallSource(app))
    }

    private fun SessionInfo.ownedSession() = OwnedSession(
        sessionId,
        installerPackageName == app.packageName && appPackageName == app.packageName,
        isSealed,
        if (Build.VERSION.SDK_INT >= 29) isCommitted else null,
    )

    fun snapshot(record: InstallRecord?): SessionSnapshot {
        val all = installer.mySessions.map { it.ownedSession() }
        val byId = record?.task?.installerId?.let { installer.getSessionInfo(it)?.ownedSession() }
        // Ordinary idle foreground checks never hash the APK or gate business startup.
        val actual = if (all.isEmpty() && byId == null && record?.stage != InstallStage.IDLE) {
            if (record == null || record.stage == InstallStage.CONFLICT) client.prepare() else installedApk(app)
        } else null
        val needsSource = record?.task == null || record.stage == InstallStage.CONFLICT ||
            BuildConfig.VERSION_CODE.toLong() > record.task.target.versionCode
        return SessionSnapshot(all, byId, actual, actual != null && needsSource && trustedInstallSource(app))
    }

    fun abandon(expected: OwnedSession) {
        val own = installer.mySessions.singleOrNull()?.ownedSession()
        require(expected.owned && own == expected && installer.getSessionInfo(expected.id)?.ownedSession() == expected)
        installer.abandonSession(expected.id)
    }

    fun create(update: UpdateManifest): Int {
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(update.apkBytes)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(SessionParams.USER_ACTION_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        return installer.createSession(params)
    }

    suspend fun submit(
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
