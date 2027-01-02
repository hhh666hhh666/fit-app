package com.fitapp.nativeapp.update

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException

class ApkVerificationTest {
    private val signer = "a".repeat(64)
    private val original = InstalledApk(2L, "1.0.0", "1".repeat(64), signer)
    private val target = UpdateManifest(
        "example.app", "key", 1, 10L, 3L, "1.1.0", 26, 1024L, "b".repeat(64), signer,
        "0".repeat(40), 1000L, 2000L, "测试更新", "c".repeat(64), "d".repeat(64), "https://example.invalid"
    )
    private val apk = ApkMetadata("example.app", 3L, "1.1.0", 26, false, false, listOf(signer))

    @Test fun shellOrUnknownInstallerIsLimitedToTheTwoExactDrillIds() {
        for (source in listOf(null, "com.android.shell")) {
            for (name in listOf("com.fitapp.nativeapp.updateTest", "com.fitapp.nativeapp.repair9.updateTest")) {
                assertTrue(trustedInstallSource(name, source) { false })
            }
            for (name in listOf("com.fitapp.nativeapp", "com.fitapp.nativeapp.d48.updateTest",
                "example.updateTest", "$REPAIR9_ID.updateTest")) {
                assertFalse(trustedInstallSource(name, source) { true })
            }
        }
        assertFalse(trustedInstallSource(REPAIR9_ID, UPDATE_TEST_ID) { false })
        assertTrue(trustedInstallSource(REPAIR9_ID, REPAIR9_ID) { false })
    }

    @Test fun trustedSingleCurrentSignerAndMatchingTargetAreRequired() {
        apk.verifyTarget(target, original, 26)
        for (bad in listOf(
            apk.copy(applicationId = "example.app.debug"), apk.copy(debuggable = true),
            apk.copy(split = true), apk.copy(signers = emptyList()),
            apk.copy(signers = listOf(signer, signer)), apk.copy(signers = listOf("0".repeat(64))),
            apk.copy(versionCode = 4), apk.copy(versionCode = (1L shl 32) + 3L),
            apk.copy(versionName = null), apk.copy(versionName = "1.1.1"), apk.copy(minSdk = 27),
        )) {
            assertThrows(IllegalArgumentException::class.java) { bad.verifyTarget(target, original, 34) }
        }
        assertThrows(IllegalArgumentException::class.java) { apk.verifyTarget(target, original, 25) }
        assertThrows(IllegalArgumentException::class.java) {
            apk.verifyTarget(target.copy(signerSha256 = "c".repeat(64)), original, 34)
        }
        assertThrows(IllegalArgumentException::class.java) {
            apk.verifyTarget(target, original.copy(versionCode = 3), 34)
        }
    }

    @Test fun copyRehashesActualOutputAndRejectsShortLongOrReplacedFiles() {
        val source = ByteArray(150_000) { it.toByte() }
        val size = source.size.toLong()
        val expected = apkDigest(source)
        val output = ByteArrayOutputStream()
        assertEquals(expected, digestApk(source.inputStream(), size, output))
        assertArrayEquals(source, output.toByteArray())
        val changed = source.clone().apply { this[lastIndex]++ }
        assertNotEquals(expected, digestApk(changed.inputStream(), size, ByteArrayOutputStream()))
        for (badSize in listOf(0L, size - 1, size + 1, MAX_APK_BYTES + 1)) {
            assertThrows(IllegalArgumentException::class.java) { digestApk(source.inputStream(), badSize) }
        }
    }

    @Test fun cancellationDuringCopyStopsBeforeWritingTheNextBlock() {
        val output = ByteArrayOutputStream()
        val bytes = ByteArray(256 * 1024)
        assertThrows(CancellationException::class.java) {
            digestApk(bytes.inputStream(), bytes.size.toLong(), output) {
                if (output.size() > 0) throw CancellationException()
            }
        }
        assertTrue(output.size() in 1 until bytes.size)
    }
}
