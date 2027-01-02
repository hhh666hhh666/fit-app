package com.fitapp.nativeapp.update

import android.system.Os
import android.system.OsConstants
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

@Serializable
internal data class TrustedPayload(
    val keyId: String,
    val payloadSha256: String,
    val versionName: String,
    val apkSha256: String,
    val apkBytes: Long,
    val sourceCommit: String,
    val notesSha256: String
)

internal fun UpdateManifest.trustedPayload() = TrustedPayload(
    keyId, payloadSha256, versionName, apkSha256, apkBytes, sourceCommit, apkDigest(notes.toByteArray())
)

@Serializable
internal data class TrustState(
    val format: Int,
    val scope: String,
    val epoch: Int,
    val sequence: Long,
    val versionCode: Long,
    val payload: TrustedPayload?,
    val retired: Set<String>,
    val completed: Set<String>
)

private fun versionConflict(): Nothing =
    throw UpdateException("版本或签名信息异常，已停止更新")

internal fun TrustState.migrate(plan: RepairPlan): TrustState {
    if (format != 1 || scope != plan.scope || epoch != plan.oldEpoch ||
        retired.isNotEmpty() || completed.isNotEmpty()) versionConflict()
    val head = RepairHead(sequence, versionCode, payload ?: versionConflict())
    val reset = head == plan.anomaly
    if (!reset && head != plan.normal) versionConflict()

    return copy(
        epoch = plan.newEpoch, payload = null,
        sequence = if (reset) plan.sequenceFloor else maxOf(sequence, plan.sequenceFloor),
        versionCode = if (reset) plan.versionFloor else maxOf(versionCode, plan.versionFloor),
        retired = retired + plan.retired, completed = completed + plan.id
    )
}

private fun TrustState.requireMigrated(plan: RepairPlan, policy: UpdatePolicy, installed: InstalledApk) {
    if (epoch != plan.newEpoch || completed != setOf(plan.id) || retired != plan.retired) versionConflict()
    if (payload == null) {
        if (sequence != plan.sequenceFloor || versionCode != plan.versionFloor) versionConflict()
    } else if (sequence <= plan.sequenceFloor || versionCode <= plan.versionFloor ||
        payload.keyId !in policy.keyIds || !payload.validFields() ||
        !newerVersion(payload.versionName, installed.versionName) || payload.apkSha256 == installed.sha256 ||
        payload.apkSha256 == plan.normal.payload.apkSha256 ||
        payload.payloadSha256 == plan.anomaly.payload.payloadSha256 ||
        payload.payloadSha256 == plan.normal.payload.payloadSha256) versionConflict()
}

