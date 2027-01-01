package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.ApiError
import com.fitapp.nativeapp.Transport
import com.fitapp.nativeapp.startTestApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val path = "assets/isolated-https.json"
private fun archive(file: File, content: ByteArray, vararg names: String) = file.apply {
    ZipOutputStream(outputStream()).use { zip ->
        for (name in names) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content)
            zip.closeEntry()
        }
    }
}

class IsolatedHttpsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyOneBoundedAssetAtTheExactPath() {
        val bytes = ByteArray(HTTPS_LIMIT)
        fun apk(vararg names: String) = archive(folder.newFile(), bytes, *names)
        assertNull(httpsAsset(apk("assets/native-update.json")))
        assertArrayEquals(bytes, httpsAsset(apk(path)))
        for (name in listOf(path.uppercase(), "isolated-https.json", "assets/extra/isolated-https.json",
            "assets\\isolated-https.json", "$path/")) {
            assertThrows(Exception::class.java) { httpsAsset(apk(name)) }
            assertThrows(Exception::class.java) { httpsAsset(apk(path, name)) }
        }
        for (bad in listOf(byteArrayOf(), ByteArray(HTTPS_LIMIT + 1))) {
            assertThrows(Exception::class.java) { httpsAsset(archive(folder.newFile(), bad, path)) }
        }
    }

    @Test fun failedConfigurationIsLazyAndNeverFallsBackToOrdinaryBusinessOrPictureTraffic() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"code":0}"""))
            var read = false
            val transport = Transport(server.startTestApi(), https = {
                read = true
                throw ApiError(-2, "已停止联网")
            })
            assertFalse(read)
            val file = folder.newFile()
            assertThrows(ApiError::class.java) {
                runBlocking { transport.execute("sample", "GET", "/account", null, "") }
            }
            assertThrows(ApiError::class.java) {
                runBlocking { transport.download("sample", "/image", file) }
            }
            assertEquals(0, server.requestCount)
            assertEquals(0L, file.length())
        }
    }
}

// Called by HttpsInteropKt using the public descriptions generated for this run.
// No certificate, keystore, or time-dependent test vector is stored in the source tree.
internal fun verifyHttpsInputs(directory: File) {
    val bytes = File(directory, "main.json").readBytes()
    val text = bytes.decodeToString()
    val data = WireObject.parse(bytes)
    val other = WireObject.parse(File(directory, "other.json").readBytes())
    val digest = apkDigest(bytes)
    val round = data.string("roundId")
    val origin = data.string("apiOrigin")
    val start = data.number("notBefore")
    val end = data.number("notAfter")
    val leaf = data.string("leafDer")
    val ca = data.string("caDer")
    val caSha = data.string("caSha256")
    val leafSha = data.string("leafSha256")
    val expected = IsolatedCertificates.parse(bytes, digest, round, origin)
    val raw = Base64.getDecoder().decode(leaf)
    val bad = listOf(
        text + "\n", text + "{}", " $text", text.replaceFirst("{", """{"schema":1,"""),
        text.replaceFirst("{", """{"extra":0,"""), text.replace("\"schema\":1,", ""),
        text.replace("\"schema\":1", "\"schema\":\"1\""),
        text.replace("\"schema\":1", "\"schema\":1.0"), text.replace("schema", "\\u0073chema"),
        text.replace("1,\"roundId\":\"$round\"", "1").replaceFirst("{", """{"roundId":"$round","""),
        text.replace("updateTest", "debug"), text.replace("stable", "other"),
        text.replace(":", ": "), text.replace(leafSha, caSha), text.replace(caSha, leafSha),
        text.replace(leaf, "$leaf="), text.replace(ca, "$ca "),
        text.replace(leaf, ca).replace(leafSha, caSha),
        text.replace(ca, other.string("caDer")).replace(caSha, other.string("caSha256")),
        text.replace(leaf, Base64.getEncoder().encodeToString(raw + raw)).replace(leafSha, apkDigest(raw + raw)),
        text.replace(start.toString(), (expected.leaf.notBefore.time / 1000 - 1).toString()),
        text.replace(end.toString(), (expected.leaf.notAfter.time / 1000 + 1).toString()),
        text.replace(end.toString(), start.toString()),
    ).map { it.toByteArray() } + listOf(
        byteArrayOf(), bytes + ByteArray(HTTPS_LIMIT), bytes.copyOf().also { it[2] = 0x80.toByte() },
    )
    bad.forEachIndexed { i, input ->
        check(!input.contentEquals(bytes))
        check(runCatching { IsolatedCertificates.parse(input, apkDigest(input), round, origin) }.isFailure) {
            "Accepted invalid H1 description #$i"
        }
    }
    for (invalid in listOf("https://localhost:8443", "https://127.0.0.1:01024", "https://127.0.0.1:1023",
        "https://127.0.0.1:65536", "https://127.0.0.1:4096/", "http://127.0.0.1:1024")) {
        val input = text.replace(origin, invalid).toByteArray()
        check(runCatching { IsolatedCertificates.parse(input, apkDigest(input), round, invalid) }.isFailure)
    }
    for (second in listOf(start - 1, end)) {
        check(runCatching { IsolatedHttps.parse(bytes, digest, round, origin) { second }.close() }.isFailure)
    }
    val apk = File.createTempFile("https", ".zip", directory)
    try {
        archive(apk, bytes, path)
        for ((role, code) in listOf("A" to 2L, "B" to 3L, "C" to 4L)) {
            val policy = SignedVectors.policy(if (role == "A") 1 else 2, origin)
            val installed = InstalledApk(code, "0.1.$code", apkDigest(apk.readBytes()), policy.signer)
            fun load(actual: InstalledApk, reserved: Set<String> = emptySet()) =
                installedHttps(apk, role, digest, round, policy, actual, reserved).close()
            load(installed)
            for (invalid in listOf(installed.copy(versionCode = code + 1), installed.copy(versionName = "0.1.9"),
                installed.copy(signerSha256 = "0".repeat(64)))) {
                check(runCatching { load(invalid) }.isFailure)
            }
            for (cert in listOf(expected.ca, expected.leaf)) {
                check(runCatching { load(installed, setOf(apkDigest(cert.publicKey.encoded))) }.isFailure)
            }
        }
    } finally {
        check(apk.delete())
    }
}
