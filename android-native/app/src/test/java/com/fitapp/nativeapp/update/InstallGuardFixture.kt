package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.AbandonedWorkoutUpload
import com.fitapp.nativeapp.BuildConfig
import com.fitapp.nativeapp.TrainingState
import com.fitapp.nativeapp.flush
import com.fitapp.nativeapp.json
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class InstallGuardFixture {
    @get:Rule val folder = TemporaryFolder()
    val original = InstalledApk(1, "0.1.1", "a".repeat(64), "b".repeat(64))
    // A future build must not accidentally take the approved-repair path.
    private val targetCode = maxOf(4L, BuildConfig.VERSION_CODE.toLong() + 1)
    val target = original.copy(versionCode = targetCode, versionName = "0.1.$targetCode", sha256 = "d".repeat(64))
    val task = InstallTask(
        UUID.randomUUID().toString(), UUID.randomUUID().toString(), "https://example.invalid/api",
        "e".repeat(64), "example.app", original, target, "f".repeat(64), 3, 1000, 71,
    )
    val preparing = InstallRecord(4, InstallStage.PREPARING, task)
    val idle = InstallRecord(preparing.generation, InstallStage.IDLE, null)
    private val unexpected = mutableListOf<String>()

    // InstallGuard catches failed system calls. Check the trace outside its runCatching.
    @After fun checkDeviceCalls() = assertEquals(emptyList<String>(), unexpected)

    abstract inner class TestDevice(initial: InstallRecord?, truncated: Boolean = false) : InstallDevice {
        private val file = folder.newFile().apply {
            if (initial != null) writeBytes(InstallCodec.encode(initial))
            if (truncated) writeBytes(InstallCodec.encode(preparing).dropLast(5).toByteArray())
        }
        val writes = mutableListOf<InstallRecord>()
        val lookups = mutableListOf<Int>()

        override val packageName = task.applicationId
        override fun readRecord(): InstallRecord? = try {
            InstallCodec.decode(file.readBytes())
        } catch (_: IllegalArgumentException) {
            null
        }

        override fun writeRecord(record: InstallRecord) {
            file.writeBytes(InstallCodec.encode(record))
            writes += record
        }

        fun sessions(
            record: InstallRecord?, terminalFailure: Boolean,
            all: List<OwnedSession> = emptyList(), byId: OwnedSession? = null,
        ) = SessionSnapshot.read(record, terminalFailure, all) { id ->
            lookups += id
            if (id != task.installerId) unexpected += "lookup $id"
            byId
        }

        // AndroidInstaller only reads the installed package after both session queries are empty.
        fun SessionSnapshot.withOriginal(record: InstallRecord?, trusted: Boolean = true): SessionSnapshot {
            if (all.isNotEmpty() || byId != null || record?.stage == InstallStage.IDLE) return this
            val needsSource = record?.task == null || record.stage == InstallStage.CONFLICT ||
                BuildConfig.VERSION_CODE.toLong() > record.task.target.versionCode
            return copy(installed = original, trustedSource = needsSource && trusted)
        }

        private fun forbidden(operation: String): Nothing {
            unexpected += operation
            error("Unexpected $operation")
        }

        override fun verifiedRepair(record: InstallRecord) = forbidden("repair")
        override suspend fun abandon(record: InstallRecord, expected: OwnedSession): AbandonResult = forbidden("abandon")
        override fun canInstall() = forbidden("permission")
        override fun settings() = forbidden("settings")
        override fun verify(file: File, update: UpdateManifest) = forbidden("verify")
        override fun installed() = forbidden("installed")
        override fun create(update: UpdateManifest) = forbidden("create")
        override suspend fun submit(
            record: InstallRecord, file: File, update: UpdateManifest,
            submission: InstallSubmission, authorize: suspend () -> Unit,
        ) = forbidden("submit")
    }

    inner class GuardRun<D : TestDevice>(private val test: TestScope, val device: D) {
        val guard = InstallGuard(device, true, test.backgroundScope, StandardTestDispatcher(test.testScheduler)) {
            test.currentTime
        }
        private val upload = AbandonedWorkoutUpload()
        val item = json("abandonedAt" to 2000L, "session" to json("startedAt" to 1000L))
        var queue = TrainingState(abandoned = listOf(item))
        var requests = 0
        var changes = 0

        suspend fun flush(onRequest: suspend () -> Unit = {}) = upload.flush(
            guard, isCurrent = { true }, read = { queue },
            post = {
                requests++
                assertSame(item, it)
                onRequest()
            },
            change = {
                changes++
                queue = it(queue)
            },
        )

        fun tick(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun checkAgain() {
            guard.recheck()
            test.runCurrent()
        }

        fun assertState(stage: InstallStage?, blocked: Boolean) {
            assertEquals(stage, device.readRecord()?.stage)
            assertEquals(blocked, guard.blocked)
            assertEquals(stage != InstallStage.IDLE, guard.pending)
        }
    }
}
