package com.fitapp.nativeapp.update

import android.content.Context
import com.fitapp.nativeapp.BuildConfig
import java.io.File
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.zip.ZipFile

private const val HTTPS_ASSET = "isolated-https.json"

internal data class HttpsBuild(
    val applicationId: String,
    val buildType: String,
    val role: String,
    val digest: String,
    val round: String,
) {
    // A missing description AND empty constants cannot turn a signed R9 install into ordinary TLS.
    fun asset(packageName: String, apk: File): ByteArray? {
        require(packageName == applicationId)
        if (buildType == "updateTest") {
            require(isDrillApp(applicationId))
            val bytes = httpsAsset(apk)
            if (applicationId == REPAIR9_ID) {
                require(role in setOf("A", "B", "C") && digest.matches(updateDigestPattern) &&
                    round.matches(Regex("[0-9a-f]{32}")))
                return requireNotNull(bytes)
            }
            require(bytes == null)
        } else {
            require(!isDrillApp(applicationId) && role.isEmpty())
        }
        require(digest.isEmpty() && round.isEmpty())
        return null
    }

    fun open(
        bytes: ByteArray,
        policy: UpdatePolicy,
        installed: InstalledApk,
        otherKeyDigests: Set<String> = emptySet(),
    ): IsolatedHttps {
        require(applicationId == REPAIR9_ID && policy.applicationId == applicationId)
        verifyDrillIdentity(role, policy, installed)
        val keys = policy.configuredKeys.split(',').map { apkDigest(Base64.getDecoder().decode(it.substringAfter(':'))) }
        val certs = IsolatedCertificates.parse(bytes, digest, round, policy.apiOrigin)
        val reserved = otherKeyDigests + keys
        require(listOf(certs.ca, certs.leaf).none { apkDigest(it.publicKey.encoded) in reserved })
        return IsolatedHttps(certs)
    }
}

/** Local identity only. In particular this cannot request a manifest or perform B's migration. */
internal fun installedHttps(app: Context): IsolatedHttps? {
    val build = HttpsBuild(BuildConfig.APPLICATION_ID, BuildConfig.BUILD_TYPE, BuildConfig.UPDATE_REPAIR_ROLE,
        BuildConfig.UPDATE_HTTPS_SHA256, BuildConfig.UPDATE_HTTPS_ROUND)
    val bytes = build.asset(app.packageName, File(app.applicationInfo.sourceDir)) ?: return null
    require(app.applicationInfo.minSdkVersion == 26)
    val policy = buildUpdatePolicy()
    val verified = verifiedPackage(app)
    require(verified.apk.path == app.applicationInfo.sourceDir)
    val plan = installedRepair(verified.apk, build.role, BuildConfig.UPDATE_REPAIR_SHA256, policy, verified.installed)
    val signer = CertificateFactory.getInstance("X.509").generateCertificate(verified.signer.inputStream())
    return build.open(bytes, policy, verified.installed,
        plan?.oldKeys.orEmpty().map { it.spkiSha256 }.toSet() + apkDigest(signer.publicKey.encoded))
}

// AssetManager can mask a duplicate. Reject aliases anywhere in the signed, unsplit APK.
internal fun httpsAsset(apk: File): ByteArray? = ZipFile(apk).use { zip ->
    val matches = zip.entries().asSequence().filter {
        it.name.replace('\\', '/').trimEnd('/').substringAfterLast('/').equals(HTTPS_ASSET, ignoreCase = true)
    }.toList()
    if (matches.isEmpty()) return@use null
    val entry = matches.single()
    require(entry.name == "assets/$HTTPS_ASSET" && entry.size in 1L..HTTPS_LIMIT.toLong())
    zip.getInputStream(entry).use { it.readBounded(HTTPS_LIMIT) }.also { require(it.size.toLong() == entry.size) }
}
