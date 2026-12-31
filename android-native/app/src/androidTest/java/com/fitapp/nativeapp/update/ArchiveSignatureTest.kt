package com.fitapp.nativeapp.update

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ArchiveSignatureTest {
    @Suppress("DEPRECATION")
    @Test fun cachedApkHasTheSameCurrentSignerAsTheInstalledApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        val installed = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            requireNotNull(info.signingInfo).apkContentsSigners
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        val expected = apkDigest(requireNotNull(installed).single().toByteArray())
        val archive = File.createTempFile("archive-test-", ".apk", context.cacheDir)
        try {
            File(context.applicationInfo.sourceDir).inputStream().use { source ->
                archive.outputStream().use { source.copyTo(it) }
            }
            val metadata = archiveMetadata(pm, archive)
            assertEquals(context.packageName, metadata.applicationId)
            assertEquals(listOf(expected), metadata.signers)
        } finally {
            archive.delete()
        }
    }
}
