package com.ysiken.music.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * Retry-After kontratı: `parseRetryAfterMs` saf çözümlemesi; 429/503 +
 * Retry-After tek istekte kalır ve başlık [HttpStatusException.retryAfterMs]
 * ile üst katmana taşınır; 429 başlıksız ve 408 (başlıklı) mevcut D5
 * davranışını korur.
 */
class InnertubeRetryAfterTest {

    /** `Wed, 21 Oct 2015 07:28:00 GMT` anının epoch ms karşılığı. */
    private val httpDateMs = 1_445_412_480_000L
    private val httpDate = "Wed, 21 Oct 2015 07:28:00 GMT"

    @Test
    fun `parseRetryAfterMs null and blank return null`() {
        assertNull(parseRetryAfterMs(null, nowMs = 0L))
        assertNull(parseRetryAfterMs("", nowMs = 0L))
        assertNull(parseRetryAfterMs("   ", nowMs = 0L))
    }

    @Test
    fun `parseRetryAfterMs integer seconds converts to millis`() {
        assertEquals(120_000L, parseRetryAfterMs("120", nowMs = 0L))
        assertEquals(2_000L, parseRetryAfterMs("2", nowMs = 0L))
        assertEquals(0L, parseRetryAfterMs("0", nowMs = 0L))
    }

    @Test
    fun `parseRetryAfterMs negative seconds clamp to zero`() {
        assertEquals(0L, parseRetryAfterMs("-5", nowMs = 0L))
    }

    @Test
    fun `parseRetryAfterMs HTTP-date returns remaining millis`() {
        assertEquals(90_000L, parseRetryAfterMs(httpDate, nowMs = httpDateMs - 90_000L))
        assertEquals(0L, parseRetryAfterMs(httpDate, nowMs = httpDateMs))
        // Geçmiş tarih: negatif fark 0'a kıstalanır.
        assertEquals(0L, parseRetryAfterMs(httpDate, nowMs = httpDateMs + 60_000L))
    }

    @Test
    fun `parseRetryAfterMs invalid header returns null`() {
        assertNull(parseRetryAfterMs("not-a-date", nowMs = 0L))
        assertNull(parseRetryAfterMs("12x", nowMs = 0L))
    }

    @Test
    fun `parseRetryAfterMs caps at ten minutes`() {
        assertEquals(600_000L, MAX_RETRY_AFTER_MS)
        assertEquals(600_000L, InnertubeClient.MAX_RETRY_AFTER_MS)
        assertEquals(600_000L, parseRetryAfterMs("3600", nowMs = 0L))
        assertEquals(
            600_000L,
            parseRetryAfterMs(httpDate, nowMs = httpDateMs - 3_600_000L),
        )
    }

    @Test
    fun `429 with Retry-After is not retried and carries retryAfterMs`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .setHeader("Retry-After", "2"),
            )

            try {
                InnertubeClient(null).post(
                    endpoint = "search",
                    client = testClient(server),
                    body = buildJsonObject {},
                )
                fail("HTTP 429 + Retry-After, HttpStatusException vermeliydi")
            } catch (e: HttpStatusException) {
                assertEquals(429, e.statusCode)
                assertEquals(2000L, e.retryAfterMs)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `503 with Retry-After is not retried and carries retryAfterMs`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(503)
                    .setHeader("Retry-After", "2"),
            )

            try {
                InnertubeClient(null).post(
                    endpoint = "search",
                    client = testClient(server),
                    body = buildJsonObject {},
                )
                fail("HTTP 503 + Retry-After, HttpStatusException vermeliydi")
            } catch (e: HttpStatusException) {
                assertEquals(503, e.statusCode)
                assertEquals(2000L, e.retryAfterMs)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `429 without Retry-After keeps existing final 4xx behaviour`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429))

            try {
                InnertubeClient(null).post(
                    endpoint = "search",
                    client = testClient(server),
                    body = buildJsonObject {},
                )
                fail("HTTP 429, HttpStatusException vermeliydi")
            } catch (e: HttpStatusException) {
                assertEquals(429, e.statusCode)
                assertNull(e.retryAfterMs)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `408 with Retry-After keeps existing retry behaviour`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(408)
                    .setHeader("Retry-After", "1"),
            )
            server.enqueue(
                MockResponse().setBody("""{"responseContext":{"visitorData":"fresh"}}"""),
            )
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))

            val result = InnertubeClient(null).post(
                endpoint = "search",
                client = testClient(server),
                body = buildJsonObject {},
            )

            assertEquals("true", result["ok"].toString())
            assertEquals(3, server.requestCount)
        }
    }

    private fun testClient(server: MockWebServer) = ClientContext(
        clientName = "TEST",
        clientVersion = "1",
        clientIndex = "1",
        userAgent = "test",
        baseUrl = server.url("/youtubei/v1/").toString(),
    )
}