/** The store is shared by all accounts and survives logout. All update calls run in one process. */
internal class UpdateTrust(
    private val directory: File,
    private val policy: UpdatePolicy,
    private val plan: RepairPlan? = null,
    private val observe: ((String, String) -> Unit)? = null,
    private val syncFile: (FileOutputStream) -> Unit = { it.fd.sync() },
    private val syncDirectory: (File) -> Unit = ::syncParent
) {
    private val file = File(directory, "update-trust-" + apkDigest(policy.scope.toByteArray()))

    /** Validate the installed identity before an epoch transition and before contacting the server. */
    fun prepare(installed: InstalledApk, allowMigration: Boolean = true): Unit = synchronized(lock) {
        if (installed.signerSha256 != policy.signer) versionConflict()
        // Never open, promote or delete abandoned files. Their ownership cannot be established.
        if (plan != null && directory.list()?.any { it.startsWith("trust-") && it.endsWith(".tmp") } == true) {
            observe?.invoke("stale-temp", installed.sha256)
        }
        val old = load()
        if (plan == null) {
            if (old != null && (old.epoch != policy.epoch || old.retired.any { it in policy.keyIds })) versionConflict()
            return@synchronized
        }
        plan.verify(policy, installed)
        if (old == null) versionConflict()
        if (old.epoch == plan.oldEpoch && allowMigration) {
            save(old.migrate(plan), "migrated")
        } else {
            old.requireMigrated(plan, policy, installed)
            // A previous rename may be visible but the directory sync may have failed.
            val bytes = old.record()
            observe?.invoke("retained", apkDigest(bytes))
            confirm(bytes)
        }
    }

    fun requireCurrent(manifest: UpdateManifest) = synchronized(lock) {
        if (manifest.applicationId != policy.applicationId || manifest.apiOrigin != policy.apiOrigin) versionConflict()
        val accepted = load() ?: versionConflict()
        if (plan != null && (accepted.completed != setOf(plan.id) || accepted.retired != plan.retired))
            versionConflict()
        if (accepted.epoch != manifest.trustEpoch || accepted.sequence != manifest.sequence ||
            accepted.versionCode != manifest.versionCode || accepted.payload != manifest.trustedPayload()) versionConflict()
    }

    fun accept(manifest: UpdateManifest, installed: InstalledApk, installedBytes: Long): Unit = synchronized(lock) {
        val old = load()
        if (plan != null) {
            plan.verify(policy, installed)
            (old ?: versionConflict()).requireMigrated(plan, policy, installed)
        }
        with(manifest) {
            if (apiOrigin != policy.apiOrigin || applicationId != policy.applicationId || trustEpoch != policy.epoch ||
                keyId !in policy.keyIds || signerSha256 != policy.signer || signerSha256 != installed.signerSha256 ||
                versionCode < installed.versionCode) versionConflict()

            if (versionCode == installed.versionCode) {
                if (versionName != installed.versionName || apkSha256 != installed.sha256 ||
                    apkBytes != installedBytes) versionConflict()
            } else if (apkSha256 == installed.sha256 || !newerVersion(versionName, installed.versionName))
                versionConflict()

            val next = trustedPayload()
            if (old != null) {
                if (old.epoch != trustEpoch || keyId in old.retired || sequence < old.sequence ||
                    versionCode < old.versionCode) versionConflict()
                val prior = old.payload
                if (prior == null) {
                    // First manifest after repair must exceed both floors and the actual installed version.
                    if (sequence == old.sequence || versionCode <= maxOf(installed.versionCode, old.versionCode))
                        versionConflict()
                } else {
                    if (sequence == old.sequence && (next != prior || versionCode != old.versionCode))
                        versionConflict()
                    if (versionCode == old.versionCode) {
                        if (prior.copy(keyId = keyId, payloadSha256 = payloadSha256) != next) versionConflict()
                    } else if (apkSha256 == prior.apkSha256 || !newerVersion(versionName, prior.versionName))
                        versionConflict()
                }
            }
            val state = TrustState(1, policy.scope, trustEpoch, sequence, versionCode, next,
                old?.retired.orEmpty(), old?.completed.orEmpty())
            if (plan != null) state.requireMigrated(plan, policy, installed)
            if (old != state) save(state, "accepted")
        }
    }

    private fun load(expected: ByteArray? = null): TrustState? {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() !in 66L..32768L)
            versionConflict()
        val record = file.inputStream().use { it.readBounded(32768) }
        if (record.size < 66 || expected != null && !expected.contentEquals(record)) versionConflict()
        val json = record.copyOfRange(65, record.size)
        if (record[64] != '\n'.code.toByte() || record.decodeToString(0, 64) != apkDigest(json)) versionConflict()
        val state = try {
            Json.decodeFromString<TrustState>(json.decodeToString(throwOnInvalidSequence = true))
        } catch (_: IllegalArgumentException) {
            versionConflict()
        } catch (_: java.nio.charset.CharacterCodingException) {
            versionConflict()
        }
        if (plan != null && !json.contentEquals(Json.encodeToString(state).toByteArray())) versionConflict()
        if (state.format != 1 || state.scope != policy.scope || state.epoch <= 0 || state.sequence <= 0 ||
            state.versionCode !in 1L..2_100_000_000L || state.payload == null && state.completed.isEmpty())
            versionConflict()
        return state
    }

    private fun TrustState.record(): ByteArray {
        val json = Json.encodeToString(this).toByteArray()
        if (json.size + 65 > 32768) versionConflict()
        return (apkDigest(json) + "\n").toByteArray() + json
    }

    private fun confirm(bytes: ByteArray) {
        syncDirectory(directory)
        if (load(bytes) == null) versionConflict()
        observe?.invoke("synced", apkDigest(bytes))
    }

    private fun save(state: TrustState, event: String) {
        val bytes = state.record()
        val temp = File.createTempFile("trust-", ".tmp", directory)
        try {
            temp.outputStream().use {
                it.write(bytes)
                syncFile(it)
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            observe?.invoke(event, apkDigest(bytes))
            confirm(bytes)
        } finally {
            temp.delete()
        }
    }

    private companion object {
        val lock = Any()
    }
}

private fun syncParent(directory: File) {
    val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(fd)
    } finally {
        Os.close(fd)
    }
}
