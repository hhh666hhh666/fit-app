package com.fitapp.nativeapp.update

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

internal class RepairFixture {
    val policy = SignedVectors.policy(2)
    val installed = InstalledApk(3, "0.1.3", "d".repeat(64), policy.signer)
    val next = SignedVectors.first.copy(trustEpoch = 2, sequence = 22, versionCode = 4, versionName = "0.1.4")
    private val original = TrustedPayload("original", "1".repeat(64), "0.1.2", "6".repeat(64),
        1000, "5".repeat(40), "8".repeat(64))
    val plan = RepairPlan(
        1, "b".repeat(32), policy.scope, policy.signer, 1, 2, 3,
        listOf(RetiredKey("original", "2".repeat(64)), RetiredKey("fault", "3".repeat(64))),
        SignedVectors.keys.split(',').map { RepairKey(it.substringBefore(':'), it.substringAfter(':')) },
        RepairHead(20, 2, original),
        RepairHead(Long.MAX_VALUE, 2, original.copy(keyId = "fault", payloadSha256 = "4".repeat(64))),
        21, 3
    )
    val normal = TrustState(1, policy.scope, 1, 20, 2, original, emptySet(), emptySet())
    val anomaly = normal.copy(sequence = Long.MAX_VALUE, payload = plan.anomaly.payload)
    val migrated = TrustState(1, policy.scope, 2, 21, 3, null, plan.retired, setOf(plan.id))
    val accepted = migrated.copy(sequence = next.sequence, versionCode = next.versionCode, payload = next.trustedPayload())

    fun file(directory: File) = File(directory, "update-trust-" + apkDigest(policy.scope.toByteArray()))

    fun record(json: String) = (apkDigest(json.toByteArray()) + "\n" + json).toByteArray()
    fun record(state: TrustState) = record(Json.encodeToString(state))
}
