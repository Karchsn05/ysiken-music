package com.ysiken.music.adversarial

import com.ysiken.music.core.network.NetworkHostPolicy
import com.ysiken.music.core.network.CookieHostGuardInterceptor
import com.ysiken.music.data.auth.YouTubeCookie
import com.ysiken.music.data.auth.YouTubeCookieInterceptor
import com.ysiken.music.data.auth.YouTubeSession
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.data.jam.JamAvailability
import com.ysiken.music.data.jam.JamCommand
import com.ysiken.music.data.jam.JamInternetLink
import com.ysiken.music.data.jam.JamStatePacket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * v1.0.3 sertleştirme turu — Y2 (host allowlist + çerez kaçağı) ve Jam
 * kill-switch'inin bağımsız kırma testleri.
 *
 * Yönlendirme zinciri testi, gerçek `https://` semantiğini korumak için
 * test-only self-signed PKCS12 (`src/test/resources/tls/test-keystore.p12`)
 * ile MockWebServer TLS kullanır.
 */
class V103NetworkAndJamAdversarialTest {

    private val session = YouTubeSession(
        cookie = "SAPISID=secret-sapisid; PREF=f1=1",
        visitorData = "visitor-data-1",
    )

    private val sessionProvider = object : YouTubeSessionProvider {
        override fun currentSession(): YouTubeSession = session
    }

    // ─────────────────────────── 1. NetworkHostPolicy ───────────────────────────

    @Test
    fun `innerTube base URL rejects every lookalike and non-YouTube target`() {
        val rejected = listOf(
            "https://music.youtube.com.evil.com/",
            "https://evil-youtube.com/",
            "https://music.youtube.com@evil.com/",
            "https://music.youtube.com\\@evil.com/",
            "https://music.youtube.com%2f@evil.com/",
            "https://user:pass@youtube.com/",
            "https://music.youtube.com./",
            "https://youtube.com.",
            "https://xn--youtube-9c3c.com/",
            "http://music.youtube.com/",
            "https://youtubei.googleapis.com.evil/",
            "https://googleapis.com/",
            "https://www.youtube.com%2eevil.com/",
            "https://youtube.com%2eevil.com/",
            "https://youtube.com%00.evil.com/",
            "https://music.youtube.com%09.evil.com/",
            "",
            "not a url",
        )

        for (url in rejected) {
            assertFalse("must reject: $url", NetworkHostPolicy.isAllowedInnerTubeBaseUrl(url))
        }

        val accepted = listOf(
            "https://music.youtube.com/",
            "https://MUSIC.YOUTUBE.COM/youtubei/v1/",
            "https://www.youtube.com/youtubei/v1/",
            "https://youtubei.googleapis.com/youtubei/v1/",
            // Port pinlenmiyor: host gerçek YouTube olduğundan TLS kimliği ve
            // çerez domain'i değişmez; sızıntı değildir (Info).
            "https://music.youtube.com:444/",
        )

        for (url in accepted) {
            assertTrue("must accept: $url", NetworkHostPolicy.isAllowedInnerTubeBaseUrl(url))
        }
    }

