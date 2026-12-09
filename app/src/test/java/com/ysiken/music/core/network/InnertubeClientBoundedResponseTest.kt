package com.ysiken.music.core.network

import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * `ResponseBody.readBounded` kontratı: küçük gövdeler sınır altında ve tam
 * sınırda kabul edilir; sınır aşımı hem bilinen `Content-Length` hem de
 * akış üzerinden ([BufferedSource.request]) reddedilir ve mesajda etiket
 * yer alır. Testler küçük özel sınırlarla çalışır; gerçek 16/32 MiB
 * gövdeler üretilmez.
 */
class InnertubeClientBoundedResponseTest {

    @Test
    fun `small body under limit is read normally`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("hello"))

            getResponse(server).use { response ->
                val bytes = response.body!!.readBounded(maxBytes = 1024, label = "test-label")
                assertEquals("hello", bytes.decodeToString())
            }
        }
    }

    @Test
    fun `body over custom limit throws with label in message`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("x".repeat(100)))

            getResponse(server).use { response ->
                try {
                    response.body!!.readBounded(maxBytes = 64, label = "test-label")
                    fail("100 baytlık gövde, 64 baytlık sınırla IOException vermeliydi")
                } catch (e: IOException) {
                    assertTrue(e.message.orEmpty().contains("test-label"))
                    assertTrue(e.message.orEmpty().contains("64"))
                }
            }
        }
    }

    @Test
    fun `content length above limit is rejected before reading body`() {
        MockWebServer().use { server ->
            // Bildirilen Content-Length (1000) gövdenin kendisinden (4 bayt)
            // büyüktür: yardımcı gövdeyi okumadan, başlığa bakarak reddetmelidir.
            // Başlık kontrolü olmasaydı okuma, var olmayan baytları bekleyerek
            // farklı bir hatayla sonuçlanırdı.
            server.enqueue(
                MockResponse()
                    .setBody("abcd")
                    .setHeader("Content-Length", "1000"),
            )

            getResponse(server).use { response ->
                assertEquals(1000L, response.body!!.contentLength())
                try {
                    response.body!!.readBounded(maxBytes = 64, label = "test-label")
                    fail("Content-Length sınırı aşan yanıt, gövde okunmadan reddedilmeliydi")
                } catch (e: IOException) {
                    assertTrue(e.message.orEmpty().contains("test-label"))
                    assertTrue(e.message.orEmpty().contains("boyut sınırını aştı"))
                }
            }
        }
    }

    @Test
    fun `body exactly at limit is accepted`() {
        MockWebServer().use { server ->
            val expected = "y".repeat(64)
            server.enqueue(MockResponse().setBody(expected))

            getResponse(server).use { response ->
                val bytes = response.body!!.readBounded(maxBytes = 64, label = "test-label")
                assertEquals(expected, bytes.decodeToString())
            }
        }
    }

    @Test
    fun `unknown content length over limit is rejected through bounded source probe`() {
        // Content-Length bilinmediğinde sınır aşımı, Okio tamponunun
        // `maxBytes + 1` probuyla anlaşılmalıdır.
        val body = object : ResponseBody() {
            private val buffer = Buffer().writeUtf8("z".repeat(100))

            override fun contentType(): MediaType? = null

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffer
        }

        try {
            body.readBounded(maxBytes = 64, label = "stream-label")
            fail("Bilinmeyen uzunluklu 100 baytlık gövde, 64 baytlık sınırla reddedilmeliydi")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("stream-label"))
        }
    }

    @Test
    fun `documented response size constants`() {
        assertEquals(16L * 1024 * 1024, InnertubeClient.MAX_API_RESPONSE_BYTES)
        assertEquals(16L * 1024 * 1024, InnertubeClient.MAX_HTML_RESPONSE_BYTES)
        assertEquals(32L * 1024 * 1024, InnertubeClient.MAX_SCRIPT_BYTES)
    }

    private fun getResponse(server: MockWebServer): Response {
        val request = Request.Builder().url(server.url("/")).build()
        val response = OkHttpClient().newCall(request).execute()
        assertNotNull(response.body)
        return response
    }
}
