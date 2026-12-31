package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.awaitRecordedRequest
import com.fitapp.nativeapp.startTestApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class UpdateNetworkTest {
    @get:Rule val folder = TemporaryFolder()
    private val content = ByteArray(128 * 1024) { (it % 251).toByte() }
    private val target = SignedVectors.first.copy(apkBytes = content.size.toLong(), apkSha256 = apkDigest(content))
    private val apk = "application/vnd.android.package-archive"

    private fun network(server: MockWebServer, onCancel: () -> Unit = {}): UpdateNetwork {
        val local = server.startTestApi().removeSuffix("/api")
        val listener = object : EventListener() {
            override fun canceled(call: Call) = onCancel()
        }
        val testClient = updateHttp.newBuilder().eventListener(listener).addInterceptor { chain ->
            val request = chain.request()
            assertEquals(SignedVectors.origin, request.url.toString().substringBefore("/api/"))
            chain.proceed(request.newBuilder().url(local + request.url.encodedPath).build())
        }.build()
        return UpdateNetwork(SignedVectors.policy(), testClient)
    }

    private suspend fun save(
        network: UpdateNetwork,
        verify: (File) -> Unit = {},
        progress: (Long) -> Unit = {}
    ) = cacheDownloadedApk({ folder.root }, target, { create ->
        network.download("sample", target, create, progress)
    }, verify)

    @Test fun eachCheckRequestsFreshDataWithoutRedirectOrRetry() {
        MockWebServer().use { server ->
            val net = network(server)
            fun check() = runBlocking { net.manifest("sample") }
            fun json(body: String) = MockResponse().setBody(body)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
            val data = SignedVectors.valid
            server.enqueue(json("""{"code":0,"data":$data}"""))
            server.enqueue(json("""{"code":0}"""))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/other"))
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(json("""{"code":0,"data":null}"""))
            val envelope = check()!!
            assertEquals(SignedVectors.first, SignedVectors.policy().verify(envelope, SignedVectors.now))
            assertEquals(null, check())
            repeat(2) { assertThrows(IOException::class.java) { check() } }
            assertEquals(null, check())
            assertEquals(5, server.requestCount)
            repeat(5) {
                val request = server.awaitRecordedRequest()
                assertEquals("/api/native-updates/stable", request.path)
                assertEquals("Bearer sample", request.getHeader("Authorization"))
                assertEquals("identity", request.getHeader("Accept-Encoding"))
                assertEquals("no-cache, no-store", request.getHeader("Cache-Control"))
            }
        }
    }

    @Test fun statusMediaLengthAndAuthAreCheckedBeforeDisk() {
        MockWebServer().use { server ->
            val net = network(server)
            val json = """{"code":401,"message":"ignored"}"""
            val errors = listOf(
                MockResponse().setBody(json).setHeader("Content-Type", "application/json"),
                MockResponse().setResponseCode(403),
                MockResponse().setResponseCode(206).setHeader("Content-Type", apk),
                MockResponse().setBody("html").setHeader("Content-Type", "text/html"),
                MockResponse().setBody("wrong").setHeader("Content-Type", apk),
                MockResponse().setChunkedBody("chunk", 3).setHeader("Content-Type", apk),
                MockResponse().setBody(Buffer().write(content)).setHeader("Content-Type", apk)
                    .setHeader("Content-Encoding", "gzip")
            )
            errors.forEachIndexed { i, response ->
                server.enqueue(response)
                val failure = assertThrows(UpdateException::class.java) {
                    runBlocking { net.download("sample", target, { error("Unexpected file") }) {} }
                }
                if (i == 0) assertTrue(failure.message.contains("重新登录"))
                if (i == 1) assertTrue(failure.message.contains("资格"))
            }
            server.enqueue(MockResponse().setBody(json).setHeader("Content-Type", "application/json"))
            val auth = assertThrows(UpdateException::class.java) { runBlocking { net.manifest("sample") } }
            assertTrue(auth.message.contains("重新登录"))
        }
    }

    @Test fun validStreamHasTheSignedDigestAndFailuresLeaveNoFile() {
        MockWebServer().use { server ->
            val net = network(server)
            fun respond(bytes: ByteArray) {
                server.enqueue(MockResponse().setBody(Buffer().write(bytes)).setHeader("Content-Type", apk))
            }
            respond(content.copyOf().apply { this[100]++ })
            assertThrows(UpdateException::class.java) { runBlocking { save(net) } }
            assertTrue(folder.root.listFiles()!!.isEmpty())
            respond(content)
            assertThrows(UpdateException::class.java) { runBlocking { save(net, verify = { error("bad cert") }) } }
            assertTrue(folder.root.listFiles()!!.isEmpty())
            respond(content)
            val progress = mutableListOf<Long>()
            val saved = runBlocking { save(net) { progress.add(it) } }
            assertEquals("apk", saved.extension)
            assertEquals(1, folder.root.listFiles()!!.size)
            assertArrayEquals(content, saved.readBytes())
            assertTrue(progress.isNotEmpty() && progress.last() <= target.apkBytes)
            assertEquals("/api/native-updates/stable/5/apk", server.awaitRecordedRequest().path)
        }
    }

    @Test fun truncatedOrOverlongStreamNeverBecomesAnArchive() {
        MockWebServer().use { server ->
            val net = network(server)
            server.enqueue(MockResponse().setBody(Buffer().write(content)).setHeader("Content-Type", apk)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            assertThrows(UpdateException::class.java) { runBlocking { save(net) } }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
        val oversized = updateHttp.newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(200).protocol(Protocol.HTTP_1_1)
                .message("test").header("Content-Type", apk).header("Content-Length", content.size.toString())
                .body(Buffer().write(content).writeByte(0).asResponseBody()).build()
        }.build()
        val net = UpdateNetwork(SignedVectors.policy(), oversized)
        assertThrows(UpdateException::class.java) { runBlocking { save(net) } }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun cancellationStopsBlockedReadsAndRemovesPart() {
        MockWebServer().use { server ->
            val canceled = CompletableDeferred<Unit>()
            val net = network(server) { canceled.complete(Unit) }
            server.enqueue(MockResponse().setBody(Buffer().write(content)).setHeader("Content-Type", apk)
                .throttleBody(1024, 1, TimeUnit.SECONDS))
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val job = launch { save(net) { started.complete(Unit) } }
                withTimeout(5000) { started.await() }
                assertEquals("part", folder.root.listFiles()!!.single().extension)
                withTimeout(2000) { job.cancelAndJoin() }
                assertTrue(canceled.isCompleted)
            }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun giantErrorsAndEnvelopesAreBoundedEvenWithoutAnHonestLength() {
        val size = 100L * 1024 * 1024
        for (declared in listOf(size, null, 4L)) {
            for ((status, limit) in listOf(503 to 0, 200 to 8192, 200 to 49152)) {
                var read = 0L
                val source = object : Source {
                    override fun close() = Unit
                    override fun timeout() = Timeout.NONE
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (read >= size) return -1L
                        val count = minOf(byteCount, size - read)
                        sink.write(ByteArray(count.toInt()))
                        read += count
                        return count
                    }
                }
                val http = updateHttp.newBuilder().addInterceptor { chain ->
                    Response.Builder().request(chain.request()).code(status).protocol(Protocol.HTTP_1_1)
                        .message("test").header("Content-Type", "application/json")
                        .apply { if (declared != null) header("Content-Length", declared.toString()) }
                        .body(source.buffer().asResponseBody()).build()
                }.build()
                val net = UpdateNetwork(SignedVectors.policy(), http)
                assertThrows(UpdateException::class.java) {
                    runBlocking {
                        if (limit == 8192) net.download("sample", target, { error("Unexpected file") }) {}
                        else net.manifest("sample")
                    }
                }
                // Okio may fill one 8 KiB segment for the extra byte. No full-body allocation.
                if (declared == size || status != 200) assertEquals(0L, read)
                else assertTrue(read in (limit + 1L)..(limit + 8192L))
            }
        }
    }
}
