package com.fitapp.nativeapp.update

import android.content.Context
import com.fitapp.nativeapp.BuildConfig
import java.io.File
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.zip.ZipFile

private const val HTTPS_ASSET = "isolated-https.json"

/** Local identity only. In particular this cannot request a manifest or perform B's migration. */
internal fun installedHttps(app: Context): IsolatedHttps? {
    val digest = BuildConfig.UPDATE_HTTPS_SHA256
    val round = BuildConfig.UPDATE_HTTPS_ROUND
    if (digest.isEmpty() && round.isEmpty()) {
        if (BuildConfig.BUILD_TYPE == "updateTest") {
            require(httpsAsset(File(app.applicationInfo.sourceDir)) == null)
        }
        return null
    }
    require(BuildConfig.BUILD_TYPE == "updateTest" && app.applicationInfo.minSdkVersion == 26)
    val policy = buildUpdatePolicy()
    val verified = verifiedPackage(app)
    require(verified.apk.path == app.applicationInfo.sourceDir)
    val role = BuildConfig.UPDATE_REPAIR_ROLE
    val plan = installedRepair(verified.apk, role, BuildConfig.UPDATE_REPAIR_SHA256, policy, verified.installed)
    val signer = CertificateFactory.getInstance("X.509").generateCertificate(verified.signer.inputStream())
    return installedHttps(verified.apk, role, digest, round, policy, verified.installed,
        plan?.oldKeys.orEmpty().map { it.spkiSha256 }.toSet() + apkDigest(signer.publicKey.encoded))
}

internal fun installedHttps(
    apk: File,
    role: String,
    sha256: String,
    roundId: String,
    policy: UpdatePolicy,
    installed: InstalledApk,
    otherKeyDigests: Set<String> = emptySet(),
): IsolatedHttps {
    verifyDrillIdentity(role, policy, installed)
    val keys = policy.configuredKeys.split(',').map { apkDigest(Base64.getDecoder().decode(it.substringAfter(':'))) }
    val certs = IsolatedCertificates.parse(requireNotNull(httpsAsset(apk)), sha256, roundId, policy.apiOrigin)
    val reserved = otherKeyDigests + keys
    require(listOf(certs.ca, certs.leaf).none { apkDigest(it.publicKey.encoded) in reserved })
    return IsolatedHttps(certs)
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
