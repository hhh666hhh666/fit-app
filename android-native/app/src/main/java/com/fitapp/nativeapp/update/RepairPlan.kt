package com.fitapp.nativeapp.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

private const val PLAN_PATH = "assets/repair-plan.json"
private const val PLAN_LIMIT = 16 * 1024
private val isolatedOrigin = Regex("""https://(?:127\.0\.0\.1|10\.0\.2\.2):([1-9]\d{3,4})""")

@Serializable
internal data class RetiredKey(val keyId: String, val spkiSha256: String)

@Serializable
internal data class RepairKey(val keyId: String, val spki: String)

@Serializable
internal data class RepairHead(val sequence: Long, val versionCode: Long, val payload: TrustedPayload)

/** Only the exact two frozen old heads can enter this drill. Neither can match by range alone. */
@Serializable
internal data class RepairPlan(
    val schema: Int,
    val id: String,
    val scope: String,
    val signerSha256: String,
    val oldEpoch: Int,
    val newEpoch: Int,
    val repairVersion: Long,
    val oldKeys: List<RetiredKey>,
    val newKeys: List<RepairKey>,
    val normal: RepairHead,
    val anomaly: RepairHead,
    val sequenceFloor: Long,
    val versionFloor: Long,
) {
    val retired get() = oldKeys.map { it.keyId }.toSet()

    fun verify(policy: UpdatePolicy, installed: InstalledApk) {
        verifyDrillIdentity("B", policy, installed)
        if (schema != 1 || !id.matches(Regex("[0-9a-f]{32}")) || scope != policy.scope ||
            signerSha256 != policy.signer || oldEpoch != 1 || newEpoch != policy.epoch ||
            repairVersion != installed.versionCode || sequenceFloor != 21L || versionFloor != 3L ||
            oldKeys.size != 2 || newKeys.size != 2) invalidUpdate()

        // UpdatePolicy checks the canonical SPKI and P-256 key encoding. Compare the ordered
        // strings, then compare fingerprints across both generations, independent of ID.
        if (newKeys.any { !it.keyId.matches(updateIdPattern) || ':' in it.spki || ',' in it.spki } ||
            newKeys.joinToString(",") { "${it.keyId}:${it.spki}" } != policy.configuredKeys ||
            oldKeys.any { !it.keyId.matches(updateIdPattern) || !it.spkiSha256.matches(updateDigestPattern) } ||
            (retired + policy.keyIds).size != 4) invalidUpdate()
        val hashes = oldKeys.map { it.spkiSha256 } + newKeys.map { apkDigest(Base64.getDecoder().decode(it.spki)) }
        if (hashes.toSet().size != 4) invalidUpdate()

        val original = normal.payload
        val fault = anomaly.payload
        if (normal.sequence != 20L || anomaly.sequence != Long.MAX_VALUE ||
            normal.versionCode != 2L || anomaly.versionCode != 2L ||
            original.keyId != oldKeys[0].keyId || fault.keyId != oldKeys[1].keyId ||
            original.versionName != "0.1.2" || !original.validFields() || original.apkSha256 == installed.sha256 ||
            !fault.payloadSha256.matches(updateDigestPattern) || fault.payloadSha256 == original.payloadSha256 ||
            original.copy(keyId = fault.keyId, payloadSha256 = fault.payloadSha256) != fault) invalidUpdate()
    }
}

internal fun TrustedPayload.validFields() =
    keyId.matches(updateIdPattern) && payloadSha256.matches(updateDigestPattern) &&
        apkSha256.matches(updateDigestPattern) && notesSha256.matches(updateDigestPattern) &&
        apkBytes in 1..MAX_APK_BYTES && sourceCommit.matches(Regex("[0-9a-f]{40}"))

internal fun verifyDrillIdentity(role: String, policy: UpdatePolicy, installed: InstalledApk) {
    val port = isolatedOrigin.matchEntire(policy.apiOrigin)?.groupValues?.get(1)?.toInt()
    val code = when (role) {
        "A" -> 2L
        "B" -> 3L
        "C" -> 4L
        else -> invalidUpdate()
    }
    if (!isDrillApp(policy.applicationId) ||
        (policy.apiOrigin != "https://updates.test.invalid" && (port == null || port !in 1024..65535)) ||
        policy.epoch != (if (role == "A") 1 else 2) || policy.keyIds.size != 2 ||
        policy.signer != installed.signerSha256 || installed.versionCode != code ||
        installed.versionName != "0.1.$code" || !installed.sha256.matches(updateDigestPattern)) invalidUpdate()
}

/** Read the installed, unsplit APK itself. AssetManager can merge or hide duplicate entries. */
internal fun installedRepair(
    apk: File,
    role: String,
    digest: String,
    policy: UpdatePolicy,
    installed: InstalledApk,
): RepairPlan? {
    if (role.isEmpty() && digest.isEmpty() && policy.applicationId != REPAIR9_ID) return null
    verifyDrillIdentity(role, policy, installed)
    if (role == "B" && !digest.matches(updateDigestPattern) || role != "B" && digest.isNotEmpty()) invalidUpdate()
    return ZipFile(apk).use { zip ->
        val matches = zip.entries().asSequence().filter {
            it.name.replace('\\', '/').trimEnd('/').substringAfterLast('/')
                .equals("repair-plan.json", ignoreCase = true)
        }.toList()
        if (role != "B") {
            if (matches.isNotEmpty()) invalidUpdate()
            return@use null
        }
        val entry = matches.singleOrNull() ?: invalidUpdate()
        if (entry.name != PLAN_PATH || entry.size !in 1L..PLAN_LIMIT.toLong()) invalidUpdate()
        val bytes = zip.getInputStream(entry).use { it.readBounded(PLAN_LIMIT) }
        if (entry.size != bytes.size.toLong() || apkDigest(bytes) != digest) invalidUpdate()
        val plan = try {
            Json.decodeFromString<RepairPlan>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: IllegalArgumentException) {
            invalidUpdate()
        } catch (_: java.nio.charset.CharacterCodingException) {
            invalidUpdate()
        }
        // The protocol has one compact, ordered encoding. Round-trip comparison also rejects
        // duplicate fields, escaped aliases, ignored whitespace and normalized number forms.
        if (!Json.encodeToString(plan).toByteArray().contentEquals(bytes)) invalidUpdate()
        plan.verify(policy, installed)
        plan
    }
}
