package com.fitapp.nativeapp.update

internal data class OwnedSession(
    val id: Int,
    val owned: Boolean,
    val sealed: Boolean,
    val committed: Boolean? = null, // Not exposed on API 26–28.
)

internal data class SessionSnapshot(
    val all: List<OwnedSession>,
    val byId: OwnedSession?,
    val installed: InstalledApk?,
    val trustedSource: Boolean,
)

internal enum class InstallDecision { IDLE, WAIT, CONFLICT, ABANDON, SAMPLE_AGAIN, FINISH }

internal fun protectsWrites(record: InstallRecord?): Boolean =
    record?.stage != InstallStage.IDLE && record?.stage != InstallStage.PREPARING

// Only a reviewed repair binary can name a known, strictly older outstanding target.
// There is no remote instruction, timeout or per-account preference that can do so.
internal data class InstallRepair(
    val applicationId: String,
    val source: String,
    val manifest: String,
    val target: InstalledApk,
    val repairVersion: Long,
) {
    fun permits(record: InstallRecord, actual: InstalledApk, trustedSource: Boolean): Boolean {
        val task = record.task ?: return false
        return record.committed && task.installerId != null && trustedSource &&
            task.applicationId == applicationId && task.source == source && task.manifest == manifest &&
            task.target == target && actual.signerSha256 == target.signerSha256 &&
            actual.versionCode == repairVersion && repairVersion > target.versionCode
    }
}

// Only the caller of install() can submit. Recovery has no path back to copying or
// committing. A sample is invalidated by any query failure, conflicting or live session.
internal class InstallRecovery {
    private var absentSince: Long? = null
    private var previous: InstalledApk? = null
    private var sampledRecord: InstallRecord? = null

    fun reset() {
        absentSince = null
        previous = null
        sampledRecord = null
    }

    fun decide(
        record: InstallRecord?,
        snapshot: SessionSnapshot?,
        now: Long,
        cancel: Boolean = false,
        terminalFailure: Boolean = false,
        restarted: Boolean = true,
    ): InstallDecision {
        if (snapshot == null) return interrupt(InstallDecision.WAIT)
        val task = record?.task
        val id = task?.installerId
        val session = snapshot.all.singleOrNull()
        // Abandon seals the session before Android removes it. During PREPARING only
        // a successful abandon can set terminalFailure. The list is read before the
        // ID lookup, so this exact, uncommitted session may vanish between the two.
        if (terminalFailure && record?.stage == InstallStage.PREPARING &&
            session != null && session.id == id && session.owned && session.sealed &&
            session.committed == false && (snapshot.byId == null || snapshot.byId == session)) {
            return interrupt(InstallDecision.WAIT)
        }
        if (snapshot.all.size > 1 || session?.owned == false ||
            (id != null && (session != snapshot.byId || session != null && id != session.id))) {
            return interrupt(InstallDecision.CONFLICT)
        }
        if (session != null) {
            if (record?.stage == InstallStage.PREPARING && (session.sealed || session.committed == true))
                return interrupt(InstallDecision.CONFLICT)
            if (terminalFailure) return interrupt(InstallDecision.WAIT)
            val action = when (record?.stage) {
                InstallStage.PREPARING -> InstallDecision.ABANDON
                InstallStage.COMMITTING, InstallStage.PRESENTED ->
                    if (cancel || restarted && record.stage != InstallStage.PRESENTED) InstallDecision.ABANDON
                    else InstallDecision.WAIT
                else -> InstallDecision.CONFLICT
            }
            return interrupt(action)
        }
        if (record?.stage == InstallStage.IDLE) return interrupt(InstallDecision.IDLE)

        val actual = snapshot.installed ?: return interrupt(InstallDecision.WAIT)
        if (task != null && actual != task.previous && actual != task.target &&
            !(actual.versionCode > task.target.versionCode && actual.signerSha256 == task.target.signerSha256 &&
                snapshot.trustedSource)) return interrupt(InstallDecision.CONFLICT)
        if ((record == null || record.stage == InstallStage.CONFLICT) && !snapshot.trustedSource) {
            return interrupt(InstallDecision.WAIT)
        }
        if (terminalFailure && record != null && record.stage != InstallStage.CONFLICT) {
            return interrupt(InstallDecision.FINISH)
        }
        if (record?.committed == true && !restarted) return interrupt(InstallDecision.WAIT)
        val first = absentSince
        if (first == null || sampledRecord != record) {
            absentSince = now
            previous = actual
            sampledRecord = record
        } else if (actual != previous) {
            return interrupt(InstallDecision.CONFLICT)
        } else if (now - first >= 1000L) {
            return interrupt(InstallDecision.FINISH)
        }
        return InstallDecision.SAMPLE_AGAIN
    }

    private fun interrupt(action: InstallDecision): InstallDecision {
        reset()
        return action
    }
}
