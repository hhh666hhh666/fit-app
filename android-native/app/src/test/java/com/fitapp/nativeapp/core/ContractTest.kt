package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class ContractTest {
    @Test fun readAfterWriteCannotRaiseAnUncertainWrite() {
        for ((method, path) in listOf("GET" to "/workouts/4", "GET" to "/workouts/month-summary",
            "TEXT" to "/agent/docs", "POST" to "/auth/login")) {
            val kind = RequestKind.forRequest(method, path)
            for (cause in listOf(java.io.IOException(), java.net.SocketTimeoutException(),
                ApiError(-1, "请求结果未确认"))) {
                val failure = kind.failure(cause)
                assertNotEquals(-1, failure.code)
                assertFalse(failure.message.contains("未确认"))
            }
        }
        assertTrue(RequestKind.PICTURE.failure(java.io.EOFException()).message.contains("图片"))
        for (kind in RequestKind.entries) {
            for (code in listOf(401, 403, 429, 400)) {
                val denied = ApiError(code, "拒绝")
                assertSame(denied, kind.failure(denied))
            }
        }
        for (method in listOf("POST", "PUT", "DELETE")) {
            val kind = RequestKind.forRequest(method, "/workouts")
            assertEquals(-1, kind.failure(java.io.EOFException()).code)
        }
        assertEquals(RequestKind.WRITE, RequestKind.forRequest("POST", "/auth/register"))
    }

    @Test fun businessRejectionIsNotANetworkFailureOrAnUnknownWrite() {
        val body = """{"code":1000,"message":"用户名或密码不正确"}"""
        val rejected = assertThrows(ApiError::class.java) { Protocol.decode(200, body) }
        assertEquals(1000, rejected.code)
        assertEquals("用户名或密码不正确", RequestKind.LOGIN.failure(rejected).message)
        assertSame(rejected, RequestKind.WRITE.failure(rejected))
        for ((status, response) in listOf(503 to body, 200 to """{"code":503}""", 200 to "{}")) {
            val failure = assertThrows(ApiError::class.java) { Protocol.decode(status, response) }
            assertEquals(-1, RequestKind.WRITE.failure(failure).code)
            assertEquals(-2, RequestKind.LOGIN.failure(failure).code)
        }
    }

    @Test fun envelopeAndDates() {
        val item=Protocol.decode(200,"""{"code":0,"data":{"extra":1,"maybe":null}}""") as Obj
        assertEquals("default",item.str("maybe","default"))
        assertEquals(1,item.getInt("extra"))
        assertEquals(localTimestamp("2026-10-01T12:13:14"),localTimestamp("2026-10-01 12:13:14"))
        assertEquals("dev",clientVersion(true,"1.2.3"))
        assertEquals("1.2.3",clientVersion(false,"1.2.3"))
        assertEquals(-1,assertThrows(ApiError::class.java){ Protocol.decode(200,"{}") }.code)
        assertEquals(403,assertThrows(ApiError::class.java){ Protocol.decode(403,"") }.code)
    }

    private val expectedVersion = when (BuildConfig.BUILD_TYPE) {
        "debug" -> "dev"
        "qa", "release", "updateTest" -> BuildConfig.VERSION_NAME
        else -> error("未覆盖的构建类型")
    }

    @Test fun diagnosticSummaryUsesVariantVersion() {
        assertEquals("Android · $expectedVersion\n操作编号 test",diagnosticSummary("test"))
        assertEquals("dev",clientVersion(false,"0.1.0-debug"))
    }

    @Test fun idleConnectionIsRetiredBeforeTheNextRequest() {
        MockWebServer().use { server ->
            val transport = Transport(server.startTestApi(), idleSeconds = 1)
            fun read(): Int {
                server.enqueue(MockResponse().setBody("""{"code":0,"data":1}"""))
                runBlocking { transport.execute("sample", "GET", "/plans", null, "test") }
                return server.awaitRecordedRequest().sequenceNumber
            }
            assertEquals(0, read())
            assertEquals(1, read())
            Thread.sleep(1600)
            assertEquals(0, read())
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun lostResponsesAreNotReplayedAndExplicitReadCanRecover() {
        MockWebServer().use { server ->
            val transport = Transport(server.startTestApi())
            fun call(method: String, path: String): Any? = runBlocking {
                transport.execute("sample", method, path, if (method == "POST") json().asBody() else null, "test")
            }
            for ((method, path) in listOf("POST" to "/workouts", "GET" to "/workouts/4")) {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
                val failure = assertThrows(java.io.IOException::class.java) { call(method, path) }
                val request = server.awaitRecordedRequest(failure)
                assertEquals(method, request.method)
                assertEquals("/api$path", request.path)
                val error = RequestKind.forRequest(method, path).failure(failure)
                assertEquals(method == "POST", error.code == -1)
                assertEquals(method == "POST", error.message.contains("写入"))
            }
            assertEquals(2, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{"id":4}}"""))
            assertEquals(4, (call("GET", "/workouts/4") as Obj).getInt("id"))
            assertEquals("GET", server.awaitRecordedRequest().method)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun imageAuthAndOperationHeaders() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody("""{"code":401}"""))
            val target=File.createTempFile("remote","part")
            try {
                val api=Transport(server.startTestApi())
                val error=assertThrows(ApiError::class.java) { runBlocking { api.download("test","/diet/photos/1",target) } }
                assertEquals(401,error.code)
                assertEquals(0L,target.length())
                val request=server.awaitRecordedRequest()
                assertEquals("/api/diet/photos/1",request.path)
                assertEquals("Bearer test",request.getHeader("Authorization"))
                assertEquals("ANDROID",request.getHeader("X-Client-Type"))
                assertEquals(expectedVersion,request.getHeader("X-Client-Version"))
                assertNotNull(request.getHeader("X-Operation-Id"))
            } finally { target.delete() }
        }
    }

    @Test fun foodViewsLeaveSnapshotsIntact() {
        assertFalse(invalidatesSnapshots("POST","/foods/123/view"))
        assertTrue(invalidatesSnapshots("POST","/foods/123/favorite"))
        assertTrue(invalidatesSnapshots("PUT","/foods/123"))
        assertTrue(invalidatesSnapshots("DELETE","/foods/123/view"))
        assertTrue(invalidatesSnapshots("POST","/diary/photos"))
    }

    @Test fun avatarQuerySeparator() {
        val path="/account/avatars/7/image"
        assertEquals("$path?v=42",versionedAvatarPath(path,"42"))
        assertEquals("$path?kind=crop&v=42",versionedAvatarPath("$path?kind=crop","42"))
        assertEquals(path,versionedAvatarPath(path,""))
    }

    @Test fun cropsAndQualityBoundaries() {
        val box=cropBox(1500,3000,2f,1.2f,-1f)
        assertEquals(750,box.getInt("size"))
        assertEquals(750,box.getInt("x"))
        assertEquals(0,box.getInt("y"))
        assertEquals("small",originalMode(json(),2097152,true))
        assertNull(originalMode(json(),2097153,true))
        assertNull(originalMode(json("smallPhotoOriginal" to false),1,true))
        assertEquals("lossless",originalMode(json("photoQuality" to "lossless"),30000000,true))
    }

    @Test fun motionReplacementPreservesTailAndRejectsCorruption() {
        val files=List(3) { File.createTempFile("motion",".jpg") }
        val (source,jpeg,result)=files
        try {
            val cover=byteArrayOf(-1,-40,-1,-38,1,2,-1,-39)
            val video=ByteBuffer.allocate(28).apply {
                putInt(8);putInt(0x66747970);putInt(8);putInt(0x6d6f6f76)
                putInt(12);putInt(0x6d646174);putInt(12345)
            }.array()
            source.writeBytes(cover+video)
            jpeg.writeBytes(cover)
            assertNull(inspectMotion(jpeg))
            val clip=Clip(cover.size.toLong(),video.size.toLong(),"100000")
            clip.pack(source,jpeg,result)
            val packed=inspectMotion(result)!!
            assertEquals(clip.timestamp,packed.timestamp)
            assertArrayEquals(video,result.readBytes().copyOfRange(packed.start.toInt(),result.length().toInt()))
            result.appendBytes(byteArrayOf(0))
            assertThrows(IllegalArgumentException::class.java){inspectMotion(result)}
        } finally { files.forEach { it.delete() } }
    }
}
