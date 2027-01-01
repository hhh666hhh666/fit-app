package com.fitapp.nativeapp

import com.fitapp.nativeapp.update.IsolatedHttps
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.http.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun operationId() = UUID.randomUUID().toString().replace("-", "")

internal interface Service {
    @GET suspend fun read(@Url url:String,@HeaderMap headers:Map<String,String>):retrofit2.Response<ResponseBody>
    @POST suspend fun create(@Url url:String,@HeaderMap headers:Map<String,String>,@Body body:RequestBody):retrofit2.Response<ResponseBody>
    @PUT suspend fun update(@Url url:String,@HeaderMap headers:Map<String,String>,@Body body:RequestBody):retrofit2.Response<ResponseBody>
    @DELETE suspend fun remove(@Url url:String,@HeaderMap headers:Map<String,String>):retrofit2.Response<ResponseBody>
    @Streaming @GET suspend fun stream(@Url url:String,@HeaderMap headers:Map<String,String>):retrofit2.Response<ResponseBody>
}

internal fun businessHttpBuilder(idleSeconds: Long = 20) = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false)
    // Retire idle sockets before the server closes them. Never replay a write on failure.
    .connectionPool(ConnectionPool(5, idleSeconds, TimeUnit.SECONDS))
    .retryOnConnectionFailure(false).connectTimeout(15,TimeUnit.SECONDS)
    .readTimeout(120,TimeUnit.SECONDS).writeTimeout(90,TimeUnit.SECONDS)

internal class Transport(
    private val base: String,
    idleSeconds: Long = 20,
    https: () -> IsolatedHttps? = { null },
) {
    // Both entry points run on IO. A failed installed policy must leave local startup usable.
    private val api by lazy {
        val client = https()?.business ?: businessHttpBuilder(idleSeconds).build()
        Retrofit.Builder().baseUrl("$base/").client(client).build().create(Service::class.java)
    }

    private fun url(path:String):String {
        require(path.startsWith("/") && !path.startsWith("//") && !path.contains('\\'))
        return base + path
    }
    private fun headers(token:String, op:String) = buildMap {
        if (token.isNotBlank()) put("Authorization","Bearer $token")
        if (op.isNotEmpty()) {
            put("X-Client-Type","ANDROID")
            put("X-Client-Version",diagnosticVersion)
            put("X-Operation-Id",op)
        }
    }
    suspend fun execute(token:String, method:String, path:String, body:RequestBody?, op:String):Any? =
        withContext(Dispatchers.IO) {
            val auth = headers(token,op)
            val address = url(path)
            val result = when(method) {
                "POST" -> api.create(address,auth,requireNotNull(body))
                "PUT" -> api.update(address,auth,requireNotNull(body))
                "DELETE" -> api.remove(address,auth)
                else -> api.read(address,auth)
            }
            val raw = (result.body() ?: result.errorBody())?.use { it.string() }.orEmpty()
            if (method=="TEXT" && result.isSuccessful && !raw.trimStart().startsWith("{")) raw
            else Protocol.decode(result.code(),raw)
        }

    suspend fun download(token:String, path:String, target:File) = withContext(Dispatchers.IO) {
        val result = api.stream(url(path),headers(token,operationId()))
        val content = result.body() ?: result.errorBody() ?: throw ApiError(-1,"图片为空")
        content.use {
            Protocol.checkImage(result.code(),it)
            val length = it.contentLength()
            val prefix = it.source().peek().readByteArray(12)
            if (!validPicture(prefix)) throw ApiError(-1,"图片格式异常")
            target.outputStream().use { output ->
                val buffer = ByteArray(32768)
                var size = 0L
                while(true) {
                    ensureActive()
                    val n = it.byteStream().read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > 64L*1024*1024) throw IOException("图片过大")
                    output.write(buffer,0,n)
                }
                if (size==0L || length >= 0 && size != length) throw IOException("图片不完整")
            }
        }
    }
}

internal fun validPicture(bytes:ByteArray):Boolean {
    if (bytes.size < 12) return false
    val header=String(bytes,Charsets.ISO_8859_1)
    return header.startsWith("\u00ff\u00d8\u00ff") || header.startsWith("\u0089PNG\r\n\u001a\n")
        || header.startsWith("GIF89a") || header.startsWith("GIF87a")
        || header.startsWith("RIFF") && header.substring(8,12)=="WEBP"
}

internal fun Obj.asBody():RequestBody = toString().toRequestBody("application/json; charset=utf-8".toMediaType())
