package com.fitapp.nativeapp.update

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal const val MAX_APK_BYTES = 256L * 1024 * 1024
internal const val MAX_ENVELOPE = 32 * 1024
internal const val UPDATE_TEST_ID = "com.fitapp.nativeapp.updateTest"
internal const val REPAIR9_ID = "com.fitapp.nativeapp.repair9.updateTest"
internal fun isDrillApp(id: String) = id == UPDATE_TEST_ID || id == REPAIR9_ID

internal val updateDigestPattern = Regex("[0-9a-f]{64}")
internal val updateIdPattern = Regex("[A-Za-z0-9_-]{1,32}")
private val commitPattern = Regex("[0-9a-f]{40}")
private val versionPattern = Regex("""(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}""")
private val unsafeNotes = Regex(
    """(?i)[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f<>]|[a-z][a-z0-9+.-]*://|\b(?:mailto|javascript|data|intent|tel):|\[[^\]]*\]\("""
)

internal data class UpdateManifest(
    val applicationId: String,
    val keyId: String,
    val trustEpoch: Int,
    val sequence: Long,
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val apkBytes: Long,
    val apkSha256: String,
    val signerSha256: String,
    val sourceCommit: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val notes: String,
    val payloadSha256: String,
    val envelopeSha256: String,
    val apiOrigin: String
) {
    fun checkTime(now: Long) {
        if (issuedAt <= 0 || expiresAt <= issuedAt || expiresAt - issuedAt > 180L * 86400) invalidUpdate()
        if (issuedAt > now + 300 || expiresAt <= now)
            throw UpdateException("更新信息尚未生效或已过期，请核对设备时间后重试")
    }
}

/** Compare decimal components without truncating them to Int or comparing "10" below "9". */
internal fun newerVersion(candidate: String, previous: String): Boolean {
    if (!candidate.matches(versionPattern) || !previous.matches(versionPattern)) return false
    for ((next, last) in candidate.split('.').zip(previous.split('.'))) {
        if (next != last) return if (next.length == last.length) next > last else next.length > last.length
    }
    return false
}

/** Only the installed APK supplies a trust root and a download origin. */
internal class UpdatePolicy(
    val applicationId: String,
    val apiOrigin: String,
    val epoch: Int,
    val signer: String,
    val configuredKeys: String
) {
    private val keys: Map<String, PublicKey>
    val keyIds get() = keys.keys
    val scope = "$apiOrigin/$applicationId/stable"

    init {
        val url = apiOrigin.toHttpUrl()
        require(applicationId == "com.fitapp.nativeapp" || isDrillApp(applicationId))
        if (applicationId == REPAIR9_ID) loopbackPort(apiOrigin)
        require(url.isHttps && url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
            url.encodedPath == "/" && url.query == null && url.fragment == null && url.toString() == "$apiOrigin/")
        require(epoch > 0 && signer.matches(updateDigestPattern))
        val material = mutableSetOf<String>()
        keys = buildMap {
            for (entry in configuredKeys.split(',')) {
                val id = entry.substringBefore(':')
                val value = entry.substringAfter(':')
                // DER SubjectPublicKeyInfo with id-ecPublicKey, named prime256v1 and an uncompressed point.
                require(id.matches(updateIdPattern) && id !in this && material.add(value))
                require(value.startsWith("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE"))
                val der = Base64.getDecoder().decode(value)
                require(der.size == 91 && Base64.getEncoder().encodeToString(der) == value)
                put(id, KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)))
            }
        }
        require(keys.size >= 2)
    }

    fun verify(envelope: WireObject, now: Long): UpdateManifest {
        if (envelope.raw.size > MAX_ENVELOPE) invalidUpdate()
        envelope.exact("keyId", "payload", "signature")
        val id = envelope.string("keyId")
        val key = keys[id] ?: invalidUpdate()
        val payload = decode(envelope.string("payload"))
        val signature = decode(envelope.string("signature"))
        if (signature.size !in 8..72 || signature[0].toInt() != 0x30 ||
            signature[1].toInt() != signature.size - 2) invalidUpdate()
        val verified = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update("fit-native-update-v1\u0000".toByteArray(Charsets.US_ASCII))
                update(payload)
                verify(signature)
            }
        } catch (_: java.security.GeneralSecurityException) {
            false
        }
        if (!verified) invalidUpdate()
        val data = WireObject.parse(payload)
        data.exact(
            "schema", "keyId", "applicationId", "channel", "apiOrigin", "trustEpoch", "sequence",
            "versionCode", "versionName", "minSdk", "apkBytes", "apkSha256", "signerSha256",
            "sourceCommit", "issuedAt", "expiresAt", "notes"
        )
        if (data.number("schema") != 1L || data.string("keyId") != id ||
            data.string("channel") != "stable" || data.string("applicationId") != applicationId ||
            data.string("apiOrigin") != apiOrigin || data.number("trustEpoch") != epoch.toLong() ||
            data.string("signerSha256") != signer || data.number("minSdk") != 26L) invalidUpdate()

        val manifest = UpdateManifest(
            applicationId, id, epoch, data.number("sequence"), data.number("versionCode"),
            data.string("versionName"), 26, data.number("apkBytes"), data.string("apkSha256"),
            signer, data.string("sourceCommit"), data.number("issuedAt"), data.number("expiresAt"),
            data.string("notes"), apkDigest(payload), apkDigest(envelope.raw), apiOrigin
        )
        with(manifest) {
            if (sequence <= 0 || versionCode !in 1L..2_100_000_000L || !versionName.matches(versionPattern) ||
                apkBytes !in 1L..MAX_APK_BYTES || !apkSha256.matches(updateDigestPattern) ||
                !sourceCommit.matches(commitPattern) || notes.isBlank() ||
                notes.codePointCount(0, notes.length) !in 1..2000 || unsafeNotes.containsMatchIn(notes)) invalidUpdate()
            checkTime(now)
        }
        return manifest
    }

    private fun decode(encoded: String): ByteArray {
        val bytes = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            invalidUpdate()
        }
        if (bytes.isEmpty() || Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != encoded)
            invalidUpdate()
        return bytes
    }
}
