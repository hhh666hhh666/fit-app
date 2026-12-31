package com.fitapp.nativeapp.update

import android.content.Context
import com.fitapp.nativeapp.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal fun updateCache(context: Context) = File(context.cacheDir, "native-updates")

/** The UI owns foreground/session eligibility and throttling. Every call here goes online. */
internal class UpdateClient(context: Context) {
    private val app = context.applicationContext
    private val policy by lazy {
        require(BuildConfig.NATIVE_UPDATES_ENABLED && BuildConfig.API.endsWith("/api"))
        UpdatePolicy(
            BuildConfig.APPLICATION_ID, BuildConfig.API.removeSuffix("/api"), BuildConfig.UPDATE_TRUST_EPOCH,
            BuildConfig.UPDATE_SIGNER_SHA256, BuildConfig.UPDATE_KEYS
        )
    }
    private val network by lazy { UpdateNetwork(policy) }
    private val trust by lazy { UpdateTrust(app.noBackupFilesDir, policy) }

    /** Once per process, before allowing new downloads. An old process cannot resume a user choice. */
    suspend fun cleanup() = onIo {
        if (BuildConfig.NATIVE_UPDATES_ENABLED) {
            val cache = updateCache(app)
            if (Files.isDirectory(cache.toPath(), NOFOLLOW_LINKS)) {
                cache.listFiles()?.forEach { file ->
                    if (file.extension == "part" || file.extension == "apk") file.delete()
                }
            }
            prepare()
        }
        Unit
    }

    suspend fun check(token: String): UpdateManifest? = onIo { fetch(token) }

    /** Install calls this after closing the PackageInstaller stream, before committing. */
    suspend fun recheck(token: String, expected: UpdateManifest): Unit = onIo {
        if (fetch(token) != expected) throw UpdateException("可用版本已变化，请重新检查更新")
    }

    internal fun prepare(): InstalledApk {
        val installed = installedApk(app)
        if (app.applicationInfo.minSdkVersion != 26) invalidUpdate()
        trust.prepare(installed)
        return installed
    }

    private suspend fun fetch(token: String): UpdateManifest? {
        val installed = prepare()
        val data = network.manifest(token) ?: return null
        val version = policy.verify(data, now())
        currentCoroutineContext().ensureActive()
        trust.accept(version, installed, File(app.applicationInfo.sourceDir).length())
        return version
    }

    suspend fun download(
        token: String,
        expected: UpdateManifest,
        verifying: () -> Unit = {},
        progress: (Long) -> Unit
    ): File {
        lateinit var installed: InstalledApk
        return cacheDownloadedApk({ updateCache(app) }, expected,
            transfer = { createPart ->
                installed = prepare()
                trust.requireCurrent(expected)
                expected.checkTime(now())
                if (installed.versionCode >= expected.versionCode) invalidUpdate()
                network.download(token, expected, createPart, progress)
            },
            verify = { apk ->
                verifying()
                if (verifyArchive(app, apk, expected) != installed) invalidUpdate()
                expected.checkTime(now())
                trust.requireCurrent(expected)
            }
        )
    }

    private fun now() = System.currentTimeMillis() / 1000L
}

internal suspend fun cacheDownloadedApk(
    directory: () -> File,
    expected: UpdateManifest,
    transfer: suspend (createPart: () -> File) -> Unit,
    verify: (File) -> Unit
): File {
    // Retain ownership across the dispatcher return too. Cancellation can win after verification.
    var temp: File? = null
    var archive: File? = null
    try {
        return onIo {
            val cache = directory()
            if (!cache.mkdir() && !Files.isDirectory(cache.toPath(), NOFOLLOW_LINKS))
                throw UpdateException("无法创建更新缓存，请检查设备存储空间")
            if (cache.usableSpace < expected.apkBytes * 2 + 32L * 1024 * 1024)
                throw UpdateException("设备存储空间不足，请清理空间后重试")
            transfer {
                File.createTempFile("update-", ".part", cache).also { temp = it }
            }
            currentCoroutineContext().ensureActive()
            val part = requireNotNull(temp)
            val apk = File(cache, part.nameWithoutExtension + ".apk")
            Files.move(part.toPath(), apk.toPath(), ATOMIC_MOVE)
            archive = apk
            verify(apk)
            apk
        }
    } catch (failure: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) {
            temp?.delete()
            archive?.delete()
        }
        throw failure
    }
}

private suspend fun <T> onIo(action: suspend () -> T): T = withContext(Dispatchers.IO) {
    try {
        action()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: UpdateException) {
        throw error
    } catch (_: IOException) {
        throw UpdateException("更新请求中断，请检查网络和存储空间后重试")
    } catch (_: Exception) {
        throw UpdateException("版本或安装包校验失败，请重新检查更新")
    }
}
