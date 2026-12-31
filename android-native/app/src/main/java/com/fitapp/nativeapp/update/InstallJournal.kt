package com.fitapp.nativeapp.update

import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
internal enum class InstallStage { IDLE, PREPARING, COMMITTING, PRESENTED, CONFLICT }

@Serializable
internal data class InstallTask(
    val id: String,
    val callback: String,
    val source: String,
    val session: String,
    val applicationId: String,
    val previous: InstalledApk,
    val target: InstalledApk,
    val manifest: String,
    val sequence: Long,
    val started: Long,
    val installerId: Int?,
) {
    fun action(generation: Long) = "$applicationId.INSTALL.$generation.$id.$callback"

    fun validate() {
        require(UUID.fromString(id).toString() == id && UUID.fromString(callback).toString() == callback)
        require(id != callback && source.startsWith("https://") && applicationId.isNotBlank())
        val hashes = listOf(session, previous.sha256, previous.signerSha256, target.sha256, manifest)
        require(hashes.all { it.matches(updateDigestPattern) })
        require(previous.signerSha256 == target.signerSha256)
        require(previous.versionCode > 0 && previous.versionCode < target.versionCode)
        require(previous.versionName.isNotBlank() && target.versionName.isNotBlank())
        require(sequence > 0 && started > 0 && (installerId == null || installerId >= 0))
    }
}

@Serializable
internal data class InstallRecord(
    val generation: Long,
    val stage: InstallStage,
    val task: InstallTask?,
) {
    val committed: Boolean get() = stage == InstallStage.COMMITTING || stage == InstallStage.PRESENTED

    fun accepts(action: String?, sessionId: Int): Boolean =
        committed && task != null && task.action(generation) == action && task.installerId == sessionId

    fun validate() {
        require(generation >= 0 && generation < Long.MAX_VALUE)
        if (stage == InstallStage.IDLE) {
            require(task == null)
        } else if (stage == InstallStage.CONFLICT) {
            task?.validate()
        } else {
            require(generation > 0)
            requireNotNull(task).validate()
            if (committed) requireNotNull(task.installerId)
        }
    }
}

internal object InstallCodec {
    // The version and canonical payload are covered together. Reject trailing, duplicate
    // and unknown fields, even if a decoder would otherwise use the last occurrence.
    fun encode(record: InstallRecord): ByteArray {
        record.validate()
        val body = "1\n" + Json.encodeToString(record)
        return (apkDigest(body.toByteArray()) + "\n" + body).toByteArray()
    }

    fun decode(bytes: ByteArray): InstallRecord {
        require(bytes.size in 68..16384)
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        require(text.startsWith("\n1\n", 64))
        val record = Json.decodeFromString<InstallRecord>(text.substring(67))
        require(encode(record).contentEquals(bytes))
        return record
    }
}

// All access is serialized by the process-wide InstallGuard. A failed read, including
// a first launch, is unknown until the system and actual package have been reconciled.
internal class InstallJournal(private val directory: File) {
    private val file = AtomicFile(File(directory, "native-install"))

    fun read(): InstallRecord? = try {
        file.openRead().use { input ->
            require(input.channel.size() in 68..16384L)
            InstallCodec.decode(input.readBytes())
        }
    } catch (_: Exception) {
        null
    }

    fun write(record: InstallRecord) {
        val bytes = InstallCodec.encode(record)
        val output = file.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        val parent = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(parent) } finally { Os.close(parent) }
        check(read() == record)
    }
}
