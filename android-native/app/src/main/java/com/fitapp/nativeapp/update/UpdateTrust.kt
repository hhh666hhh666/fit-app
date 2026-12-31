package com.fitapp.nativeapp.update

import android.system.Os
import android.system.OsConstants
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** One reviewed repair APK may contain one plan for each affected scope and old epoch. */
internal data class TrustMigration(
    val id: String,
    val scope: String,
    val oldEpoch: Int,
    val newEpoch: Int,
    val repairVersion: Long,
    val retired: Set<String>,
    val newKeyIds: Set<String>,
    val sequenceFloor: Long,
    val versionFloor: Long,
    // Only this exact (old key, signed payload digest) may reset an anomalous high-water mark.
    val exceptions: Map<String, Set<String>>,
    val safeKeys: Set<String>,
    val safeSequences: LongRange,
    val safeVersions: LongRange
)

// No migration authorized for the initial release. Never load a repair plan from a response.
private val builtInMigrations = emptyList<TrustMigration>()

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

private fun TrustState.migrate(
    plan: TrustMigration,
    policy: UpdatePolicy,
    installed: InstalledApk
): TrustState {
    val head = payload ?: versionConflict()
    if (scope != policy.scope || scope != plan.scope || epoch != plan.oldEpoch ||
        plan.newEpoch <= epoch || plan.newEpoch != policy.epoch || plan.newKeyIds != policy.keyIds ||
        !plan.id.matches(updateIdPattern) || plan.id in completed || installed.signerSha256 != policy.signer ||
        plan.repairVersion != installed.versionCode || plan.versionFloor < installed.versionCode ||
        plan.versionFloor >= 2_100_000_000L || plan.sequenceFloor !in 1L until Long.MAX_VALUE ||
        (retired + plan.retired).any { it in policy.keyIds }) versionConflict()

    val reset = head.keyId in plan.retired &&
        head.payloadSha256 in plan.exceptions[head.keyId].orEmpty()
    if (!reset && (head.keyId !in plan.safeKeys || sequence !in plan.safeSequences ||
            versionCode !in plan.safeVersions)) versionConflict()

    return copy(
        epoch = plan.newEpoch, payload = null,
        sequence = if (reset) plan.sequenceFloor else maxOf(sequence, plan.sequenceFloor),
        versionCode = if (reset) plan.versionFloor else maxOf(versionCode, plan.versionFloor),
        retired = retired + plan.retired, completed = completed + plan.id
    )
}

/** The store is shared by all accounts and survives logout. All update calls run in one process. */
internal class UpdateTrust(
    private val directory: File,
    private val policy: UpdatePolicy,
    private val migrations: List<TrustMigration> = builtInMigrations,
    private val syncDirectory: (File) -> Unit = ::syncParent
) {
    private val file = File(directory, "update-trust-" + apkDigest(policy.scope.toByteArray()))

    /** Validate the installed identity before an epoch transition and before contacting the server. */
    fun prepare(installed: InstalledApk): Unit = synchronized(lock) {
        if (installed.signerSha256 != policy.signer) versionConflict()
        val old = load()
        if (old == null) {
            if (migrations.any { it.scope == policy.scope && it.newEpoch == policy.epoch }) versionConflict()
        } else if (old.epoch != policy.epoch) {
            val plan = migrations.singleOrNull { it.scope == policy.scope && it.oldEpoch == old.epoch &&
                it.newEpoch == policy.epoch } ?: versionConflict()
            save(old.migrate(plan, policy, installed))
        } else if (old.retired.any { it in policy.keyIds }) versionConflict()
    }

    fun requireCurrent(manifest: UpdateManifest) = synchronized(lock) {
        val accepted = load() ?: versionConflict()
        if (accepted.epoch != manifest.trustEpoch || accepted.sequence != manifest.sequence ||
            accepted.versionCode != manifest.versionCode || accepted.payload?.payloadSha256 != manifest.payloadSha256 ||
            accepted.payload.apkSha256 != manifest.apkSha256) versionConflict()
    }

    fun accept(manifest: UpdateManifest, installed: InstalledApk, installedBytes: Long): Unit = synchronized(lock) {
        val old = load()
        with(manifest) {
            if (apiOrigin != policy.apiOrigin || applicationId != policy.applicationId || trustEpoch != policy.epoch ||
                keyId !in policy.keyIds || signerSha256 != policy.signer || signerSha256 != installed.signerSha256 ||
                versionCode < installed.versionCode) versionConflict()

            if (versionCode == installed.versionCode) {
                if (versionName != installed.versionName || apkSha256 != installed.sha256 ||
                    apkBytes != installedBytes) versionConflict()
            } else if (apkSha256 == installed.sha256 || !newerVersion(versionName, installed.versionName))
                versionConflict()

            val next = TrustedPayload(keyId, payloadSha256, versionName, apkSha256, apkBytes,
                sourceCommit, apkDigest(notes.toByteArray()))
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
            if (old != state) save(state)
        }
    }

    private fun load(): TrustState? {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() !in 66L..32768L)
            versionConflict()
        val record = file.readBytes()
        val json = record.copyOfRange(65, record.size)
        if (record[64] != '\n'.code.toByte() || record.decodeToString(0, 64) != apkDigest(json)) versionConflict()
        val state = Json.decodeFromString<TrustState>(json.decodeToString(throwOnInvalidSequence = true))
        if (state.format != 1 || state.scope != policy.scope || state.epoch <= 0 || state.sequence <= 0 ||
            state.versionCode !in 1L..2_100_000_000L || state.payload == null && state.completed.isEmpty())
            versionConflict()
        return state
    }

    private fun save(state: TrustState) {
        val json = Json.encodeToString(state).toByteArray()
        if (json.size + 65 > 32768) versionConflict()
        val temp = File.createTempFile("trust-", ".tmp", directory)
        try {
            temp.outputStream().use {
                it.write((apkDigest(json) + "\n").toByteArray())
                it.write(json)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            syncDirectory(directory)
            if (load() != state) versionConflict()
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
