package com.ysiken.music.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InnertubeClientStreamingConfigTest {

    @Test
    fun `rawClient preserves 15s callTimeout while streamingClient disables callTimeout with extended readTimeout`() {
        val client = InnertubeClient(null)

        assertEquals(15_000, client.rawClient.callTimeoutMillis)
        assertEquals(0, client.streamingClient.callTimeoutMillis)
        assertTrue(client.streamingClient.readTimeoutMillis >= 30_000)
        assertEquals(15_000, client.streamingClient.connectTimeoutMillis)
        assertEquals(15_000, client.streamingClient.writeTimeoutMillis)
        assertTrue(client.streamingClient.retryOnConnectionFailure)
    }

    @Test
    fun `userAgentForClientParam maps client identifiers and falls back to VISIONOS`() {
        val client = InnertubeClient(null)

        assertEquals(Clients.ANDROID_NO_SDK.userAgent, client.userAgentForClientParam("ANDROID"))
        assertEquals(Clients.ANDROID_NO_SDK.userAgent, client.userAgentForClientParam(" android "))
        assertEquals(Clients.IOS.userAgent, client.userAgentForClientParam("IOS"))
        assertEquals(Clients.WEB_REMIX.userAgent, client.userAgentForClientParam("WEB_REMIX"))
        assertEquals(Clients.WEB_REMIX.userAgent, client.userAgentForClientParam("WEB"))
        assertEquals(Clients.VISIONOS.userAgent, client.userAgentForClientParam("VISIONOS"))
        assertEquals(Clients.VISIONOS.userAgent, client.userAgentForClientParam(null))
        assertEquals(Clients.VISIONOS.userAgent, client.userAgentForClientParam(""))
        assertEquals(Clients.VISIONOS.userAgent, client.userAgentForClientParam("UNKNOWN"))
    }

    @Test
    fun `userAgentForStreamUrl extracts c query parameter cleanly`() {
        val client = InnertubeClient(null)

        assertEquals(
            Clients.ANDROID_NO_SDK.userAgent,
            client.userAgentForStreamUrl("https://rr1---sn-example.googlevideo.com/videoplayback?itag=140&c=ANDROID"),
        )
        assertEquals(
            Clients.IOS.userAgent,
            client.userAgentForStreamUrl("https://rr1---sn-example.googlevideo.com/videoplayback?c=IOS&itag=140"),
        )
        assertEquals(
            Clients.WEB_REMIX.userAgent,
            client.userAgentForStreamUrl("https://rr1---sn-example.googlevideo.com/videoplayback?c=WEB_REMIX"),
        )
        assertEquals(
            Clients.VISIONOS.userAgent,
            client.userAgentForStreamUrl("https://rr1---sn-example.googlevideo.com/videoplayback?itag=140"),
        )
        assertEquals(
            Clients.VISIONOS.userAgent,
            client.userAgentForStreamUrl("not-a-valid-url"),
        )
    }
}
