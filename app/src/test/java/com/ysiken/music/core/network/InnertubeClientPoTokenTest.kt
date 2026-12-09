package com.ysiken.music.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InnertubeClientPoTokenTest {

    @Test
    fun `non-null poToken is url-encoded as pot query param after prettyPrint and body unchanged`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))

            val client = InnertubeClient(null)
            val body = buildJsonObject { put("videoId", "abc123") }

            client.post(
                endpoint = "player",
                client = testClient(server),
                body = body,
                poToken = "abc+def/=",
            )
            client.post(
                endpoint = "player",
                client = testClient(server),
                body = body,
                poToken = null,
            )

            val withToken = server.takeRequest()
            val withoutToken = server.takeRequest()
            val withTokenBody = withToken.body.readUtf8()
            val withoutTokenBody = withoutToken.body.readUtf8()

            assertEquals(
                "/youtubei/v1/player?prettyPrint=false&pot=abc%2Bdef%2F%3D",
                withToken.path,
            )
            assertEquals("/youtubei/v1/player?prettyPrint=false", withoutToken.path)
            assertFalse(withoutToken.path.orEmpty().contains("pot="))
            assertEquals(normalizedBody(withTokenBody), normalizedBody(withoutTokenBody))
            assertFalse(withTokenBody.contains("abc+def/="))
        }
    }

    @Test
    fun `null poToken adds no pot param`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))

            InnertubeClient(null).post(
                endpoint = "player",
                client = testClient(server),
                body = buildJsonObject { put("videoId", "abc123") },
            )

            val request = server.takeRequest()
            assertEquals("/youtubei/v1/player?prettyPrint=false", request.path)
            assertTrue(request.path.orEmpty().contains("prettyPrint=false"))
        }
    }

    /**
     * Gövde karşılaştırması: `utcOffsetMinutes` duvar saatine bağlı olduğu için
     * iki çağrı arasında dakika sınırına denk gelse bile yalnızca o alan
     * normalize edilir; pot'un gövdeyi değiştirmediğini kanıtlar.
     */
    private fun normalizedBody(body: String): JsonObject {
        val parsed = InnertubeClient(null).json.parseToJsonElement(body) as JsonObject
        val context = parsed["context"] as? JsonObject ?: return parsed
        val clientObj = context["client"] as? JsonObject ?: return parsed
        val normalizedClient = JsonObject(clientObj.filterKeys { it != "utcOffsetMinutes" })
        val normalizedContext = JsonObject(context.mapValues { (k, v) -> if (k == "client") normalizedClient else v })
        return JsonObject(parsed.mapValues { (k, v) -> if (k == "context") normalizedContext else v })
    }

    private fun testClient(server: MockWebServer) = ClientContext(
        clientName = "TEST",
        clientVersion = "1",
        clientIndex = "1",
        userAgent = "test",
        baseUrl = server.url("/youtubei/v1/").toString(),
    )
}
