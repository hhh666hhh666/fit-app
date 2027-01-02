package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.Transport
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.security.cert.CertificateException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

// JavaExec receives public, synthetic inputs only. Node independently checks every HTTP arrival.
object HttpsInteropKt {
    private class Fixture(directory: File, name: String) {
        private val bytes = File(directory, "$name.json").readBytes()
        private val descriptor = WireObject.parse(bytes)
        val origin = descriptor.string("apiOrigin")
        val round = descriptor.string("roundId")
        val end = descriptor.number("notAfter")
        val digest = apkDigest(bytes)
        fun open(expectedRound: String = round, expectedDigest: String = digest,
                 now: () -> Long = { System.currentTimeMillis() / 1000 }) =
            IsolatedHttps.parse(bytes, expectedDigest, expectedRound, origin, now)

        inline fun session(noinline now: () -> Long = { System.currentTimeMillis() / 1000 },
                           block: (IsolatedHttps) -> Unit) {
            val session = open(now = now)
            try {
                check(session.business.connectionPool !== session.updates.connectionPool)
                for (client in listOf(session.business, session.updates)) {
                    check(client.proxy == Proxy.NO_PROXY && client.cache == null)
                    check(client.hostnameVerifier === updateHttp.hostnameVerifier)
                    check(!client.followRedirects && !client.followSslRedirects && !client.retryOnConnectionFailure)
                }
                block(session)
            } finally {
                session.close()
                session.business.dispatcher.executorService.shutdown()
                session.updates.dispatcher.executorService.shutdown()
            }
        }
    }

    private inline fun <reified T : Throwable> rejected(block: () -> Unit): T {
        val error = runCatching(block).exceptionOrNull()
        check(error is T) { "Expected ${T::class.simpleName}, got ${error?.javaClass?.simpleName}" }
        return error
    }

    private enum class Path {
        BUSINESS, UPDATE;

        fun client(session: IsolatedHttps) = if (this == BUSINESS) session.business else session.updates

        suspend fun send(session: IsolatedHttps, origin: String) {
            val result = if (this == BUSINESS) {
                Transport(base = "$origin/api", https = { session })
                    .execute("sample", "POST", "/auth/login", "{}".toRequestBody(), "")
            } else {
                UpdateNetwork(SignedVectors.policy(url = origin, applicationId = REPAIR9_ID), https = { session })
                    .manifest("sample")
            }
            check(result == null)
        }

        // Exercise the final URL check below both wrappers, with a request body on the business path.
        fun build(url: String) = Request.Builder().url(url).header("Authorization", "Bearer sample").apply {
            if (this@Path == BUSINESS) post("{}".toRequestBody())
        }.build()

        fun request(client: OkHttpClient, url: String, status: Int = 200) {
            client.newCall(build(url)).execute().use { check(it.code == status) }
        }
    }

    private suspend fun normal(input: Fixture, directory: File) {
        input.session { session ->
            repeat(2) { Path.BUSINESS.send(session, input.origin) }
            Path.UPDATE.send(session, input.origin)
            val bytes = "H1".toByteArray()
            val target = SignedVectors.first.copy(applicationId = REPAIR9_ID, apiOrigin = input.origin,
                apkBytes = bytes.size.toLong(), apkSha256 = apkDigest(bytes))
            val part = File(directory, "test.part")
            UpdateNetwork(SignedVectors.policy(url = input.origin, applicationId = REPAIR9_ID), https = { session })
                .download("sample", target, { part }) {}
            check(part.readBytes().contentEquals(bytes))
        }
    }

    private fun targets(path: Path, input: Fixture, other: Fixture) {
        val origin = input.origin
        for (url in listOf(other.origin, origin.replace("https:", "http:"),
            origin.replace("127.0.0.1", "127.0.0.2"), origin.replace("127.0.0.1", "localhost"))) {
            input.session { session ->
                rejected<IsolatedTargetMismatch> { path.request(path.client(session), "$url/forbidden") }
            }
        }
        input.session { session ->
            val client = path.client(session)
            path.request(client, "$origin/redirect", 302)
            path.request(client, "$origin/redirect-port", 302)
            val forged = path.build("$origin/forbidden").newBuilder().header("Host", "localhost").build()
            rejected<IsolatedTargetMismatch> { client.newCall(forged).execute().close() }
        }
    }

    private fun interruption(path: Path, input: Fixture) {
        val origin = input.origin
        for (expire in listOf(true, false)) {
            var now = System.currentTimeMillis() / 1000
            input.session({ now }) { session ->
                val client = path.client(session)
                path.request(client, "$origin/warm")
                check(client.connectionPool.idleConnectionCount() == 1)
                if (expire) now = input.end else session.close()
                rejected<IsolatedHttpsClosed> { path.request(client, "$origin/forbidden") }
                check(client.connectionPool.connectionCount() == 0)
            }
            // The synchronous call already returned headers, but the consumer has not read the body.
            now = System.currentTimeMillis() / 1000
            input.session({ now }) { session ->
                val client = path.client(session)
                client.newCall(path.build("$origin/stream")).execute().use { response ->
                    check(response.code == 200 && response.body!!.contentLength() > 0)
                    if (expire) now = input.end else session.close()
                    rejected<IsolatedHttpsClosed> { response.body!!.source().request(1) }
                }
            }
        }
        // OkHttp can retry a 503 with Retry-After: 0 even when connection retries are disabled.
        for (reuse in listOf(false, true)) {
            input.session { session ->
                val client = path.client(session)
                if (reuse) path.request(client, "$origin/warm")
                val failure = rejected<IOException> { path.request(client, "$origin/retry") }
                check(failure.message == "隔离请求禁止自动重发")
            }
        }
    }

