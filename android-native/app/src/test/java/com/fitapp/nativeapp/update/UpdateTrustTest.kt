package com.fitapp.nativeapp.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class UpdateTrustTest {
    @get:Rule val folder = TemporaryFolder()

    private val policy = SignedVectors.policy()
    private val first = SignedVectors.first
    private val installed = InstalledApk(2, "1.0.0", "d".repeat(64), policy.signer)
    private val repair = installed.copy(versionCode = 4, versionName = "1.0.2")
    private val replacement = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair().public.encoded
    private val successor = SignedVectors.policy(2, material = SignedVectors.keys.substringAfter(',') +
        ",replacement:" + Base64.getEncoder().encodeToString(replacement))
    private val high = first.copy(sequence = Long.MAX_VALUE, versionCode = 2_100_000_000,
        versionName = "100.0.0", payloadSha256 = "1".repeat(64))
    private val plan = TrustMigration(
        "fix1", policy.scope, 1, 2, repair.versionCode, setOf("sample"), setOf("standby", "replacement"),
        8, repair.versionCode, mapOf("sample" to setOf(high.payloadSha256)),
        setOf("sample"), 1L..20L, 1L..6L
    )
    private val next = first.copy(keyId = "standby", trustEpoch = 2, sequence = 9,
        versionCode = 5, versionName = "1.0.3", apkSha256 = "5".repeat(64), payloadSha256 = "2".repeat(64))

    private fun store(p: UpdatePolicy = policy, plans: List<TrustMigration> = emptyList()) =
        UpdateTrust(folder.root, p, plans) {}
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

    @Test fun migrationOnlyMatchesTheApprovedIdentityScopeAndAnomaly() {
        store().accept(high, installed, 10)
        val bytes = file().readBytes()
        val migration = store(successor, listOf(plan))
        assertThrows(UpdateException::class.java) { migration.prepare(installed) }
        assertThrows(UpdateException::class.java) { migration.prepare(repair.copy(signerSha256 = "f".repeat(64))) }
        for (unapproved in listOf(
            plan.copy(scope = "elsewhere"), plan.copy(exceptions = emptyMap()), plan.copy(retired = emptySet()),
            plan.copy(newEpoch = 1), plan.copy(versionFloor = 2), plan.copy(oldEpoch = 2)
        )) {
            assertThrows(UpdateException::class.java) { store(successor, listOf(unapproved)).prepare(repair) }
        }
        assertArrayEquals(bytes, file().readBytes())
        store().requireCurrent(high)
        file().writeBytes(bytes.copyOfRange(0, bytes.size - 1))
        assertThrows(UpdateException::class.java) { migration.prepare(repair) }
    }

    @Test fun interruptedRepairNeverRepeatsOrAffectsOtherOrigins() {
        store().accept(high, installed, 10)
        val old = file().readBytes()
        val other = SignedVectors.policy(url = "https://other.test.invalid")
        val unrelated = first.copy(apiOrigin = other.apiOrigin)
        store(other).accept(unrelated, installed, 10)
        folder.newFile("trust-interrupted.tmp").writeBytes(old.copyOf(100))
        store().requireCurrent(high)

        val plans = listOf(plan)
        val interrupted = UpdateTrust(folder.root, successor, plans) { throw IOException("power loss after rename") }
        assertThrows(IOException::class.java) { interrupted.prepare(repair) }
        val migrated = store(successor, plans)
        migrated.prepare(repair)
        assertThrows(UpdateException::class.java) { store().prepare(installed) }
        assertThrows(UpdateException::class.java) { migrated.accept(high, repair, 10) }
        assertThrows(UpdateException::class.java) { migrated.accept(next.copy(sequence = 8), repair, 10) }
        assertThrows(UpdateException::class.java) { migrated.accept(next.copy(keyId = "sample"), repair, 10) }
        assertThrows(UpdateException::class.java) {
            migrated.accept(next.copy(versionCode = 4, versionName = "1.0.2", apkSha256 = repair.sha256,
                apkBytes = 10), repair, 10)
        }
        migrated.accept(next, repair, 10)
        migrated.prepare(repair)
        migrated.requireCurrent(next)
        store(other).requireCurrent(unrelated)
    }

    @Test fun ordinaryRecordsKeepTheHigherSequenceAndVersionFloors() {
        store().accept(first.copy(sequence = 12, versionCode = 6, versionName = "1.0.4"), installed, 10)
        val migrated = store(successor, listOf(plan))
        migrated.prepare(repair)
        val future = next.copy(versionCode = 7, versionName = "1.0.5", sequence = 13)
        assertThrows(UpdateException::class.java) { migrated.accept(future.copy(sequence = 12), repair, 10) }
        assertThrows(UpdateException::class.java) { migrated.accept(future.copy(versionCode = 6), repair, 10) }
        migrated.accept(future, repair, 10)
    }
}
