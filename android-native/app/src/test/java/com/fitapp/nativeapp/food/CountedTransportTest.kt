package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

class CountedTransportTest {
    private val path = "/diet/meals/counted"

    private fun restoredDinner(): Eating {
        val midnight = LocalDateTime.of(2027, 1, 1, 0, 0)
        val start = midnight.minusMinutes(5)
        val session = Eating(start.toLocalDate().toString(), mealClock(start.toLocalTime()),
            mealByClock(start.toLocalTime()), listOf(
                CountFood(json("id" to 42, "name" to "吐司", "kcal" to 250), 3, "片", 35.0),
                CountFood(json("id" to 88, "name" to "酸奶")),
                CountFood(json("name" to "肉包", "kcal" to 240, "protein" to 8.5, "carb" to 32,
                    "fat" to 8, "sodium" to 350), 2, "个", 55.5),
                CountFood(json("name" to "玉米", "kcal" to 112), 0, "段", 40.0)
            ))
        assertEquals("snack", session.meal)
        val dinner = Eating.restore(requireNotNull(session.draft())).copy(meal = "dinner")
        return Eating.restore(dinner.snapshot())
    }

    private fun Transport.call(method: String, url: String, body: Obj? = null) = runBlocking {
        withTimeout(5000L) { execute("", method, url, body?.asBody(), "counted-$method") }
    }

    private fun MockWebServer.recorded() = takeRequest(5, TimeUnit.SECONDS)
        ?: throw AssertionError("未收到预期请求")

    private fun failedPost(server: MockWebServer, transport: Transport, payload: Obj): ApiError {
        val failure = assertThrows(IOException::class.java) { transport.call("POST", path, payload) }
        assertEquals(1, server.requestCount)
        val request = server.recorded()
        assertEquals("POST", request.method)
        assertEquals("/api$path", request.path)
        assertEquals("counted-POST", request.getHeader("X-Operation-Id"))
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))

        val body = Obj(request.body.readUtf8())
        assertEquals("2026-12-31", body.getString("date"))
        assertEquals("23:55", body.getString("time"))
        assertEquals("dinner", body.getString("meal"))
        val items = body.getJSONArray("items").objects()
        assertEquals(2, items.size)
        val (library, temporary) = items
        assertEquals(setOf("foodId", "grams", "portionUnit", "portionGrams"), library.keySet())
        assertEquals(42L, library.getLong("foodId"))
        assertEquals("片", library.getString("portionUnit"))
        assertEquals(35.0, library.getDouble("portionGrams"), 0.0)
        assertEquals(105.0, library.getDouble("grams"), 0.0)
        assertFalse(temporary.has("foodId"))
        assertEquals("肉包", temporary.getString("name"))
        assertEquals("个", temporary.getString("portionUnit"))
        assertEquals(55.5, temporary.getDouble("portionGrams"), 0.0)
        assertEquals(111.0, temporary.getDouble("grams"), 0.0)
        assertEquals(listOf(240.0, 8.5, 32.0, 8.0, 350.0),
            listOf("kcal", "protein", "carb", "fat", "sodium").map { temporary.getDouble(it) })
        return RequestKind.forRequest("POST", path).failure(failure)
    }

    @Test(timeout = 20000) fun lostReplyKeepsPendingBatchAndOnlyExplicitDayReadFollows() {
        val dinner = restoredDinner()
        val payload = dinner.request()
        val snapshot = dinner.copy(pending = true).snapshot()
        MockWebServer().use { server ->
            val transport = Transport(server.url("/api").toString())
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            // 预先排入次日核对的响应，若误重发 POST 会立即暴露。
            server.enqueue(MockResponse().setBody("""{"code":0,"data":{"date":"2026-12-31","meals":[
                {"meal":"dinner","items":[{"id":71,"grams":105},{"id":72,"grams":111}]}]}}"""))
            val error = failedPost(server, transport, payload)
            assertEquals(-1, error.code)
            assertTrue(error.message.contains("写入结果未确认"))

            val pending = Eating.restore(snapshot)
            assertTrue(pending.pending)
            assertEquals(listOf(3, 0, 2, 0), pending.foods.map { it.count })
            assertEquals("23:55", pending.time)
            assertThrows(IllegalArgumentException::class.java) { pending.request() }
            val day = transport.call("GET", "/diet?date=${pending.date}") as Obj
            assertEquals(pending.date, day.getString("date"))
            assertEquals(listOf(105.0, 111.0),
                day.dayMeal(pending.meal).arr("items").objects().map { it.getDouble("grams") })
            assertEquals(2, server.requestCount)
            val read = server.recorded()
            assertEquals("GET", read.method)
            assertEquals("/api/diet?date=2026-12-31", read.path)
            assertEquals("counted-GET", read.getHeader("X-Operation-Id"))
        }
    }

    @Test(timeout = 20000) fun explicitRejectionPreservesServerCodeAndMessageWithoutReplay() {
        for ((status, code) in listOf(200 to 1000, 400 to 400)) {
            MockWebServer().use { server ->
                val transport = Transport(server.url("/api").toString())
                server.enqueue(MockResponse().setResponseCode(status)
                    .setBody("""{"code":$code,"message":"该条目不可用"}"""))
                server.enqueue(MockResponse().setBody("""{"code":0}"""))
                val error = failedPost(server, transport, restoredDinner().request())
                assertEquals(code, error.code)
                assertEquals("该条目不可用", error.message)
            }
        }
    }
}
