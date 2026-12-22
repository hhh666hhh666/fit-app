package com.fitapp.nativeapp

import kotlinx.serialization.json.*
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDateTime
import java.io.IOException

typealias Obj = JSONObject
typealias Arr = JSONArray

fun Arr.objects(): List<Obj> = List(length()) { getJSONObject(it) }
fun Obj.str(key: String, fallback: String = "") = if (isNull(key)) fallback else optString(key,fallback)
fun Obj.arr(key: String) = optJSONArray(key) ?: Arr()
fun Obj.obj(key: String) = optJSONObject(key) ?: Obj()

private fun wrapped(v: Any?): Any = when (v) {
    null -> Obj.NULL
    is Iterable<*> -> Arr().apply { v.forEach { put(wrapped(it)) } }
    is Array<*> -> wrapped(v.asList())
    is Map<*, *> -> Obj().apply { v.forEach { (k, item) -> put(k.toString(), wrapped(item)) } }
    else -> v
}
fun json(vararg pairs: Pair<String, Any?>) = Obj().apply {
    pairs.forEach { (name,value) -> put(name, wrapped(value)) }
}

class ApiError(val code: Int, override val message: String) : IOException(message)
/** A read can fail after a successful write. Only the write itself can be uncertain. */
internal enum class RequestKind {
    READ, PICTURE, LOGIN, WRITE;

    fun failure(cause: IOException): ApiError {
        if (cause is ApiError && (cause.code != -1 || this == WRITE)) return cause
        return when (this) {
            READ -> ApiError(-2, when (cause) {
                is ApiError -> "服务响应异常，请重新加载"
                is java.net.SocketTimeoutException -> "加载超时，请重试"
                else -> "加载失败，请检查网络后重试"
            })
            PICTURE -> ApiError(-2, "图片读取失败，请重试")
            LOGIN -> ApiError(-2, "登录失败，请检查网络后重试")
            WRITE -> ApiError(-1, "网络异常，写入结果未确认，请先刷新核对")
        }
    }

    companion object {
        fun forRequest(method: String, path: String) = when {
            method == "GET" || method == "TEXT" -> READ
            method == "POST" && path == "/auth/login" -> LOGIN
            else -> WRITE
        }
    }
}

internal fun localTimestamp(value: String): LocalDateTime = LocalDateTime.parse(value.replace(' ', 'T'))
internal fun clientVersion(debug: Boolean, version: String) =
    if (!debug && version.length <= 32 && version.matches(Regex("""\d+\.\d+\.\d+"""))) version else "dev"

internal val diagnosticVersion = clientVersion(BuildConfig.DEBUG, BuildConfig.VERSION_NAME)
internal fun diagnosticSummary(operation:String) = "Android · $diagnosticVersion\n操作编号 $operation"

internal object Protocol {
    private val decoder = Json { ignoreUnknownKeys = true; explicitNulls = false }
    fun decode(status: Int, raw: String): Any? {
        if (status == 401) throw ApiError(401,"登录已失效，请重新登录")
        if (status == 403) throw ApiError(403,"当前访问受限")
        val envelope = runCatching { decoder.parseToJsonElement(raw).jsonObject }.getOrNull()
        val code = (envelope?.get("code") as? JsonPrimitive)?.intOrNull
        if (status !in 200..299 || code == null || code != 0) {
            val error = code?.takeIf { it != 0 } ?: status
            val message = (envelope?.get("message") as? JsonPrimitive)?.contentOrNull?.take(180)
            throw when {
                error == 401 -> ApiError(401,"登录已失效，请重新登录")
                error == 429 -> ApiError(429,"请求过于频繁，稍后再试")
                // 后端用 HTTP 200 和 BUSINESS_ERROR 明确拒绝业务请求。
                status in 200..299 && code == 1000 -> ApiError(code, message?.takeIf { it.isNotBlank() } ?: "业务处理失败")
                error >= 500 || code == null && status in 200..299 -> ApiError(-1,"请求结果未确认，请先刷新核对")
                else -> ApiError(error,message?.takeIf { it.isNotBlank() } ?: "请求失败（$error）")
            }
        }
        return when(val value = envelope.get("data")) {
            null, JsonNull -> null
            is JsonObject -> Obj(value.toString())
            is JsonArray -> Arr(value.toString())
            is JsonPrimitive -> if (value.isString) value.content else JSONTokener(value.content).nextValue()
        }
    }

    fun checkImage(status: Int, body: ResponseBody) {
        if (body.contentType()?.subtype == "json" || status !in 200..299) {
            decode(status,body.string())
            throw ApiError(-1,"没有可用的图片")
        }
        if (body.contentType()?.type != "image") throw ApiError(-1,"无法读取图片")
    }
}
