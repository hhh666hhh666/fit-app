package com.fitapp.nativeapp.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.fitapp.nativeapp.BuildConfig
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

@Serializable
internal data class InstalledApk(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val signerSha256: String,
)

internal data class ApkMetadata(
    val applicationId: String,
    val versionCode: Long,
    val versionName: String?,
    val minSdk: Int,
    val debuggable: Boolean,
    val split: Boolean,
    val signers: List<String>,
) {
    fun verify(expected: String, signer: String, sdk: Int) {
        require(applicationId == expected && !debuggable && !split)
        require(versionCode > 0 && !versionName.isNullOrBlank() && minSdk in 1..sdk)
        require(signer.matches(updateDigestPattern) && signers.singleOrNull() == signer)
    }

    fun verifyTarget(update: UpdateManifest, current: InstalledApk, sdk: Int) {
        verify(update.applicationId, current.signerSha256, sdk)
        require(update.signerSha256 == current.signerSha256 && update.minSdk == minSdk)
        require(versionCode == update.versionCode && versionCode > current.versionCode)
        require(versionName == update.versionName)
    }
}

private fun ByteArray.hexDigest() = joinToString("") { "%02x".format(it) }

internal fun apkDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).hexDigest()

// The digest covers precisely the bytes written to the installer, even if a valid cache
// file was subsequently replaced. Callers own both streams and fsync only on success.
internal fun digestApk(
    input: InputStream,
    size: Long,
    output: OutputStream? = null,
    checkActive: () -> Unit = {},
): String {
    require(size in 1..MAX_APK_BYTES)
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    while (true) {
        checkActive()
        val read = input.read(buffer, 0, minOf(size - count + 1, buffer.size.toLong()).toInt())
        if (read < 0) break
        count += read
        require(read > 0 && count <= size)
        digest.update(buffer, 0, read)
        output?.write(buffer, 0, read)
    }
    require(count == size)
    return digest.digest().hexDigest()
}

@Suppress("DEPRECATION")
private val certificateFlags: Int
    get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.currentSigners() =
    if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures

@Suppress("DEPRECATION")
private fun PackageInfo.metadata(): ApkMetadata {
    val app = requireNotNull(applicationInfo)
    val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
    return ApkMetadata(
        packageName, code, versionName, app.minSdkVersion,
        app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        !splitNames.isNullOrEmpty() || !app.splitSourceDirs.isNullOrEmpty() ||
            !app.splitPublicSourceDirs.isNullOrEmpty(),
        currentSigners().orEmpty().map { apkDigest(it.toByteArray()) },
    )
}

internal fun installedApk(context: Context) = verifiedPackage(context).installed

internal class VerifiedPackage(val installed: InstalledApk, val apk: File, val signer: ByteArray)

@Suppress("DEPRECATION")
@SuppressLint("PackageManagerGetSignatures")
internal fun verifiedPackage(context: Context): VerifiedPackage {
    require(BuildConfig.NATIVE_UPDATES_ENABLED && context.packageName == BuildConfig.APPLICATION_ID)
    val info = context.packageManager.getPackageInfo(context.packageName, certificateFlags)
    val current = info.metadata()
    current.verify(context.packageName, BuildConfig.UPDATE_SIGNER_SHA256, Build.VERSION.SDK_INT)
    require(current.versionCode == BuildConfig.VERSION_CODE.toLong() && current.versionName == BuildConfig.VERSION_NAME)
    val apk = File(requireNotNull(info.applicationInfo?.sourceDir))
    val hash = apk.inputStream().use { digestApk(it, apk.length()) }
    val installed = InstalledApk(current.versionCode, requireNotNull(current.versionName), hash, current.signers.single())
    return VerifiedPackage(installed, apk, requireNotNull(info.currentSigners()).single().toByteArray())
}

@Suppress("DEPRECATION")
internal fun trustedInstallSource(context: Context): Boolean {
    val pm = context.packageManager
    val own = context.packageName
    val source = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(own).installingPackageName
                 else pm.getInstallerPackageName(own)
    return trustedInstallSource(own, source) { name ->
        val installer = pm.getApplicationInfo(name, 0)
        installer.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
            installer.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0
    }
}

internal fun trustedInstallSource(own: String, source: String?, systemInstaller: (String) -> Boolean) =
    when (source) {
        null, "com.android.shell" -> isDrillApp(own)
        own -> true
        else -> systemInstaller(source)
    }

@Suppress("DEPRECATION")
internal fun archiveMetadata(pm: PackageManager, file: File): ApkMetadata {
    // Android 9 and 10 only collect archive certificates when GET_SIGNATURES is set.
    // Still verify the current signers from signingInfo on API 28 and above.
    val flags = if (Build.VERSION.SDK_INT in 28..29) {
        certificateFlags or PackageManager.GET_SIGNATURES
    } else certificateFlags
    return requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags)).metadata()
}

internal fun verifyArchive(context: Context, file: File, update: UpdateManifest): InstalledApk {
    require(file.parentFile == updateCache(context) && file.extension == "apk")
    require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
    require(update.applicationId == context.packageName && update.signerSha256 == BuildConfig.UPDATE_SIGNER_SHA256)
    val current = installedApk(context)
    archiveMetadata(context.packageManager, file).verifyTarget(update, current, Build.VERSION.SDK_INT)
    require(file.inputStream().use { digestApk(it, update.apkBytes) } == update.apkSha256)
    return current
}
