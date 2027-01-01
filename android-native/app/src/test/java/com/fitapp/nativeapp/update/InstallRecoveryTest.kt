package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.update.InstallDecision.*
import com.fitapp.nativeapp.update.InstallStage.COMMITTING
import com.fitapp.nativeapp.update.InstallStage.PREPARING
import com.fitapp.nativeapp.update.InstallStage.PRESENTED
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class InstallRecoveryTest {
    private val original = InstalledApk(3L, "1.0.0", "a".repeat(64), "b".repeat(64))
    private val target = original.copy(versionCode = 4L, versionName = "1.1.0", sha256 = "c".repeat(64))
    private val task = InstallTask(
        UUID.randomUUID().toString(), UUID.randomUUID().toString(), "https://example.invalid/api",
        "d".repeat(64), "example.app", original, target, "e".repeat(64), 12L, 5000L, 91
    )
    private val idle = InstallRecord(1L, InstallStage.IDLE, null)
    private val copying = InstallRecord(2L, PREPARING, task)
    private val unrecordedId = copying.copy(task = task.copy(installerId = null))
    private val submitting = copying.copy(stage = COMMITTING)
    private val presented = copying.copy(stage = PRESENTED)
    private val conflict = InstallRecord(2L, InstallStage.CONFLICT, task)
    private val open = OwnedSession(91, true, false)
    private val sealed = open.copy(sealed = true)
    private val empty = SessionSnapshot(emptyList(), null, original, true)
    private val writing = SessionSnapshot(listOf(open), open, null, false)
    private val waiting = SessionSnapshot(listOf(sealed), sealed, null, false)
    private val recovery = InstallRecovery()

    @Test fun queryTimeoutOrFailureNeverReleasesPossibleCommitOrBlocksAnIdleAccount() {
        for (record in listOf(idle.copy(generation = 0), idle, unrecordedId, copying)) {
            assertFalse(protectsWrites(record))
            assertEquals(WAIT, recovery.decide(record, null, 99999))
            assertFalse(protectsWrites(record))
        }
        for (record in listOf(null, submitting, presented, conflict)) {
            assertTrue(protectsWrites(record))
            assertEquals(WAIT, recovery.decide(record, null, 99999))
            assertTrue(protectsWrites(record))
        }
        assertEquals(IDLE, recovery.decide(idle, empty, 100000))
        assertEquals(CONFLICT, recovery.decide(idle, writing.copy(byId = null), 100000))
    }

    @Test fun firstLaunchNeedsTrustedSourceAndTwoStableSamplesEvenAfterTimeout() {
        assertEquals(WAIT, recovery.decide(null, empty.copy(trustedSource = false), 10))
        assertEquals(SAMPLE_AGAIN, recovery.decide(null, empty, 3000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(null, empty, 3999))
        assertEquals(WAIT, recovery.decide(null, null, 4000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(null, empty, 6000))
        assertEquals(CONFLICT, recovery.decide(null, empty.copy(installed = target), 7000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(null, empty, 8000))
        assertEquals(FINISH, recovery.decide(null, empty, 9000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(null, empty, 11000))
        assertEquals(CONFLICT, recovery.decide(null, waiting.copy(byId = null), 13000, cancel = true))
    }

    @Test fun abandonAnUnrecordedOrphanOnlyIfUnsealedAndUnambiguous() {
        val orphan = writing.copy(byId = null)
        assertEquals(ABANDON, recovery.decide(unrecordedId, orphan, 5))
        assertEquals(CONFLICT, recovery.decide(unrecordedId, waiting.copy(byId = null), 5))
        assertEquals(CONFLICT, recovery.decide(unrecordedId, orphan.copy(all = listOf(open, open.copy(id = 1))), 5))
        assertEquals(CONFLICT, recovery.decide(unrecordedId, orphan.copy(all = listOf(open.copy(owned = false))), 5))
        assertEquals(ABANDON, recovery.decide(copying, writing, 5))
        assertEquals(CONFLICT, recovery.decide(copying, waiting, 5))
        assertEquals(WAIT, recovery.decide(copying, writing, 6, terminalFailure = true))
        assertEquals(FINISH, recovery.decide(copying, empty, 7, terminalFailure = true))
    }

    @Test fun sealedStateDoesNotRecreateAConfirmationOrProveSuccess() {
        assertEquals(WAIT, recovery.decide(submitting, waiting, 0, restarted = false))
        assertEquals(ABANDON, recovery.decide(submitting, waiting, 0))
        assertEquals(ABANDON, recovery.decide(submitting, writing, 0))
        assertEquals(WAIT, recovery.decide(presented, waiting, 0))
        assertEquals(ABANDON, recovery.decide(presented, waiting, 0, cancel = true))
        assertEquals(WAIT, recovery.decide(presented, null, 900000, cancel = true))
        assertEquals(WAIT, recovery.decide(presented, waiting, 910000, terminalFailure = true))
        assertEquals(FINISH, recovery.decide(presented, empty, 920000, terminalFailure = true))
    }

    @Test fun aSuccessfullyAbandonedUncommittedSessionCanDisappearBetweenQueries() {
        val removed = sealed.copy(committed = false)
        for (byId in listOf(removed, null)) {
            val retiring = waiting.copy(all = listOf(removed), byId = byId)
            assertEquals(CONFLICT, recovery.decide(copying, retiring, 0))
            assertEquals(WAIT, recovery.decide(copying, retiring, 1, terminalFailure = true))
            assertEquals(WAIT, recovery.decide(copying, retiring, 31_000, terminalFailure = true))
            assertEquals(WAIT, recovery.decide(copying, null, 32_000, terminalFailure = true))
            assertEquals(WAIT, recovery.decide(copying, empty.copy(installed = null), 33_000, terminalFailure = true))
            assertEquals(FINISH, recovery.decide(copying, empty, 34_000, terminalFailure = true))
        }
    }

    @Test fun decisiveListEvidenceSurvivesAnUnavailableIdLookup() {
        val committed = sealed.copy(committed = true)
        for (all in listOf(
            listOf(committed), listOf(open.copy(committed = true)),
            listOf(open, open.copy(id = 92)), listOf(open.copy(owned = false)),
            listOf(open.copy(id = 92)), listOf(sealed),
        )) {
            for (abandoned in listOf(false, true)) {
                val snapshot = SessionSnapshot.read(copying, abandoned, all) {
                    error("conflict must be handled before any further Binder call")
                }
                assertEquals(CONFLICT, recovery.decide(copying, snapshot, 1, terminalFailure = abandoned))
                assertEquals(AbandonResult.CONFLICT, snapshot.abandonIfUnchanged(copying, open) {
                    error("must not abandon a conflicting session")
                })
            }
        }
    }

    @Test fun failedIdReadIsNeitherConfirmedAbsenceNorConflictingEvidence() {
        for (all in listOf(emptyList(), listOf(open), listOf(sealed.copy(committed = false)))) {
            val failure = runCatching {
                SessionSnapshot.read(copying, true, all) { throw IllegalStateException("lookup unavailable") }
            }
            assertTrue(failure.isFailure)
            assertEquals(WAIT, recovery.decide(copying, failure.getOrNull(), 0, terminalFailure = true))
            assertFalse(protectsWrites(copying))
        }
        val gone = SessionSnapshot.read(copying, true, emptyList()) { null }
        assertEquals(WAIT, recovery.decide(copying, gone, 1, terminalFailure = true))
        assertEquals(FINISH, recovery.decide(copying, gone.copy(installed = original), 2, terminalFailure = true))
    }

    @Test fun abandonRevalidatesBothSourcesAndDoesNotTreatDisappearanceAsSuccess() {
        val calls = mutableListOf<Int>()
        fun abandon(snapshot: SessionSnapshot) = snapshot.abandonIfUnchanged(copying, open) { calls.add(it) }
        val changed = SessionSnapshot.read(copying, false, listOf(open)) { sealed.copy(committed = true) }
        assertEquals(AbandonResult.CONFLICT, abandon(changed))
        assertEquals(AbandonResult.CONFLICT, abandon(writing.copy(byId = null)))
        assertEquals(AbandonResult.RECHECK, abandon(empty))
        assertTrue(calls.isEmpty())
        assertEquals(AbandonResult.ABANDONED, abandon(writing))
        assertEquals(listOf(open.id), calls)
    }

    @Test fun abandonmentDoesNotExcuseUnverifiedOrConflictingSystemEvidence() {
        val removed = sealed.copy(committed = false)
        fun single(s: OwnedSession) = waiting.copy(all = listOf(s), byId = s)
        for (unexpected in listOf(
            single(sealed), single(sealed.copy(committed = true)), single(open.copy(committed = true)),
            single(removed.copy(owned = false)), single(removed.copy(id = 90)),
            single(removed).copy(all = listOf(removed, open.copy(id = 90))),
            single(removed).copy(byId = open), single(removed).copy(byId = removed.copy(committed = true)),
            single(removed).copy(all = emptyList()), writing.copy(byId = null),
        )) {
            assertEquals(CONFLICT, recovery.decide(copying, unexpected, 1, terminalFailure = true))
        }
        assertEquals(CONFLICT, recovery.decide(unrecordedId, single(removed), 1, terminalFailure = true))
        for (record in listOf(submitting, presented)) {
            assertEquals(CONFLICT, recovery.decide(record, single(removed).copy(byId = null), 1, terminalFailure = true))
            assertTrue(protectsWrites(record))
        }
    }

    @Test fun bothQueriesAndStableIdentityAreRequiredAfterProcessLoss() {
        assertEquals(WAIT, recovery.decide(submitting, empty, 10, restarted = false))
        assertEquals(WAIT, recovery.decide(submitting, empty, 3010, restarted = false))
        assertEquals(CONFLICT, recovery.decide(submitting, empty.copy(byId = sealed), 5000))
        assertEquals(CONFLICT, recovery.decide(submitting, waiting.copy(byId = null), 6000))
        val wrong = sealed.copy(id = 90)
        assertEquals(CONFLICT, recovery.decide(submitting, waiting.copy(byId = wrong, all = listOf(wrong)), 7000))
        val actual = empty.copy(installed = target)
        assertEquals(SAMPLE_AGAIN, recovery.decide(submitting, actual, 9000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(submitting, actual, 9999))
        assertEquals(FINISH, recovery.decide(submitting, actual, 10000))
    }

    @Test fun latePackageEvidenceDetectsTheSameConflictsAsTimelyRecovery() {
        val prior = original.copy(versionCode = 2)
        val higher = target.copy(versionCode = 5, versionName = "1.2.0")
        val conflicts = listOf(
            empty.copy(installed = original), // between the previous and target versions
            empty.copy(installed = prior.copy(versionCode = 1)),
            empty.copy(installed = prior.copy(sha256 = target.sha256)),
            empty.copy(installed = target.copy(sha256 = prior.sha256)),
            empty.copy(installed = target.copy(versionName = "other")),
            empty.copy(installed = higher, trustedSource = false),
            empty.copy(installed = higher.copy(signerSha256 = "0".repeat(64))),
        )
        for (id in listOf(null, task.installerId)) {
            val record = copying.copy(task = task.copy(previous = prior, installerId = id))
            for (snapshot in conflicts) {
                for (abandoned in listOf(false, true)) {
                    assertTrue(snapshot.conflicts(record, terminalFailure = abandoned))
                    assertEquals(CONFLICT, recovery.decide(record, snapshot, 1, terminalFailure = abandoned))
                }
            }
        }
    }

    @Test fun lateCompatibleOrMissingPackageCannotCountAsARecoverySample() {
        val higher = target.copy(versionCode = 5, versionName = "1.2.0")
        for (snapshot in listOf(empty.copy(trustedSource = false), empty.copy(installed = target, trustedSource = false),
            empty.copy(installed = higher), empty.copy(installed = null))) {
            assertEquals(WAIT, recovery.decide(copying, null, 3000))
            assertFalse(snapshot.conflicts(copying, terminalFailure = false))
            assertFalse(snapshot.conflicts(copying, terminalFailure = true))
            assertEquals(SAMPLE_AGAIN, recovery.decide(copying, empty, 5000))
            assertEquals(SAMPLE_AGAIN, recovery.decide(copying, empty, 5999))
            assertEquals(FINISH, recovery.decide(copying, empty, 6000))
        }
    }

    @Test fun failedCallbackCannotOverrideAnUnexpectedInstalledPackage() {
        for (other in listOf(target.copy(sha256 = original.sha256), target.copy(signerSha256 = "0".repeat(64)),
            original.copy(versionName = "0.0.1"), original.copy(versionCode = 2))) {
            assertEquals(CONFLICT, recovery.decide(presented, empty.copy(installed = other), 1, terminalFailure = true))
        }
        val repair = empty.copy(installed = target.copy(versionCode = 5, versionName = "1.1.1"))
        assertEquals(CONFLICT, recovery.decide(presented, repair.copy(trustedSource = false), 1000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(presented, repair, 3000))
        assertEquals(FINISH, recovery.decide(presented, repair, 4000))
        assertEquals(SAMPLE_AGAIN, recovery.decide(conflict, empty, 5000, terminalFailure = true))
        assertEquals(FINISH, recovery.decide(conflict, empty, 6000))
    }

    @Test fun callbackNeedsItsFullGenerationRandomTaskCallbackAndInstallerId() {
        val action = task.action(2)
        assertTrue(submitting.accepts(action, 91))
        assertTrue(presented.accepts(action, 91))
        assertFalse(submitting.accepts(action, 92))
        assertFalse(submitting.accepts(null, 91))
        assertFalse(submitting.accepts(task.copy(id = UUID.randomUUID().toString()).action(2), 91))
        assertFalse(submitting.accepts(task.copy(callback = UUID.randomUUID().toString()).action(2), 91))
        assertFalse(submitting.copy(generation = 3).accepts(action, 91))
        for (other in listOf(copying, idle, conflict)) assertFalse(other.accepts(action, 91))
    }

    @Test fun controlledRepairRequiresExactLegacyTargetNewerCodeAndTrustedInstallation() {
        val repair = InstallRepair(task.applicationId, task.source, task.manifest, task.target, 5)
        val installed = target.copy(versionCode = 5, versionName = "1.1.1", sha256 = "f".repeat(64))
        assertTrue(repair.permits(presented, installed, true))
        for (bad in listOf(idle, copying, conflict, presented.copy(task = task.copy(manifest = "9".repeat(64))),
            submittedElsewhere())) {
            assertFalse(repair.permits(bad, installed, true))
        }
        assertFalse(repair.permits(submitting, installed, false))
        assertFalse(repair.permits(submitting, installed.copy(signerSha256 = "f".repeat(64)), true))
        assertFalse(repair.copy(repairVersion = 4).permits(presented, target, true))
        assertFalse(repair.copy(target = target.copy(sha256 = "0".repeat(64))).permits(presented, installed, true))
    }

    private fun submittedElsewhere() = submitting.copy(task = task.copy(source = "https://another.invalid/api"))

    @Test fun diskEvidenceRejectsTruncationTamperingAndImpossibleTransitions() {
        for (record in listOf(idle, unrecordedId, copying, submitting, presented, conflict)) {
            val bytes = InstallCodec.encode(record)
            assertEquals(record, InstallCodec.decode(bytes))
            for (bad in listOf(bytes.dropLast(1).toByteArray(), bytes + 0, bytes.clone().apply { this[0] = 0 })) {
                assertThrows(IllegalArgumentException::class.java) { InstallCodec.decode(bad) }
            }
        }
        val edited = InstallCodec.encode(submitting).decodeToString().replace("COMMITTING", "PREPARING")
        assertThrows(IllegalArgumentException::class.java) { InstallCodec.decode(edited.toByteArray()) }
        for (bad in listOf(unrecordedId.copy(stage = COMMITTING), idle.copy(task = task),
            submitting.copy(task = null), submitting.copy(generation = -1), copying.copy(task = task.copy(session = "raw")))) {
            assertThrows(IllegalArgumentException::class.java) { InstallCodec.encode(bad) }
        }
    }
}