    @Test
    fun `session host matching is dot bounded and case insensitive`() {
        assertTrue(NetworkHostPolicy.isSessionHost("music.youtube.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("MUSIC.YOUTUBE.COM"))
        assertTrue(NetworkHostPolicy.isSessionHost("accounts.google.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("youtubei.googleapis.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("rr1---sn-abc.googlevideo.com"))

        assertFalse(NetworkHostPolicy.isSessionHost("evil-youtube.com"))
        assertFalse(NetworkHostPolicy.isSessionHost("notyoutube.com"))
        assertFalse(NetworkHostPolicy.isSessionHost("youtube.com.evil.com"))
        assertFalse(NetworkHostPolicy.isSessionHost("youtube.com."))
        assertFalse(NetworkHostPolicy.isSessionHost(""))
    }

    @Test
    fun `Google URL allowlist requires https and exact allowed host`() {
        assertTrue(NetworkHostPolicy.isAllowedGoogleUrl("https://music.youtube.com"))
        assertTrue(NetworkHostPolicy.isAllowedGoogleUrl("https://WWW.YOUTUBE.COM/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("http://music.youtube.com/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("https://evil.example/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("https://youtube.com.evil.example/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("https://music.youtube.com@evil.example/"))
    }

    // ─────────────────────────── 2. Cookie kaçağı ───────────────────────────

    @Test
    fun `cookie interceptor attaches session headers only to allowlisted hosts`() {
        val interceptor = YouTubeCookieInterceptor(sessionProvider)

        val attached = proceed(
            interceptor,
            Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search")
                .header("X-Origin", "https://evil.example")
                .build(),
        )
        assertEquals(session.cookie, attached.header("Cookie"))
        assertEquals("0", attached.header("X-Goog-AuthUser"))
        // Allowlist dışı X-Origin ASLA yankılanmaz; güvenli varsayılana döner.
        assertEquals(YouTubeCookie.ORIGIN, attached.header("X-Origin"))
        assertEquals("visitor-data-1", attached.header("X-Goog-Visitor-Id"))
        assertNotNull(attached.header("Authorization"))
        assertTrue(attached.header("Authorization")!!.startsWith("SAPISIDHASH "))

        for (url in listOf(
            "https://music.youtube.com.evil.example/",
            "https://evil-youtube.com/",
            "https://googleapis.com.evil.example/",
            "https://evil.example/",
        )) {
            val forwarded = proceed(interceptor, Request.Builder().url(url).build())
            assertNull("Cookie leaked to $url", forwarded.header("Cookie"))
            assertNull("Authorization leaked to $url", forwarded.header("Authorization"))
            assertNull("X-Origin leaked to $url", forwarded.header("X-Origin"))
        }
    }

    @Test
    fun `host guard strips every sensitive header on a foreign hop`() {
        val guard = CookieHostGuardInterceptor()
        val foreign = Request.Builder()
            .url("https://evil.example/steal")
            .header("Cookie", session.cookie)
            .header("Authorization", "SAPISIDHASH 1_deadbeef")
            .header("X-Goog-AuthUser", "0")
            .header("X-Origin", YouTubeCookie.ORIGIN)
            .header("X-Goog-Visitor-Id", "visitor-data-1")
            .build()

        val stripped = proceed(guard, foreign)
        for (header in listOf(
            "Cookie",
            "Authorization",
            "X-Goog-AuthUser",
            "X-Origin",
            "X-Goog-Visitor-Id",
        )) {
            assertNull("$header must be stripped on foreign host", stripped.header(header))
        }

        val allowed = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/search")
            .header("Cookie", session.cookie)
            .build()
        assertEquals(session.cookie, proceed(guard, allowed).header("Cookie"))

        // Session host olsa bile cleartext'e oturum başlığı taşınmaz.
        val cleartext = Request.Builder()
            .url("http://music.youtube.com/youtubei/v1/search")
            .header("Cookie", session.cookie)
            .build()
        assertNull(
            "cleartext session-host request must not carry Cookie",
            proceed(guard, cleartext).header("Cookie"),
        )
    }

    @Test
    fun `redirect hop to a foreign host receives no session headers`() {
        val firstHop = MockWebServer()
        val foreignHop = MockWebServer()
        val (sslContext, trustManager) = testSslContext()
        firstHop.useHttps(sslContext.socketFactory, false)
        foreignHop.useHttps(sslContext.socketFactory, false)
        firstHop.start()
        foreignHop.start()
        try {
            firstHop.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", foreignHop.url("/steal").toString()),
            )
            foreignHop.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            val client = OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { _, _ -> true }
                .dns(
                    object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> =
                            if (hostname == "music.youtube.com") {
                                listOf(InetAddress.getByName("127.0.0.1"))
                            } else {
                                Dns.SYSTEM.lookup(hostname)
                            }
                    },
                )
                .addInterceptor(YouTubeCookieInterceptor(sessionProvider))
                .addNetworkInterceptor(CookieHostGuardInterceptor())
                .build()

            client.newCall(
                Request.Builder()
                    .url("https://music.youtube.com:${firstHop.port}/youtubei/v1/search")
                    .build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
            }

            val allowedRequest = firstHop.takeRequest()
            assertNotNull(
                "allowlisted first hop must carry the session cookie",
                allowedRequest.getHeader("Cookie"),
            )
            assertNotNull(
                "allowlisted first hop must carry Authorization",
                allowedRequest.getHeader("Authorization"),
            )

            val foreignRequest = foreignHop.takeRequest()
            assertNull("redirect hop leaked Cookie", foreignRequest.getHeader("Cookie"))
            assertNull("redirect hop leaked Authorization", foreignRequest.getHeader("Authorization"))
            assertNull("redirect hop leaked X-Goog-AuthUser", foreignRequest.getHeader("X-Goog-AuthUser"))
            assertNull("redirect hop leaked X-Origin", foreignRequest.getHeader("X-Origin"))
            assertNull("redirect hop leaked X-Goog-Visitor-Id", foreignRequest.getHeader("X-Goog-Visitor-Id"))
        } finally {
            firstHop.shutdown()
            foreignHop.shutdown()
        }
    }

    // ─────────────────────────── 3. Jam kill-switch ───────────────────────────

    @Test
    fun `jam internet link is fully inert while the kill switch is off`() = runBlocking {
        val previous = JamAvailability.enabled
        JamAvailability.enabled = false
        try {
            val link = JamInternetLink(room = "SECRET-ROOM", isHost = true)

            // Guard yoksa Paho broker bağlantısı denenir ve bu timeout'a takılır.
            withTimeout(2_000) { link.connect() }

            link.publishState(JamStatePacket())
            withTimeout(1_000) {
                assertFalse(link.publishStateImportant(JamStatePacket()))
            }
            withTimeout(1_000) {
                assertFalse(link.publishCommand(JamCommand(token = "SECRET-ROOM", action = "ping")))
            }
        } finally {
            JamAvailability.enabled = previous
        }
    }

    // ─────────────────────────── yardımcılar ───────────────────────────

    private fun testSslContext(): Pair<SSLContext, X509TrustManager> {
        val password = "changeit".toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12")
        val resource = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("tls/test-keystore.p12"),
        ) { "test TLS keystore missing" }
        resource.use { keyStore.load(it, password) }

        val keyManagerFactory = KeyManagerFactory
            .getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore, password) }
        val trustManagerFactory = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }
        val trustManager = trustManagerFactory.trustManagers
            .filterIsInstance<X509TrustManager>()
            .single()
        val context = SSLContext.getInstance("TLS").apply {
            init(keyManagerFactory.keyManagers, trustManagerFactory.trustManagers, null)
        }
        return context to trustManager
    }

    private fun proceed(interceptor: Interceptor, request: Request): Request {
        var forwarded: Request? = null
        interceptor.intercept(
            object : Interceptor.Chain {
                override fun request(): Request = request

                override fun proceed(request: Request): Response {
                    forwarded = request
                    return Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                        .build()
                }

                override fun connection(): Connection? = null

                override fun call(): okhttp3.Call =
                    throw UnsupportedOperationException("call() not used in interceptor test")

                override fun connectTimeoutMillis(): Int = 0

                override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

                override fun readTimeoutMillis(): Int = 0

                override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

                override fun writeTimeoutMillis(): Int = 0

                override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            },
        )
        return checkNotNull(forwarded) { "interceptor did not call chain.proceed()" }
    }
}
