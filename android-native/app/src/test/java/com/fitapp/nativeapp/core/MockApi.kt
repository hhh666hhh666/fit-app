package com.fitapp.nativeapp

import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.InetAddress
import java.util.concurrent.TimeUnit

internal fun MockWebServer.startTestApi(): String {
    // Transport 不重试连接。监听和请求使用同一个回环地址，避免 localhost 解析到另一地址族。
    val loopback = InetAddress.getByName("127.0.0.1")
    start(loopback, 0)
    return "http://${loopback.hostAddress}:$port/api"
}

internal fun MockWebServer.awaitRecordedRequest(cause: Throwable? = null): RecordedRequest =
    takeRequest(5, TimeUnit.SECONDS)
        ?: throw AssertionError("模拟服务器在 5 秒内未收到预期请求", cause)
