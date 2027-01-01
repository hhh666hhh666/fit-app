package com.fitapp.nativeapp.update

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** RFC 0007 T2 / T8. Sign only these synthetic vectors with per-test keys held in memory. */
class RepairVectorsTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Vector(
        val key: String = "current",
        val epoch: Int = 2,
        val sequence: Long = 22,
        val apk: Long = 4,
        val code: Long = apk
    ) {
        A("original", 1, 20, 2),
        X("fault", 1, Long.MAX_VALUE, 2),
        B(sequence = 21, apk = 3),
        C,
        OLD_EPOCH(epoch = 1),
        OLD_PRIMARY(key = "original"),
        OLD_STANDBY(key = "fault"),
        EQUAL_SEQUENCE(sequence = 21),
        SAME_INSTALLED(apk = 3),
        LOW_CODE(code = 2)
    }

    private val now = 1_800_000_000L
    private val signer = "f".repeat(64)
    private val oldIds = listOf("original", "fault")
    private val newIds = listOf("current", "standby")
    private val keys = (oldIds + newIds).associateWith {
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
    }
    private fun spki(id: String) = Base64.getEncoder().encodeToString(keys.getValue(id).public.encoded)
    private fun policy(epoch: Int, ids: List<String>) = UpdatePolicy(
        "com.fitapp.nativeapp.updateTest", "https://updates.test.invalid", epoch, signer,
        ids.joinToString(",") { "$it:${spki(it)}" }
    )
    private val old = policy(1, oldIds)
    private val current = policy(2, newIds)
    private fun installed(code: Long) =
        InstalledApk(code, "0.1.$code", apkDigest("apk-$code".toByteArray()), signer)
    private fun size(code: Long) = 1000L + code
    private val envelopes = mutableMapOf<Vector, WireObject>()

    // Cache the signed bytes so replay uses exactly the original envelope, including its signature.
    private fun envelope(vector: Vector): WireObject = envelopes.getOrPut(vector) {
        val apk = installed(vector.apk)
        val bytes = buildJsonObject {
            put("schema", 1)
            put("keyId", vector.key)
            put("applicationId", old.applicationId)
            put("channel", "stable")
            put("apiOrigin", old.apiOrigin)
            put("trustEpoch", vector.epoch)
            put("sequence", vector.sequence)
            put("versionCode", vector.code)
            put("versionName", apk.versionName)
            put("minSdk", 26)
            put("apkBytes", size(vector.apk))
            put("apkSha256", apk.sha256)
            put("signerSha256", signer)
            put("sourceCommit", "1".repeat(40))
            put("issuedAt", now)
            put("expiresAt", now + 7 * 86400)
            put("notes", "隔离测试")
        }.toString().toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.getValue(vector.key).private)
            update("fit-native-update-v1\u0000".toByteArray())
            update(bytes)
            sign()
        }
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val body = encoder.encodeToString(bytes)
        val sig = encoder.encodeToString(signature)
        WireObject.parse("""{"keyId":"${vector.key}","payload":"$body","signature":"$sig"}""".toByteArray())
    }

    private val a = old.verify(envelope(Vector.A), now)
    private val x = old.verify(envelope(Vector.X), now)
    private fun UpdateManifest.head() = RepairHead(sequence, versionCode, trustedPayload())
    private val plan = RepairPlan(
        1, "a".repeat(32), old.scope, signer, 1, 2, 3,
        oldIds.map { RetiredKey(it, apkDigest(keys.getValue(it).public.encoded)) },
        newIds.map { RepairKey(it, spki(it)) }, a.head(), x.head(), 21, 3
    )

    private fun seed(dir: File, anomalous: Boolean) {
        val trust = UpdateTrust(dir, old) {}
        trust.prepare(installed(2))
        trust.accept(a, installed(2), size(2))
        if (anomalous) trust.accept(x, installed(2), size(2))
        UpdateTrust(dir, old) {}.requireCurrent(if (anomalous) x else a)
    }

    private fun repair(dir: File) = UpdateTrust(dir, current, plan) {}.apply {
        prepare(installed(3))
    }

    private fun record(dir: File) = dir.listFiles()!!.single { it.name.startsWith("update-trust-") }.readBytes()

    @Test fun onlyTheAnomalousGroupStoresTheMaximumAndRejectsTheOriginalA() {
        val normal = folder.newFolder()
        val anomaly = folder.newFolder()
        seed(normal, false)
        val initial = record(normal)
        seed(anomaly, true)
        assertEquals(Long.MAX_VALUE, x.sequence)
        assertEquals(a.copy(keyId = x.keyId, sequence = x.sequence, payloadSha256 = x.payloadSha256,
            envelopeSha256 = x.envelopeSha256), x)
        val before = record(anomaly)
        val replay = old.verify(envelope(Vector.A), now)
        val reopened = UpdateTrust(anomaly, old) {}
        assertThrows(UpdateException::class.java) { reopened.accept(replay, installed(2), size(2)) }
        reopened.requireCurrent(x)
        assertArrayEquals(before, record(anomaly))
        UpdateTrust(normal, old) {}.accept(replay, installed(2), size(2))
        assertArrayEquals(initial, record(normal))
    }

    private fun rejectThenAcceptC(reject: (UpdateTrust) -> Unit) {
        val dir = folder.newFolder()
        seed(dir, true)
        val trust = repair(dir)
        val before = record(dir)
        reject(trust)
        assertArrayEquals(before, record(dir))
        val c = current.verify(envelope(Vector.C), now)
        trust.accept(c, installed(3), size(3))
        repair(dir).requireCurrent(c)
    }

    @Test fun originalXAndBReplaysDoNotChangeTheMigratedRecord() {
        rejectThenAcceptC {
            assertEquals(x, old.verify(envelope(Vector.X), now))
            assertThrows(UpdateException::class.java) { current.verify(envelope(Vector.X), now) }
        }
        rejectThenAcceptC { trust ->
            val b = current.verify(envelope(Vector.B), now)
            assertThrows(UpdateException::class.java) { trust.accept(b, installed(3), size(3)) }
        }
    }

    @Test fun policyRejectsOnlyTheWrongEpochOrRetiredSigningKey() {
        for (vector in listOf(Vector.OLD_EPOCH, Vector.OLD_PRIMARY, Vector.OLD_STANDBY)) {
            rejectThenAcceptC {
                // Change just the conflicting pin to independently verify signature, identity and time.
                val compatible = if (vector == Vector.OLD_EPOCH) policy(1, newIds)
                    else policy(2, listOf(vector.key, newIds.last()))
                val signed = envelope(vector)
                val verified = compatible.verify(signed, now)
                val c = current.verify(envelope(Vector.C), now)
                assertEquals(c.copy(keyId = vector.key, trustEpoch = vector.epoch,
                    payloadSha256 = verified.payloadSha256, envelopeSha256 = verified.envelopeSha256), verified)
                assertThrows(vector.name, UpdateException::class.java) { current.verify(signed, now) }
            }
        }
    }

    @Test fun trustRejectsEqualSequenceExactInstalledVersionAndLowCodeSeparately() {
        for (vector in listOf(Vector.EQUAL_SEQUENCE, Vector.SAME_INSTALLED, Vector.LOW_CODE)) {
            rejectThenAcceptC { trust ->
                val verified = current.verify(envelope(vector), now)
                val baseline = if (vector == Vector.SAME_INSTALLED) Vector.B else Vector.C
                val reference = current.verify(envelope(baseline), now)
                assertEquals(reference.copy(sequence = vector.sequence, versionCode = vector.code,
                    payloadSha256 = verified.payloadSha256, envelopeSha256 = verified.envelopeSha256), verified)
                // Isolate the installed-code rule from the repair floors on a fresh store.
                val clean = UpdateTrust(folder.newFolder(), current) {}
                if (vector == Vector.LOW_CODE) {
                    assertThrows(UpdateException::class.java) { clean.accept(verified, installed(3), size(3)) }
                    clean.accept(reference, installed(3), size(3))
                } else {
                    clean.accept(verified, installed(3), size(3))
                    clean.requireCurrent(verified)
                }
                assertThrows(vector.name, UpdateException::class.java) {
                    trust.accept(verified, installed(3), size(3))
                }
            }
        }
    }

    @Test fun bothGroupsRespectAutomaticIntervalsPromptOnceAndReopenCWithoutAPlan() {
        for (anomalous in listOf(false, true)) {
            val dir = folder.newFolder()
            val prefs = mutableMapOf<String, String>()
            fun checks(epoch: Int) = UpdateChecks({ prefs[it].orEmpty() }, { k, v -> prefs[k] = v }, epoch)
            val start = now * 1000
            val original = checks(1)
            val first = requireNotNull(original.begin(1, false, start))
            seed(dir, anomalous)
            assertTrue(original.finish(first, 1, true, start))
            val trust = repair(dir)
            val repaired = checks(2)
            assertNull(repaired.begin(1, false, start + DAY_MS - 1))
            val offline = requireNotNull(repaired.begin(1, false, start + DAY_MS))
            assertTrue(repaired.finish(offline, 1, false, start + DAY_MS))
            val retry = start + DAY_MS + 30 * 60_000
            assertNull(repaired.begin(1, false, retry - 1))
            val request = requireNotNull(repaired.begin(1, false, retry))
            val c = current.verify(envelope(Vector.C), retry / 1000)
            trust.prepare(installed(3))
            trust.accept(c, installed(3), size(3))
            assertTrue(repaired.finish(request, 1, true, retry))
            assertTrue(repaired.unseen(c.versionCode))
            repaired.shown(c.versionCode)
            assertFalse(checks(2).unseen(c.versionCode))
            val reopened = UpdateTrust(dir, current) {}
            reopened.prepare(installed(4))
            reopened.accept(current.verify(envelope(Vector.C), retry / 1000), installed(4), size(4))
            reopened.requireCurrent(c)
        }
    }
}
