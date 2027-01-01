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
) {
    // Also used after a timeout. Compare evidence without advancing recovery
    // samples or treating an unreadable package as a mismatch.
    fun conflicts(record: InstallRecord?, terminalFailure: Boolean): Boolean {
        if (listConflict(record, all, terminalFailure) || installedConflicts(record?.task)) return true
        if (record?.task?.installerId == null) return false
        val session = all.singleOrNull()
        // Android may remove a successfully abandoned session between the two reads.
        return session != byId && !(byId == null && session?.retiring(record, terminalFailure) == true)
    }

    private fun installedConflicts(task: InstallTask?): Boolean {
        val actual = installed ?: return false
        if (task == null || actual == task.previous || actual == task.target) return false
        return actual.versionCode <= task.target.versionCode ||
            actual.signerSha256 != task.target.signerSha256 || !trustedSource
    }

    companion object {
        // A later Binder failure must never erase a contradiction already observed
        // in the list. Only a compatible list can proceed to the by-ID lookup.
        fun read(
            record: InstallRecord?,
            terminalFailure: Boolean,
            all: List<OwnedSession>,
            lookup: (Int) -> OwnedSession?,
        ): SessionSnapshot {
            val id = record?.task?.installerId
            val byId = if (id != null && !listConflict(record, all, terminalFailure)) lookup(id) else null
            return SessionSnapshot(all, byId, null, false)
        }

        private fun listConflict(record: InstallRecord?, all: List<OwnedSession>, terminalFailure: Boolean): Boolean {
            val session = all.singleOrNull() ?: return all.isNotEmpty()
            val id = record?.task?.installerId
            if (record?.stage == InstallStage.IDLE || !session.owned || id != null && session.id != id) return true
            return record?.stage == InstallStage.PREPARING &&
                (session.committed == true || session.sealed && !session.retiring(record, terminalFailure))
        }

        // During PREPARING only a successful abandon can set terminalFailure.
        private fun OwnedSession.retiring(record: InstallRecord, terminalFailure: Boolean): Boolean =
            terminalFailure && record.stage == InstallStage.PREPARING && id == record.task?.installerId &&
                owned && sealed && committed == false
    }
}

internal enum class AbandonResult { ABANDONED, RECHECK, CONFLICT }

internal fun SessionSnapshot.abandonIfUnchanged(
    record: InstallRecord,
    expected: OwnedSession,
    abandon: (Int) -> Unit,
): AbandonResult {
    if (conflicts(record, terminalFailure = false)) return AbandonResult.CONFLICT
    if (!expected.owned || record.task?.installerId != expected.id ||
        all.singleOrNull() != expected || byId != expected) return AbandonResult.RECHECK
    abandon(expected.id)
    return AbandonResult.ABANDONED
}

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
        if (snapshot.conflicts(record, terminalFailure)) return interrupt(InstallDecision.CONFLICT)
        val session = snapshot.all.singleOrNull()
        if (session != null) {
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
