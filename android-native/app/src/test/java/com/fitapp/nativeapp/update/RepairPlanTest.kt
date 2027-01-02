package com.fitapp.nativeapp.update

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RepairPlanTest {
    @get:Rule val folder = TemporaryFolder()
    private val fixture = RepairFixture()
    private val plan = fixture.plan
    private val json = Json.encodeToString(plan)
    private val bytes = json.toByteArray()
    private val path = "assets/repair-plan.json"
    private fun apk(content: ByteArray, vararg paths: String) = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for (path in paths) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content)
                zip.closeEntry()
            }
        }
    }

    private fun read(content: ByteArray, digest: String = apkDigest(content)) =
        installedRepair(apk(content, path), "B", digest, fixture.policy, fixture.installed)

    @Test fun bCannotImportPlansOrHistoryFromTheOtherIdAtTheSameOrigin() {
        val origin = "https://127.0.0.1:8443"
        val legacy = SignedVectors.policy(2, origin)
        val r9 = SignedVectors.policy(2, origin, applicationId = REPAIR9_ID)
        for ((policy, other) in listOf(r9 to legacy, legacy to r9)) {
            val own = plan.copy(scope = policy.scope)
            val foreign = plan.copy(scope = other.scope)
            own.verify(policy, fixture.installed)
            assertThrows(UpdateException::class.java) { foreign.verify(policy, fixture.installed) }
            val head = fixture.normal.copy(scope = policy.scope)
            assertEquals(policy.scope, head.migrate(own).scope)
            assertThrows(UpdateException::class.java) { head.copy(scope = other.scope).migrate(own) }
        }
        assertThrows(UpdateException::class.java) {
            installedRepair(apk(bytes), "", "", r9, fixture.installed)
        }
    }

    @Test fun onlyTheExactRoleIdentityAndSingleInstalledAssetCanEnableRepair() {
        val clean = apk(bytes)
        val withPlan = apk(bytes, path)
        val hash = apkDigest(bytes)
        val policy = fixture.policy
        val installed = fixture.installed
        assertEquals(plan, read(bytes))
        assertNull(installedRepair(clean, "", "", policy, installed))
        for ((role, code, pins) in listOf(Triple("A", 2L, SignedVectors.policy()), Triple("C", 4L, policy))) {
            val current = installed.copy(versionName = "0.1.$code", versionCode = code)
            assertNull(installedRepair(clean, role, "", pins, current))
            assertThrows(UpdateException::class.java) { installedRepair(withPlan, role, "", pins, current) }
            assertThrows(UpdateException::class.java) { installedRepair(withPlan, role, hash, pins, current) }
        }
        for (role in listOf("", "a", "C", "A", "unknown")) {
            assertThrows(UpdateException::class.java) { installedRepair(withPlan, role, hash, policy, installed) }
        }
        for (invalid in listOf(clean, apk(bytes, "repair-plan.json"),
            apk(bytes, path, "assets/extra/repair-plan.json"), apk(bytes, path, path.uppercase()))) {
            assertThrows(UpdateException::class.java) { installedRepair(invalid, "B", hash, policy, installed) }
        }
        for (digest in listOf("", "0".repeat(64), hash.uppercase())) {
            assertThrows(UpdateException::class.java) { read(bytes, digest) }
        }
        val swapped = SignedVectors.policy(2, material = SignedVectors.keys.split(',').reversed().joinToString(","))
        assertThrows(UpdateException::class.java) { installedRepair(withPlan, "B", hash, swapped, installed) }
    }

    @Test fun evenWithMatchingDigestOnlyOneCompactOrderedUtf8EncodingIsAccepted() {
        val malformed = listOf(
            json + "\n", json + "{}", json.replaceFirst("{", """{"schema":1,"""),
            json.replaceFirst("{", """{"extra":0,"""),
            json.replace("\"schema\":1,", ""),
            json.replace("\"schema\":1", "\"schema\":\"1\""),
            json.replace("9223372036854775807", "9223372036854775808"),
            json.replace("9223372036854775807", "9.223e18"),
            json.replace("\"sequence\":20", "\"sequence\":1,\"sequence\":20"),
            json.replace("\"sequence\":20,\"versionCode\":2", "\"versionCode\":2,\"sequence\":20")
        ).map { it.toByteArray() } + listOf(
            byteArrayOf(), bytes + ByteArray(16385 - bytes.size),
            bytes.copyOf().apply { this[json.indexOf(plan.id)] = 0x80.toByte() }
        )
        for (invalid in malformed) assertThrows(UpdateException::class.java) { read(invalid) }
        assertEquals(plan, read(bytes))
    }

    @Test fun keysRecordsAndFloorsAreFixedEvenWhenEachChangeHasItsOwnDigest() {
        val old = plan.oldKeys
        val new = plan.newKeys
        val reused = apkDigest(Base64.getDecoder().decode(new.first().spki))
        val fault = plan.anomaly.payload
        val original = plan.normal.payload
        for (invalid in listOf(
            plan.copy(schema = 2), plan.copy(id = "bad"), plan.copy(scope = plan.scope + "/"),
            plan.copy(signerSha256 = "b".repeat(64)), plan.copy(oldEpoch = 2), plan.copy(newEpoch = 3),
            plan.copy(repairVersion = 4), plan.copy(sequenceFloor = 20), plan.copy(versionFloor = 2),
            plan.copy(oldKeys = old.reversed()), plan.copy(oldKeys = old.take(1)), plan.copy(newKeys = new.reversed()),
            plan.copy(oldKeys = listOf(old.first().copy(spkiSha256 = reused), old.last())),
            plan.copy(oldKeys = listOf(old.first().copy(spkiSha256 = old.last().spkiSha256), old.last())),
            plan.copy(newKeys = listOf(new.first().copy(spki = new.last().spki), new.last())),
            plan.copy(normal = plan.normal.copy(sequence = 19)), plan.copy(normal = plan.anomaly),
            plan.copy(anomaly = plan.anomaly.copy(sequence = 21)), plan.copy(anomaly = plan.normal),
            plan.copy(anomaly = plan.anomaly.copy(payload = fault.copy(payloadSha256 = original.payloadSha256))),
            plan.copy(anomaly = plan.anomaly.copy(payload = fault.copy(apkBytes = original.apkBytes + 1))),
            plan.copy(normal = plan.normal.copy(payload = original.copy(sourceCommit = "x")))
        )) {
            assertThrows(UpdateException::class.java) { read(Json.encodeToString(invalid).toByteArray()) }
        }
    }
}
