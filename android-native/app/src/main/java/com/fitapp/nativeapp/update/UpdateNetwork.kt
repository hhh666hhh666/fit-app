package com.fitapp.nativeapp.update

import com.fitapp.nativeapp.operationId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val APK = "application/vnd.android.package-archive"
private const val MAX_RESULT = 48 * 1024
private const val MAX_ERROR = 8 * 1024
private val jsonType = Regex("""application/json(?:\s*;\s*charset\s*=\s*(?:"utf-8"|utf-8))?""", RegexOption.IGNORE_CASE)

// A separate network stack prevents Retrofit from buffering large errors.
internal fun updateHttpBuilder() = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
    .callTimeout(15, TimeUnit.MINUTES)

// A 503 with Retry-After: 0 can provoke an automatic follow-up even with retries disabled.
internal val updateHttp by lazy {
    updateHttpBuilder().addNetworkInterceptor { chain ->
        val request = chain.request()
        if (request.tag(AtomicBoolean::class.java)?.compareAndSet(false, true) != true)
            throw IOException("Repeated update request")
        chain.proceed(request)
    }.build()
}

internal class UpdateNetwork(
    private val policy: UpdatePolicy,
    calls: Call.Factory? = null,
    https: () -> IsolatedHttps? = { null },
    private val beforeRequest: (String) -> Unit = {},
) {
    private val calls = https().let { session ->
        if (policy.applicationId == REPAIR9_ID) {
            require(calls == null)
            requireNotNull(session).updates
        } else {
            require(session == null)
            calls ?: updateHttp
        }
    }

    suspend fun manifest(token: String): WireObject? = request(token, null) { response, type, length, _ ->
        if (!jsonType.matches(type)) invalidUpdate()
        response.json(length, MAX_RESULT)
    }

    suspend fun download(
        token: String,
        target: UpdateManifest,
        createPart: () -> File,
        progress: (Long) -> Unit
    ) = request(token, target.sequence) { response, type, length, active ->
        if (jsonType.matches(type)) {
            response.json(length, MAX_ERROR) // Recognize business code 401 even on HTTP 200.
            invalidUpdate()
        }
        if (!APK.equals(type, true) || length != target.apkBytes || length !in 1L..MAX_APK_BYTES)
            invalidUpdate()
        active()
        val part = createPart()
        part.outputStream().use { file ->
            val digest = digestApk(response.body!!.byteStream(), length, ProgressOutput(file, progress), active)
            if (digest != target.apkSha256) throw UpdateException("安装包校验失败，请重新下载")
            file.fd.sync()
        }
    }

    private suspend fun <T> request(
        token: String,
        sequence: Long?,
        read: (Response, String, Long?, () -> Unit) -> T
    ): T = withContext(Dispatchers.IO) {
        if (token.isBlank()) updateFailure(401)
        val path = if (sequence == null) "" else {
            if (sequence <= 0) invalidUpdate()
            "/$sequence/apk"
        }
        val request = Request.Builder().url(policy.apiOrigin + "/api/native-updates/stable" + path)
            .header("Authorization", "Bearer $token")
            .header("X-Operation-Id", operationId())
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache, no-store")
            .tag(AtomicBoolean::class.java, AtomicBoolean())
            .build()
        val call = calls.newCall(request)
        if (sequence == null) call.timeout().timeout(30L, TimeUnit.SECONDS)

        // Blocking reads stay on IO. Register cancellation *before* connect/read, including DNS/TLS.
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching {
                continuation.context.ensureActive()
                beforeRequest(if (sequence == null) "manifest" else "download")
                call.execute().use { response ->
                    try {
                        response.checked { type, length ->
                            read(response, type, length) { continuation.context.ensureActive() }
                        }
                    } catch (failure: Exception) {
                        // Abort before OkHttp's close can drain the remaining untrusted body.
                        call.cancel()
                        throw failure
                    }
                }
            })
        }
    }
}

private fun <T> Response.checked(read: (String, Long?) -> T): T {
    // Non-200 responses need zero body bytes. Never try to render a server error message.
    if (code != 200) updateFailure(code)
    if (body == null || header("Content-Range") != null) invalidUpdate()
    val encoding = headers("Content-Encoding")
    if (encoding.isNotEmpty() && !encoding.singleOrNull().equals("identity", true)) invalidUpdate()
    val transfer = headers("Transfer-Encoding")
    if (transfer.isNotEmpty() && !transfer.singleOrNull().equals("chunked", true)) invalidUpdate()
    val type = headers("Content-Type").singleOrNull() ?: invalidUpdate()
    val lengths = headers("Content-Length")
    val length = if (lengths.isEmpty()) null else {
        val declared = lengths.singleOrNull() ?: invalidUpdate()
        if (!declared.matches(Regex("[0-9]+")) || transfer.isNotEmpty()) invalidUpdate()
        declared.toLongOrNull() ?: invalidUpdate()
    }
    return read(type, length)
}

private fun Response.json(length: Long?, limit: Int): WireObject? {
    if (length != null && length > limit) invalidUpdate()
    val bytes = body!!.byteStream().readBounded(limit)
    if (length != null && bytes.size.toLong() != length) invalidUpdate()
    return WireObject.parse(bytes).result()
}

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val data = ByteArray(limit + 1)
    var total = 0
    while (total <= limit) {
        val read = read(data, total, data.size - total)
        if (read < 0) return data.copyOf(total)
        if (read == 0) invalidUpdate()
        total += read
    }
    invalidUpdate()
}

private class ProgressOutput(
    private val file: OutputStream,
    private val progress: (Long) -> Unit
) : OutputStream() {
    private var total = 0L
    private var last = System.nanoTime() - 100_000_000L

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
    override fun write(bytes: ByteArray, offset: Int, count: Int) {
        file.write(bytes, offset, count)
        total += count
        val now = System.nanoTime()
        if (now - last >= 100_000_000L) {
            progress(total)
            last = now
        }
    }
}
