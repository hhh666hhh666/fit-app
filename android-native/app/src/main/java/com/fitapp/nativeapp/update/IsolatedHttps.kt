package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.businessHttpBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.ForwardingSource
import okio.buffer
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal class IsolatedHttpsClosed : IOException("隔离连接已关闭")
internal class IsolatedTargetMismatch : IOException("隔离连接目标不符")
internal class IsolatedLeafMismatch : IOException("隔离服务证书不符")

/** Owned by one application process. Separate TLS sessions, dispatchers and pools per client. */
internal class IsolatedHttps(
    private val certs: IsolatedCertificates,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : Closeable {
    companion object {
        fun parse(
            bytes: ByteArray,
            sha256: String,
            roundId: String,
            apiOrigin: String,
            now: () -> Long = { System.currentTimeMillis() / 1000L },
        ) = IsolatedHttps(IsolatedCertificates.parse(bytes, sha256, roundId, apiOrigin)) {
            Math.multiplyExact(now(), 1000L)
        }
    }

    init {
        require(nowMillis() / 1000L in certs.notBefore until certs.notAfter)
    }

    private val closed = AtomicBoolean()
    private val timer = CoroutineScope(Dispatchers.IO)
    private val active = ConcurrentHashMap.newKeySet<Call>()
    private val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("root", certs.ca)
        })
        (trustManagers.single() as X509TrustManager).also {
            require(it.acceptedIssuers.single() == certs.ca)
            it.checkServerTrusted(arrayOf(certs.leaf), "ECDHE_ECDSA")
        }
    }

    // Synchronous calls leave Dispatcher as soon as headers arrive. Keep tracking the stream too.
    private val listener = object : EventListener() {
        override fun callStart(call: Call) { active.add(call) }
        override fun callEnd(call: Call) { finished(call) }
        override fun callFailed(call: Call, ioe: IOException) { finished(call) }
        private fun finished(call: Call) {
            active.remove(call)
            if (closed.get()) evict()
        }
    }

    val business = secure(businessHttpBuilder())
    val updates = secure(updateHttpBuilder())

    init {
        timer.launch {
            delay(certs.notAfter * 1000L - nowMillis())
            close()
        }
    }

    private fun secure(builder: OkHttpClient.Builder): OkHttpClient {
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return builder.proxy(Proxy.NO_PROXY).socketFactory(DirectSockets)
            .sslSocketFactory(tls.socketFactory, trust)
            .cache(null).eventListener(listener)
            .addInterceptor(::beforeConnect)
            .addNetworkInterceptor(::beforeWrite)
            .build()
    }

    private fun beforeConnect(chain: Interceptor.Chain): Response {
        val request = chain.request()
        checkOpen()
        checkTarget(request)
        // A tag created once per Call survives OkHttp's internal 503 follow-up.
        val once = request.newBuilder().tag(AtomicBoolean::class.java, AtomicBoolean()).build()
        val response = try {
            chain.proceed(once)
        } catch (error: SSLException) {
            close()
            throw error
        }
        val body = response.body ?: return response
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                checkOpen()
                return super.read(sink, byteCount).also { checkOpen() }
            }
        }
        return response.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    private fun checkTarget(request: Request) {
        val url = request.url
        if (!url.isHttps || url.host != LOOPBACK_IP || url.port != certs.port ||
            url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty()) reject(IsolatedTargetMismatch())
    }

    // Network interceptors run after the platform chain and OkHttp hostname checks, before
    // CallServerInterceptor writes headers. Read the real TLS peer even for a pooled connection.
    private fun beforeWrite(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(AtomicBoolean::class.java)?.compareAndSet(false, true) != true)
            throw IOException("隔离请求禁止自动重发")
        checkTarget(request)
        val connection = chain.connection() ?: reject(IsolatedTargetMismatch())
        val socket = connection.socket() as? SSLSocket ?: reject(IsolatedTargetMismatch())
        if (connection.route().proxy != Proxy.NO_PROXY || socket.inetAddress.hostAddress != LOOPBACK_IP ||
            socket.port != certs.port || request.headers("Host").singleOrNull() != "$LOOPBACK_IP:${certs.port}")
            reject(IsolatedTargetMismatch())
        val peer = socket.session.peerCertificates.firstOrNull() as? X509Certificate ?: reject(IsolatedLeafMismatch())
        try {
            if (apkDigest(peer.encoded) != certs.leafSha256) reject(IsolatedLeafMismatch())
        } catch (_: CertificateException) {
            reject(IsolatedLeafMismatch())
        }
        val body = request.body
        val guarded = if (body == null) request else request.newBuilder().method(request.method, object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun isOneShot() = body.isOneShot()
            override fun isDuplex() = body.isDuplex()
            override fun writeTo(sink: BufferedSink) = writeBody(body, sink)
        }).build()
        checkOpen()
        return chain.proceed(guarded)
    }

    private fun writeBody(body: RequestBody, sink: BufferedSink) {
        checkOpen()
        val guarded = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                // One write can contain an entire file. Check each segment before handing it off.
                var left = byteCount
                while (left > 0) {
                    val count = minOf(left, 8192L)
                    checkOpen()
                    super.write(source, count)
                    left -= count
                }
            }

            override fun flush() {
                checkOpen()
                super.flush()
            }

            override fun close() {
                checkOpen()
                if (body.isDuplex()) super.close()
            }
        }.buffer()
        // OkHttp closes the non-duplex sink. Closing our buffer on failure would try to send
        // the unwritten tail even after the producer failed or access expired.
        body.writeTo(guarded)
        if (!body.isDuplex() && guarded.isOpen) guarded.flush()
    }

    private fun checkOpen() {
        val millis = nowMillis()
        if (closed.get() || millis / 1000L !in certs.notBefore until certs.notAfter) reject(IsolatedHttpsClosed())
        try {
            val at = Date(millis)
            certs.ca.checkValidity(at)
            certs.leaf.checkValidity(at)
        } catch (_: CertificateException) {
            reject(IsolatedHttpsClosed())
        }
    }

    private fun reject(error: IOException): Nothing {
        close()
        throw error
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        timer.cancel()
        active.forEach { it.cancel() }
        business.dispatcher.cancelAll()
        updates.dispatcher.cancelAll()
        evict()
    }

    private fun evict() {
        business.connectionPool.evictAll()
        updates.connectionPool.evictAll()
    }
}

// OkHttp creates an unconnected socket. Also bypass any SOCKS selector inside Socket itself.
private object DirectSockets : SocketFactory() {
    override fun createSocket() = Socket(Proxy.NO_PROXY)
    override fun createSocket(host: String, port: Int): Socket = throw SocketException()
    override fun createSocket(host: InetAddress, port: Int): Socket = throw SocketException()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw SocketException()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw SocketException()
}
