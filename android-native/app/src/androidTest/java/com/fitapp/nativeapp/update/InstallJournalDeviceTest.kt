package com.fitapp.nativeapp.update

import android.content.pm.PackageManager
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import com.fitapp.nativeapp.BuildConfig
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class InstallJournalDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun newReaderRecoversLastSyncedGenerationAndRejectsDamagedEvidence() {
        val folder = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "install-test-").toFile()
        try {
            val initial = InstallRecord(0L, InstallStage.IDLE, null)
            val settled = initial.copy(generation = 9L)
            assertNull(InstallJournal(folder).read())
            InstallJournal(folder).write(initial)
            val base = File(folder, "native-install")
            val file = AtomicFile(base)
            val interrupted = file.startWrite()
            interrupted.write(InstallCodec.encode(settled), 0, 12)
            file.failWrite(interrupted)
            assertEquals(initial, InstallJournal(folder).read())
            InstallJournal(folder).write(settled)
            assertEquals(settled, InstallJournal(folder).read())
            base.writeBytes(byteArrayOf(1, 2))
            assertNull(InstallJournal(folder).read())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun ordinaryDevelopmentBuildsHaveNoInstallPermissionOrReceiver() {
        val info = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS)
        val updateVariant = BuildConfig.BUILD_TYPE in setOf("release", "updateTest")
        assertEquals(updateVariant, android.Manifest.permission.REQUEST_INSTALL_PACKAGES in info.requestedPermissions.orEmpty())
        val receivers = info.receivers.orEmpty().filter { it.name == InstallReceiver::class.java.name }
        assertEquals(if (updateVariant) 1 else 0, receivers.size)
        assertFalse(receivers.any { it.exported })
    }
}
