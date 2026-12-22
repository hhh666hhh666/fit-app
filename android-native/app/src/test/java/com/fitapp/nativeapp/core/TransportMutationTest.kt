package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class TransportMutationTest {
    @Test fun putLostResponseIsNotReplayedAndExplicitReadCanRecover() {
        assertLostMutationIsNotReplayedAndReadRecovers(
            method = "PUT",
            path = "/workouts/4",
            body = json().asBody()
        )
    }

    @Test fun deleteLostResponseIsNotReplayedAndExplicitReadCanRecover() {
        assertLostMutationIsNotReplayedAndReadRecovers(
            method = "DELETE",
            path = "/workouts/4",
            body = null
        )
    }

    private fun assertLostMutationIsNotReplayedAndReadRecovers(
        method: String,
        path: String,
        body: RequestBody?
    ) {
        MockWebServer().use { server ->
            val transport = Transport(server.url("/api").toString())
            fun call(requestMethod: String, requestBody: RequestBody?): Any? = runBlocking {
                transport.execute("sample", requestMethod, path, requestBody, "test")
            }

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            // Queue the read response now so an unexpected replay fails immediately.
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{"id":4}}"""))
            val failure = assertThrows(IOException::class.java) { call(method, body) }
            assertEquals(1, server.requestCount)
            val mutationRequest = takeRequestBounded(server)
            assertEquals(method, mutationRequest.method)
            assertEquals("/api$path", mutationRequest.path)

            val error = RequestKind.forRequest(method, path).failure(failure)
            assertEquals(-1, error.code)
            assertTrue(error.message.contains("写入结果未确认"))

            assertEquals(4, (call("GET", null) as Obj).getInt("id"))
            assertEquals(2, server.requestCount)
            val recoveryRequest = takeRequestBounded(server)
            assertEquals("GET", recoveryRequest.method)
            assertEquals("/api$path", recoveryRequest.path)
        }
    }

    private fun takeRequestBounded(server: MockWebServer): RecordedRequest =
        server.takeRequest(5, TimeUnit.SECONDS)
            ?: throw AssertionError("MockWebServer did not receive the expected request within 5 seconds")
}
