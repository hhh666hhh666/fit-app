package com.fitapp.nativeapp.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
internal class RepairRecoveryTest : InstallGuardFixture() {
    private val fixture = RepairFixture()
    private val events = mutableListOf<Pair<String, String>>()
    private val observe: (String, String) -> Unit = { event, digest -> events.add(event to digest) }
    private var requests = 0
    private val network = UpdateNetwork(fixture.policy, updateHttp.newBuilder().addInterceptor { chain ->
        requests++
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").header("Content-Type", "application/json")
            .body("""{"code":0}""".toResponseBody()).build()
    }.build()) { events.add(it to fixture.installed.sha256) }

    private inner class Device(record: InstallRecord? = idle) : TestDevice(record) {
        var wait: CompletableDeferred<Unit>? = null
        var live = false
        override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean): SessionSnapshot {
            wait?.await()
            val active = if (live) listOf(OwnedSession(71, owned = true, sealed = false)) else emptyList()
            return sessions(record, terminalFailure, active)
        }
    }

    private suspend fun check(guard: InstallGuard, store: UpdateTrust): Result<Unit> = runCatching {
        guard.prepareRepair(null) { store.prepare(fixture.installed) }
        assertNull(network.manifest("sample"))
    }

    private val staged = preparing.copy(task = task.copy(
        source = fixture.policy.apiOrigin + "/api", applicationId = fixture.policy.applicationId,
        previous = fixture.installed, manifest = fixture.next.envelopeSha256, sequence = fixture.next.sequence,
        target = with(fixture.next) { InstalledApk(versionCode, versionName, apkSha256, signerSha256) }
    ))
    private val own = OwnedSession(71, owned = true, sealed = false, committed = false)

    private suspend fun TestScope.finalCheck(
        supplied: InstallRecord = staged,
        journal: InstallRecord = staged,
        listed: List<OwnedSession> = listOf(own),
        lookup: OwnedSession? = listed.singleOrNull(),
        locked: Boolean = true,
        writing: Boolean = true,
    ): Result<Unit> {
        val device = object : TestDevice(journal) {
            override suspend fun snapshot(record: InstallRecord?, terminalFailure: Boolean) =
                sessions(record, terminalFailure, listed, lookup)
        }
        val guard = GuardRun(this, device).guard
        runCurrent()
        // The JVM has no foreground Activity. Recreate only the lock and writer held by install()
        // during its final callback. Exercise the real journal, session and trust checks below.
        fun field(name: String) = InstallGuard::class.java.getDeclaredField(name).apply { isAccessible = true }
        val serial = field("serial").get(guard) as Mutex
        val writer = Job()
        if (writing) field("submission").set(guard, InstallSubmission(writer))
        if (locked) assertTrue(serial.tryLock())
        try {
            return runCatching {
                guard.prepareRepair(supplied) {
                    UpdateTrust(folder.root, fixture.policy, fixture.plan, observe) {}
                        .prepare(fixture.installed, allowMigration = false)
                }
                assertNull(network.manifest("sample"))
            }
        } finally {
            if (locked) serial.unlock()
            writer.complete()
        }
    }

    @Test fun finalCheckRequiresAnActiveWriterAndItsExactPreparingRecordAndCannotMigrate() = runTest {
        with(fixture) {
            val file = file(folder.root)
            file.writeBytes(record(accepted))
            val committing = staged.copy(stage = InstallStage.COMMITTING)
            val rejected = listOf(
                finalCheck(locked = false), finalCheck(writing = false),
                finalCheck(supplied = staged.copy(generation = staged.generation + 1)),
                finalCheck(supplied = staged.copy(task = staged.task!!.copy(installerId = 72))),
                finalCheck(supplied = committing, journal = committing)
            )
            rejected.forEach { assertTrue(it.exceptionOrNull() is UpdateException) }
            assertArrayEquals(record(accepted), file.readBytes())
            file.writeBytes(record(anomaly))
            assertTrue(finalCheck().exceptionOrNull() is UpdateException)
            assertArrayEquals(record(anomaly), file.readBytes())
            assertTrue(events.isEmpty())
            assertEquals(0, requests)
        }
    }

    @Test fun finalCheckOnlyRevalidatesOneOwnedOpenSessionConfirmedByBothSystemReads() = runTest {
        with(fixture) {
            val file = file(folder.root)
            file.writeBytes(record(accepted))
            val other = own.copy(id = 72)
            for (rejected in listOf(
                finalCheck(listed = emptyList()), finalCheck(listed = listOf(other)),
                finalCheck(listed = listOf(own, other)), finalCheck(lookup = null), finalCheck(lookup = other),
                finalCheck(listed = listOf(own.copy(owned = false))),
                finalCheck(listed = listOf(own.copy(sealed = true))),
                finalCheck(listed = listOf(own.copy(committed = true)))
            )) assertTrue(rejected.exceptionOrNull() is UpdateException)
            assertTrue(events.isEmpty())
            assertEquals(0, requests)
            finalCheck().getOrThrow()
            finalCheck(listed = listOf(own.copy(committed = null))).getOrThrow() // API 26–28
            assertEquals(2, requests)
            assertEquals(List(2) { listOf("retained", "synced", "manifest") }.flatten(), events.map { it.first })
            assertArrayEquals(record(accepted), file.readBytes())
        }
    }

    @Test fun journalAndSystemMustBothBeIdleBeforeTheFirstWrite() = runTest {
        with(fixture) {
            val file = file(folder.root)
            file.writeBytes(record(normal))
            val store = UpdateTrust(folder.root, policy, plan, observe) {}
            for (journal in listOf(null, preparing, preparing.copy(stage = InstallStage.COMMITTING),
                preparing.copy(stage = InstallStage.CONFLICT), idle)) {
                val device = Device(journal).apply { live = journal == idle }
                val run = GuardRun(this@runTest, device)
                runCurrent()
                assertTrue(check(run.guard, store).isFailure)
                assertArrayEquals(record(normal), file.readBytes())
            }
            assertEquals(0, requests)
            assertTrue(events.isEmpty())
        }
    }

    @Test fun missingCorruptOrAmbiguousOfficialRecordNeverFallsBackToTemporaryFiles() = with(fixture) {
        val file = file(folder.root)
        val leftover = folder.newFile("trust-interrupted.tmp").apply { writeBytes(record(anomaly)) }
        val store = UpdateTrust(folder.root, policy, plan, observe) {}
        assertThrows(UpdateException::class.java) { store.prepare(installed) }
        assertFalse(file.exists())
        val old = Json.encodeToString(normal)
        val repaired = Json.encodeToString(migrated)
        for (bytes in listOf(
            record(anomaly).copyOf(100), record(normal).apply { this[1] = 0 },
            record(old.replaceFirst("{", """{"epoch":1,""")), record(old + " "),
            record(repaired.replace(plan.id, plan.id + "\",\"" + plan.id)),
            record(repaired.replace("original", "original\",\"original"))
        )) {
            file.writeBytes(bytes)
            assertThrows(UpdateException::class.java) { store.prepare(installed) }
            assertArrayEquals(bytes, file.readBytes())
        }
        assertArrayEquals(record(anomaly), leftover.readBytes())
        assertTrue(events.isNotEmpty() && events.all { it.first == "stale-temp" })
    }

    @Test fun failuresBeforeRenameLeaveOnlyTheOldRecordAndNeverTouchOtherFiles() = with(fixture) {
        val file = file(folder.root)
        val other = SignedVectors.policy(url = "https://other.test.invalid")
        val otherManifest = SignedVectors.first.copy(apiOrigin = other.apiOrigin)
        val otherStore = UpdateTrust(folder.root, other) {}
        otherStore.accept(otherManifest, InstalledApk(2, "1.0.0", installed.sha256, other.signer), 10)
        val draft = folder.newFile("draft").apply { writeText("unsent") }
        val stale = folder.newFile("trust-previous.tmp").apply { writeBytes(record(anomaly)) }
        file.writeBytes(record(normal))
        for (point in listOf("disk full", "file sync", "interruption after file sync")) {
            val store = UpdateTrust(folder.root, policy, plan, observe, syncFile = { output ->
                if (point == "disk full") output.channel.truncate(30)
                if (point == "interruption after file sync") output.fd.sync()
                throw IOException(point)
            }) { fail("rename should not have happened") }
            assertThrows(IOException::class.java) { store.prepare(installed) }
            assertArrayEquals(record(normal), file.readBytes())
        }
        repeat(3) { UpdateTrust(folder.root, policy, plan, observe) {}.prepare(installed) }
        assertEquals(1, events.count { it.first == "migrated" })
        assertArrayEquals(record(migrated), file.readBytes())
        assertArrayEquals(record(anomaly), stale.readBytes())
        assertEquals("unsent", draft.readText())
        otherStore.requireCurrent(otherManifest)
    }

    @Test fun failedDirectorySyncBlocksTheWholeQueueAndRechecksTheVisibleRenameUntilDurable() = runTest {
        with(fixture) {
            val file = file(folder.root)
            file.writeBytes(record(anomaly))
            var writes = 0
            var syncs = 0
            fun store() = UpdateTrust(folder.root, policy, plan, observe, syncFile = {
                it.fd.sync()
                writes++
            }) {
                syncs++
                if (syncs <= 3) throw IOException("directory sync")
            }
            val device = Device()
            val process = GuardRun(this@runTest, device)
            runCurrent()
            val first = store()
            val wait = CompletableDeferred<Unit>()
            device.wait = wait
            val pending = List(3) { async { check(process.guard, first) } }
            runCurrent()
            wait.complete(Unit)
            pending.forEach { assertTrue(it.await().isFailure) }
            assertEquals(1, syncs)
            assertArrayEquals(record(migrated), file.readBytes())
            assertTrue(check(process.guard, first).isFailure)
            val restarted = GuardRun(this@runTest, Device())
            runCurrent()
            assertTrue(check(restarted.guard, store()).isFailure)
            assertEquals(0, requests)
            assertTrue(check(restarted.guard, store()).isSuccess)
            assertTrue(check(restarted.guard, store()).isSuccess)
            assertEquals(2, requests)
            assertEquals(1, writes)
            assertEquals(5, syncs)
            assertEquals(listOf("migrated", "retained", "retained", "retained", "synced", "manifest",
                "retained", "synced", "manifest"), events.map { it.first })
            for ((event, digest) in events) {
                assertEquals(if (event == "manifest") installed.sha256 else apkDigest(record(migrated)), digest)
            }
        }
    }

    @Test fun readbackDriftEvenToAValidHigherStateStopsThisAttemptWithoutRepeatingMigration() = runTest {
        with(fixture) {
            val file = file(folder.root)
            file.writeBytes(record(normal))
            val run = GuardRun(this@runTest, Device())
            runCurrent()
            val interrupted = UpdateTrust(folder.root, policy, plan, observe) { file.writeBytes(record(accepted)) }
            assertTrue(check(run.guard, interrupted).isFailure)
            assertEquals(0, requests)
            val recovered = UpdateTrust(folder.root, policy, plan, observe) {}
            assertTrue(check(run.guard, recovered).isSuccess)
            assertEquals(1, requests)
            assertEquals(listOf("migrated", "retained", "synced", "manifest"), events.map { it.first })
            assertArrayEquals(record(accepted), file.readBytes())
        }
    }
}