    private enum class Upload { COMPLETE, BEFORE_FIRST, AFTER_FIRST, BUFFERED_EXPIRE, BUFFERED_CLOSE }

    private fun writes(input: Fixture, directory: File) {
        for (path in Path.entries) for (point in Upload.entries) {
            var now = System.currentTimeMillis() / 1000
            input.session({ now }) { session ->
                var denied = false
                val body = object : RequestBody() {
                    override fun contentType() = null
                    override fun contentLength() = 2L
                    override fun writeTo(sink: BufferedSink) {
                        try {
                            if (point == Upload.BEFORE_FIRST) now = input.end
                            sink.writeByte(1)
                            if (point == Upload.BUFFERED_EXPIRE) now = input.end
                            if (point == Upload.BUFFERED_CLOSE) session.close()
                            sink.flush()
                            if (point == Upload.AFTER_FIRST) {
                                val marker = File(directory, "byte-${path.ordinal + 1}")
                                val deadline = System.nanoTime() + 5_000_000_000L
                                while (!marker.isFile) {
                                    check(System.nanoTime() < deadline) { "Missing first byte on peer" }
                                    Thread.sleep(10)
                                }
                                now = input.end
                            }
                            sink.writeByte(2)
                            sink.flush()
                        } catch (closed: IsolatedHttpsClosed) {
                            denied = true
                            throw closed
                        }
                    }
                }
                val route = if (point == Upload.AFTER_FIRST) "/partial" else "/write"
                val request = path.build(input.origin + route).newBuilder().post(body).build()
                val call = path.client(session).newCall(request)
                if (point == Upload.COMPLETE) {
                    call.execute().use { check(it.code == 200) }
                } else {
                    rejected<IOException> { call.execute().close() }
                    check(denied) { "$path did not block $point in writeTo" }
                }
            }
        }
    }

    private suspend fun wrongHostname(input: Fixture) {
        input.session { session -> Path.entries.forEach { it.send(session, input.origin) } }
        // OkHttp checks the SAN after JSSE accepts the chain and before the HTTP leaf guard runs.
        for (path in Path.entries) {
            input.session { session ->
                val failure = rejected<SSLPeerUnverifiedException> { path.send(session, input.origin) }
                val reason = failure.message.orEmpty()
                check("Hostname 127.0.0.1 not verified" in reason && "127.0.0.2" in reason)
            }
        }
    }

    private suspend fun alternateLeaf(input: Fixture) {
        input.session { session -> Path.entries.forEach { it.send(session, input.origin) } }
        // Same approved bytes, host and port throughout. The server has changed only its leaf and key.
        for (path in Path.entries) {
            input.session { session ->
                val client = path.client(session)
                // TLS-only control. JSSE validates chain and HTTPS identity, OkHttp verifies the IP too.
                val port = input.origin.substringAfterLast(':').toInt()
                (client.sslSocketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { socket ->
                    socket.soTimeout = 5000
                    socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    socket.startHandshake()
                    check(client.hostnameVerifier.verify("127.0.0.1", socket.session))
                    check(!client.hostnameVerifier.verify("localhost", socket.session))
                }
                rejected<IsolatedLeafMismatch> { path.send(session, input.origin) }
            }
        }
    }

    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val directory = File(args.single())
        val input = Fixture(directory, "main")
        val other = Fixture(directory, "other")
        val chain = Fixture(directory, "wrong-chain")
        val original = SSLContext.getDefault()
        verifyHttpsInputs(directory)
        normal(input, directory)
        val wrongHost = Fixture(directory, "wrong-host")
        rejected<IllegalArgumentException> { input.open(expectedRound = other.round) }
        rejected<IllegalArgumentException> { input.open(expectedDigest = other.digest) }
        rejected<IllegalArgumentException> { wrongHost.open() }
        check(chain.origin == other.origin)
        other.session { session -> Path.entries.forEach { it.send(session, other.origin) } }
        for (path in Path.entries) {
            chain.session { session ->
                val failure = rejected<SSLHandshakeException> { path.send(session, chain.origin) }
                check(generateSequence<Throwable>(failure) { it.cause }.any { it is CertificateException })
            }
            targets(path, input, other)
            interruption(path, input)
        }
        wrongHostname(Fixture(directory, "hostname"))
        writes(Fixture(directory, "writes"), directory)
        alternateLeaf(Fixture(directory, "twins"))
        check(SSLContext.getDefault() === original)
    }
}
