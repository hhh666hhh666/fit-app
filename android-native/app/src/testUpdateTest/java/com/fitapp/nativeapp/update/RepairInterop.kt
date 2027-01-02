package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import java.io.File
import java.nio.file.Files
import java.util.Properties

private data class Release(
    val policy: UpdatePolicy,
    val manifest: UpdateManifest,
    val installed: InstalledApk,
    val plan: RepairPlan?,
)

// The drill independently checks each signed APK's certificate, manifest and DEX constants.
// Here the client reads the original envelopes and the plan from the APK, never a rebuilt fixture.
fun main(args: Array<String>) {
    val inputs = File(args.single())
    val now = System.currentTimeMillis() / 1000
    fun policy(name: String): UpdatePolicy {
        val pins = Properties()
        inputs.resolve("$name.properties").inputStream().use { pins.load(it) }
        return UpdatePolicy(BuildConfig.APPLICATION_ID, pins.getProperty("apiOrigin"),
            pins.getProperty("trustEpoch").toInt(), pins.getProperty("signerSha256"), pins.getProperty("manifestKeys"))
    }
    fun envelope(role: String) = WireObject.parse(inputs.resolve("$role.json").readBytes())
    fun release(role: String, policy: UpdatePolicy, sequence: Long): Release {
        val apk = inputs.resolve("$role.apk")
        val manifest = policy.verify(envelope(role), now)
        assertEquals(sequence, manifest.sequence)
        assertEquals(manifest.apkBytes, apk.length())
        val digest = apk.inputStream().use { digestApk(it, manifest.apkBytes) }
        assertEquals(manifest.apkSha256, digest)
        val installed = InstalledApk(manifest.versionCode, manifest.versionName, digest, policy.signer)
        val planHash = if (role == "B") inputs.resolve("B.sha256").readText() else ""
        val plan = installedRepair(apk, role, planHash, policy, installed)
        assertEquals(role == "B", plan != null)
        // C's checked build constants are the same registered values for all three roles.
        val build = HttpsBuild(BuildConfig.APPLICATION_ID, BuildConfig.BUILD_TYPE, role,
            BuildConfig.UPDATE_HTTPS_SHA256, BuildConfig.UPDATE_HTTPS_ROUND)
        val bytes = build.asset(manifest.applicationId, apk)
        if (bytes != null) {
            build.open(bytes, policy, installed).use {
                check(it.business !== it.updates)
            }
        }
        return Release(policy, manifest, installed, plan)
    }

    val old = policy("old")
    val current = policy("current")
    val a = release("A", old, 20)
    val b = release("B", current, 21)
    val c = release("C", current, 22)
    val fault = envelope("X")
    val x = old.verify(fault, now)
    assertEquals(Long.MAX_VALUE, x.sequence)
    assertThrows(UpdateException::class.java) { current.verify(fault, now) }
    for (anomaly in listOf(false, true)) {
        val data = Files.createTempDirectory("fit-repair-trust-").toFile()
        try {
            exercise(data, a, b, c, if (anomaly) x else null)
            val start = if (anomaly) "X" else "A"
            println("Kotlin interop OK from $start: migrated once, reopened B, rejected floor, accepted C")
        } finally {
            check(data.deleteRecursively())
        }
    }
}

private fun exercise(data: File, a: Release, b: Release, c: Release, x: UpdateManifest?) {
    val events = mutableListOf<String>()
    // Reopen the same on-disk state on each launch. Android's directory fsync is unavailable on the JVM.
    fun launch(release: Release) = with(release) {
        UpdateTrust(data, policy, plan, observe = { event, _ -> events.add(event) }, syncDirectory = {})
            .also { it.prepare(installed) }
    }
    val original = launch(a)
    original.accept(a.manifest, a.installed, a.manifest.apkBytes)
    if (x != null) {
        original.accept(x, a.installed, a.manifest.apkBytes)
        assertThrows(UpdateException::class.java) { original.accept(a.manifest, a.installed, a.manifest.apkBytes) }
    }
    launch(a).requireCurrent(x ?: a.manifest)
    launch(b)
    val restarted = launch(b)
    assertThrows(UpdateException::class.java) { restarted.accept(b.manifest, b.installed, b.manifest.apkBytes) }
    restarted.accept(c.manifest, b.installed, b.manifest.apkBytes)
    launch(b).requireCurrent(c.manifest)
    val successor = launch(c)
    successor.requireCurrent(c.manifest)
    successor.accept(c.manifest, c.installed, c.manifest.apkBytes)
    assertEquals(1, events.count { it == "migrated" })
}
