package com.fitapp.nativeapp.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateTrustTest {
    @get:Rule val folder = TemporaryFolder()

    private val policy = SignedVectors.policy()
    private val first = SignedVectors.first
    private val installed = InstalledApk(2, "1.0.0", "d".repeat(64), policy.signer)
    private fun store() = UpdateTrust(folder.root, policy) {}
    private fun file() = folder.root.listFiles()!!.single { it.name.startsWith("update-trust-") }

    @Test fun acceptanceSurvivesRestartWhileInvalidUpdatesDoNotAdvanceIt() {
        store().accept(first, installed, 10)
        val bytes = file().readBytes()
        for (bad in listOf(
            first.copy(sequence = 4),
            first.copy(sequence = 5, payloadSha256 = "f".repeat(64)),
            first.copy(sequence = 6, versionCode = 2, versionName = installed.versionName,
                apkBytes = 10, apkSha256 = installed.sha256),
            first.copy(sequence = 6, apkSha256 = "0".repeat(64)),
            first.copy(sequence = 6, notes = "更改过的说明"),
            first.copy(sequence = 6, versionCode = 4, versionName = first.versionName),
            first.copy(sequence = 6, signerSha256 = "a".repeat(63))
        )) {
            assertThrows(UpdateException::class.java) { store().accept(bad, installed, 10) }
            assertArrayEquals(bytes, file().readBytes())
        }

        val renewal = first.copy(sequence = 6, payloadSha256 = "e".repeat(64), keyId = "standby")
        store().accept(renewal, installed, 10)
        store().accept(renewal, installed, 10)
        store().requireCurrent(renewal)
        assertThrows(UpdateException::class.java) { store().requireCurrent(renewal.copy(applicationId = REPAIR9_ID)) }
        assertThrows(UpdateException::class.java) {
            store().requireCurrent(renewal.copy(apiOrigin = "https://127.0.0.1:8443"))
        }
        assertThrows(UpdateException::class.java) { store().requireCurrent(first) }
        assertThrows(UpdateException::class.java) { store().accept(first, installed, 10) }
    }

    @Test fun sameInstalledVersionRequiresMatchingNameDigestAndSize() {
        val current = InstalledApk(first.versionCode, first.versionName, first.apkSha256, policy.signer)
        val store = store()
        assertThrows(UpdateException::class.java) { store.accept(first, current, 1111) }
        assertThrows(UpdateException::class.java) {
            store.accept(first, current.copy(sha256 = "0".repeat(64)), first.apkBytes)
        }
        assertThrows(UpdateException::class.java) {
            store.accept(first, current.copy(versionName = "2.0.0"), first.apkBytes)
        }
        assertThrows(UpdateException::class.java) {
            store.accept(first.copy(versionCode = 4, versionName = "1.0.2"), current, first.apkBytes)
        }
        assertEquals(0, folder.root.listFiles()!!.size)
        store.accept(first, current, first.apkBytes)
        store.requireCurrent(first)
    }

    @Test fun migrationOnlyMatchesTheApprovedIdentityScopeAndCompleteRecord() = with(RepairFixture()) {
        val file = file(folder.root)
        val store = UpdateTrust(folder.root, policy, plan) {}
        assertThrows(UpdateException::class.java) { store.prepare(installed) }
        assertEquals(false, file.exists())
        for (original in listOf(normal, anomaly)) {
            val payload = requireNotNull(original.payload)
            for (rejected in listOf(
                original.copy(scope = "other"), original.copy(epoch = 3), original.copy(format = 2),
                original.copy(sequence = original.sequence - 1), original.copy(versionCode = 3),
                original.copy(completed = setOf(plan.id)), original.copy(completed = setOf("unknown")),
                original.copy(retired = setOf("unknown")), original.copy(payload = null),
                original.copy(payload = payload.copy(keyId = "unknown")),
                original.copy(payload = payload.copy(payloadSha256 = "0" + payload.payloadSha256.drop(1))),
                original.copy(payload = payload.copy(versionName = "0.1.1")),
                original.copy(payload = payload.copy(apkSha256 = "b".repeat(64))),
                original.copy(payload = payload.copy(apkBytes = 999)),
                original.copy(payload = payload.copy(sourceCommit = "d".repeat(40))),
                original.copy(payload = payload.copy(notesSha256 = "c".repeat(64)))
            )) {
                val old = record(rejected)
                file.writeBytes(old)
                assertThrows(UpdateException::class.java) { store.prepare(installed) }
                assertArrayEquals(old, file.readBytes())
            }
            file.writeBytes(record(original))
            for (wrong in listOf(installed.copy(versionCode = 4), installed.copy(versionName = "0.1.2"),
                installed.copy(signerSha256 = "e".repeat(64)), installed.copy(sha256 = payload.apkSha256))) {
                assertThrows(UpdateException::class.java) { store.prepare(wrong) }
            }
            // C, a final install recheck and a manifest arriving before preparation cannot repair A.
            assertThrows(UpdateException::class.java) { UpdateTrust(folder.root, policy) {}.prepare(installed) }
            assertThrows(UpdateException::class.java) { store.prepare(installed, allowMigration = false) }
            assertThrows(UpdateException::class.java) { store.accept(next, installed, 100) }
            assertArrayEquals(record(original), file.readBytes())
            store.prepare(installed)
            assertArrayEquals(record(migrated), file.readBytes())
        }
    }

    @Test fun rejectsUnknownHistoryAndInconsistentCompletedRecordsWithoutChangingThem() = with(RepairFixture()) {
        val file = file(folder.root)
        val store = UpdateTrust(folder.root, policy, plan) {}
        val payload = requireNotNull(accepted.payload)
        for (state in listOf(
            migrated.copy(sequence = 20), migrated.copy(sequence = 22), migrated.copy(versionCode = 4),
            migrated.copy(completed = setOf("wrong")), migrated.copy(completed = setOf(plan.id, "unknown")),
            migrated.copy(retired = emptySet()), migrated.copy(retired = plan.retired + "extra"),
            migrated.copy(retired = policy.keyIds), accepted.copy(sequence = 21), accepted.copy(versionCode = 3),
            accepted.copy(completed = emptySet()), accepted.copy(payload = payload.copy(keyId = "original")),
            accepted.copy(payload = payload.copy(versionName = installed.versionName)),
            accepted.copy(payload = payload.copy(apkSha256 = installed.sha256)),
            accepted.copy(payload = payload.copy(apkBytes = 0)),
            accepted.copy(payload = payload.copy(sourceCommit = "x")),
            accepted.copy(payload = payload.copy(notesSha256 = "")),
            accepted.copy(payload = payload.copy(payloadSha256 = plan.normal.payload.payloadSha256))
        )) {
            val old = record(state)
            file.writeBytes(old)
            assertThrows(UpdateException::class.java) { store.prepare(installed) }
            assertArrayEquals(old, file.readBytes())
        }
        file.writeBytes(record(migrated))
        store.accept(next, installed, 100)
        store.prepare(installed, allowMigration = false)
        store.requireCurrent(next)
        assertArrayEquals(record(accepted), file.readBytes())
    }

    @Test fun ordinaryHigherMarksAreRetainedWithoutWideningTheDeviceException() = with(RepairFixture()) {
        val higher = normal.copy(sequence = 25, versionCode = 6)
        val extended = plan.copy(normal = plan.normal.copy(sequence = 25, versionCode = 6))
        assertEquals(migrated.copy(sequence = 25, versionCode = 6), higher.migrate(extended))
        assertThrows(UpdateException::class.java) { extended.verify(policy, installed) }
        assertThrows(UpdateException::class.java) { higher.migrate(plan) }
        Unit
    }
}
