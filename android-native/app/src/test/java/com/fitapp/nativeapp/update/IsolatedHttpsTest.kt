package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.ApiError
import com.fitapp.nativeapp.Transport
import com.fitapp.nativeapp.startTestApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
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

    @Test fun r9MissingOnlyTheAssetOrAllHttpsInputsStopsBothClientsBeforeConnecting() {
        val empty = archive(folder.newFile(), byteArrayOf())
        val r9 = HttpsBuild(REPAIR9_ID, "updateTest", "A", "a".repeat(64), "b".repeat(32))
        val stripped = r9.copy(digest = "", round = "")
        MockWebServer().use { server ->
            val base = server.startTestApi().replaceFirst("http:", "https:")
            val origin = base.removeSuffix("/api")
            // Count connection attempts without accepting any credentials or trusting a test CA.
            repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
            fun business(https: () -> IsolatedHttps?) = runBlocking {
                Transport(base, https = https).execute("sample", "GET", "/account", null, "")
            }
            fun update(policy: UpdatePolicy, https: () -> IsolatedHttps?) = runBlocking {
                UpdateNetwork(policy, https = https).manifest("sample")
            }
            val policy = SignedVectors.policy(url = origin, applicationId = REPAIR9_ID)
            val old = SignedVectors.policy(url = origin)
            val installed = InstalledApk(2, "0.1.2", apkDigest(empty.readBytes()), policy.signer)
            fun connections(build: HttpsBuild, pins: UpdatePolicy) = {
                build.asset(pins.applicationId, empty)?.let { build.open(it, pins, installed) }
            }
            assertThrows(IllegalArgumentException::class.java) { UpdateNetwork(policy) }
            assertThrows(IllegalArgumentException::class.java) { UpdateNetwork(policy, updateHttp) }
            for (build in listOf(r9, stripped)) {
                val https = connections(build, policy)
                assertThrows(IllegalArgumentException::class.java) { business(https) }
                assertThrows(IllegalArgumentException::class.java) { update(policy, https) }
                assertEquals(0, server.requestCount)
            }
            val legacy = stripped.copy(applicationId = UPDATE_TEST_ID)
            val ordinary = connections(legacy, old)
            assertNull(ordinary())
            assertThrows(IOException::class.java) { business(ordinary) }
            assertThrows(IOException::class.java) { update(old, ordinary) }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun installedPackageBuildTypeAndHttpsInputsMustAgree() {
        val bytes = "{}".toByteArray()
        val withAsset = archive(folder.newFile(), bytes, path)
        val empty = archive(folder.newFile(), bytes)
        val r9 = HttpsBuild(REPAIR9_ID, "updateTest", "A", apkDigest(bytes), "b".repeat(32))
        val legacy = r9.copy(applicationId = UPDATE_TEST_ID, digest = "", round = "")
        assertArrayEquals(bytes, r9.asset(REPAIR9_ID, withAsset))
        assertNull(legacy.copy(role = "").asset(UPDATE_TEST_ID, empty))
        assertThrows(IllegalArgumentException::class.java) { r9.asset(UPDATE_TEST_ID, withAsset) }
        assertThrows(IllegalArgumentException::class.java) { legacy.asset(REPAIR9_ID, empty) }
        for (bad in listOf(r9.copy(buildType = "release"), r9.copy(role = ""), r9.copy(role = "X"),
            r9.copy(digest = ""), r9.copy(round = ""), r9.copy(applicationId = UPDATE_TEST_ID), legacy)) {
            assertThrows(IllegalArgumentException::class.java) { bad.asset(bad.applicationId, withAsset) }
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
        text.replace(REPAIR9_ID, UPDATE_TEST_ID), text.replace("updateTest", "debug"), text.replace("stable", "other"),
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
            val policy = SignedVectors.policy(if (role == "A") 1 else 2, origin, applicationId = REPAIR9_ID)
            val build = HttpsBuild(REPAIR9_ID, "updateTest", role, digest, round)
            val asset = requireNotNull(build.asset(REPAIR9_ID, apk))
            val installed = InstalledApk(code, "0.1.$code", apkDigest(apk.readBytes()), policy.signer)
            fun load(actual: InstalledApk, reserved: Set<String> = emptySet()) =
                build.open(asset, policy, actual, reserved).close()
            load(installed)
            val legacy = SignedVectors.policy(policy.epoch, origin)
            check(runCatching { build.open(asset, legacy, installed).close() }.isFailure)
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
