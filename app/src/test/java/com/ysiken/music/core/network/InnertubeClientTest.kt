package com.ysiken.music.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class InnertubeClientTest {

    @Test
    fun `transient HTTP 408 is retried`() = runBlocking {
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

            val requestPaths = List(server.requestCount) { server.takeRequest().path }
            assertEquals(
                listOf(
                    "/youtubei/v1/search?prettyPrint=false",
                    "/youtubei/v1/visitor_id?prettyPrint=false",
                    "/youtubei/v1/search?prettyPrint=false",
                ),
                requestPaths,
            )
            assertEquals("true", result["ok"].toString())
        }
    }

    @Test
    fun `malformed successful response is retried instead of escaping as parser error`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{not-json"))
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

    @Test
    fun `permanent client HTTP errors are not retried`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429))

            try {
                InnertubeClient(null).post(
                    endpoint = "search",
                    client = testClient(server),
                    body = buildJsonObject {},
                )
                fail("HTTP 429 should be returned without retry")
            } catch (_: IOException) {
                assertEquals(1, server.requestCount)
            }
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
