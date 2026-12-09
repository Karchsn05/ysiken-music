package com.ysiken.music.data.updater

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

@RunWith(RobolectricTestRunner::class)
class UpdateApkDownloaderTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var updatesDir: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        updatesDir = UpdateApkDownloader.updatesDir(context)
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
        runCatching { server.shutdown() }
    }

    @Test
    fun `200 OK writes target apk, verifies sha256, purges stale files, and deletes part`() = runBlocking {
        val stalePart = File(updatesDir, "old.apk.part").apply { writeText("stale") }
        val staleApk = File(updatesDir, "old.apk").apply { writeText("old-apk") }
        val payload = "ysiken-valid-apk-payload-0123456789".toByteArray()
        val expectedSha256 = sha256Hex(payload)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload)),
        )

        val progressEvents = mutableListOf<Pair<Long, Long>>()
        val downloader = testDownloader()
        val downloaded = downloader.download(
            context = context,
            downloadUrl = server.url("/ysiken.apk").toString(),
            fileName = "ysiken-1.0.4.apk",
        ) { read, total ->
            progressEvents += read to total
        }

        assertEquals(File(updatesDir.canonicalFile, "ysiken-1.0.4.apk"), downloaded.canonicalFile)
        assertTrue(downloaded.isFile)
        assertArrayEquals(payload, downloaded.readBytes())
        assertTrue(UpdateInstaller.sha256Matches(downloaded, expectedSha256))
        assertFalse(File(updatesDir, "ysiken-1.0.4.apk.part").exists())
        assertFalse(stalePart.exists())
        assertFalse(staleApk.exists())
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(payload.size.toLong() to payload.size.toLong(), progressEvents.last())
    }

    @Test
    fun `302 same-scheme redirect succeeds`() = runBlocking {
        val payload = "redirected-apk".toByteArray()
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/cdn/app.apk").toString()),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload)),
        )

        val downloaded = testDownloader().download(
            context = context,
            downloadUrl = server.url("/release/app.apk").toString(),
            fileName = "app.apk",
        )

        assertEquals(2, server.requestCount)
        assertArrayEquals(payload, downloaded.readBytes())
    }

    @Test
    fun `https to http downgrade redirect is blocked without retry`() = runBlocking {
        val (sslContext, trustManager) = testSslContext()
        val httpsServer = MockWebServer()
        httpsServer.useHttps(sslContext.socketFactory, false)
        httpsServer.start()
        try {
            httpsServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", server.url("/downgraded.apk").toString()),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("should-never-fetch"))

            val client = UpdateApkDownloader.defaultClient().newBuilder()
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { _, _ -> true }
                .build()
            val downloader = UpdateApkDownloader(
                client = client,
                backoffMillis = { 0L },
                allowCleartextHttp = false,
            )

            try {
                downloader.download(
                    context = context,
                    downloadUrl = httpsServer.url("/release.apk").toString(),
                    fileName = "release.apk",
                )
                fail("Expected HTTPS -> HTTP downgrade redirect to be rejected")
            } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
                // Beklenen: HTTPS -> HTTP redirect engellendi
            }

            assertEquals(1, httpsServer.requestCount)
            assertEquals(0, server.requestCount)
            assertFalse(File(updatesDir, "release.apk").exists())
            assertFalse(File(updatesDir, "release.apk.part").exists())
        } finally {
            httpsServer.shutdown()
        }
    }

    @Test
    fun `404 fails immediately without retry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))

        try {
            testDownloader().download(
                context = context,
                downloadUrl = server.url("/missing.apk").toString(),
                fileName = "missing.apk",
            )
            fail("Expected 404 failure")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }

        assertEquals(1, server.requestCount)
        assertFalse(File(updatesDir, "missing.apk").exists())
        assertFalse(File(updatesDir, "missing.apk.part").exists())
    }

    @Test
    fun `500 retries up to maxRetries then fails`() = runBlocking {
        repeat(3) {
            server.enqueue(MockResponse().setResponseCode(500))
        }

        try {
            testDownloader(maxRetries = 2).download(
                context = context,
                downloadUrl = server.url("/flaky.apk").toString(),
                fileName = "flaky.apk",
            )
            fail("Expected 500 failure after retries")
        } catch (_: IOException) {
            // Beklenen davranış
        }

        assertEquals(3, server.requestCount)
        assertFalse(File(updatesDir, "flaky.apk").exists())
        assertFalse(File(updatesDir, "flaky.apk.part").exists())
    }

    @Test
    fun `500 succeeds on retry`() = runBlocking {
        val payload = "recovered-apk".toByteArray()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val file = testDownloader(maxRetries = 2).download(
            context = context,
            downloadUrl = server.url("/recover.apk").toString(),
            fileName = "recover.apk",
        )

        assertEquals(3, server.requestCount)
        assertArrayEquals(payload, file.readBytes())
    }

    @Test
    fun `socket timeout retries and cleans up part file`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(500, TimeUnit.MILLISECONDS)
            .readTimeout(150, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
        val downloader = UpdateApkDownloader(
            client = fastTimeoutClient,
            backoffMillis = { 0L },
            maxRetries = 1,
            allowCleartextHttp = true,
        )

        try {
            downloader.download(
                context = context,
                downloadUrl = server.url("/timeout.apk").toString(),
                fileName = "timeout.apk",
            )
            fail("Expected timeout IOException")
        } catch (_: IOException) {
            // Beklenen davranış
        }

        assertEquals(2, server.requestCount)
        assertFalse(File(updatesDir, "timeout.apk").exists())
        assertFalse(File(updatesDir, "timeout.apk.part").exists())
    }

    @Test
    fun `truncated stream rejects premature EOF and deletes part file`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("short")
                .setHeader("Content-Length", "4096")
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )

        try {
            testDownloader(maxRetries = 0).download(
                context = context,
                downloadUrl = server.url("/truncated.apk").toString(),
                fileName = "truncated.apk",
            )
            fail("Expected truncated stream IOException")
        } catch (_: IOException) {
            // Beklenen davranış
        }

        assertFalse(File(updatesDir, "truncated.apk").exists())
        assertFalse(File(updatesDir, "truncated.apk.part").exists())
    }

    @Test
    fun `coroutine cancellation mid-stream aborts call, deletes part file, and rethrows CancellationException`() = runBlocking {
        val slowBytes = ByteArray(256 * 1024) { 0x5A }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(slowBytes))
                .throttleBody(1024, 50, TimeUnit.MILLISECONDS),
        )

        val firstChunkWritten = CompletableDeferred<Unit>()
        val downloader = testDownloader(maxRetries = 0)
        val job = async(Dispatchers.IO) {
            downloader.download(
                context = context,
                downloadUrl = server.url("/slow.apk").toString(),
                fileName = "slow.apk",
            ) { read, _ ->
                if (read > 0L) {
                    firstChunkWritten.complete(Unit)
                }
            }
        }

        withTimeout(2_000) {
            firstChunkWritten.await()
        }
        job.cancel()

        try {
            withTimeout(2_000) {
                job.await()
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // M-6: İptal yukarı fırlatılmalı
        }

        assertFalse(File(updatesDir, "slow.apk").exists())
        assertFalse(File(updatesDir, "slow.apk.part").exists())
    }

    @Test
    fun `zero byte content-length and chunked empty response are rejected without retry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        try {
            testDownloader(maxRetries = 2).download(
                context = context,
                downloadUrl = server.url("/empty-cl.apk").toString(),
                fileName = "empty-cl.apk",
            )
            fail("Expected 0-byte Content-Length rejection")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }
        assertEquals(1, server.requestCount)
        assertFalse(File(updatesDir, "empty-cl.apk").exists())
        assertFalse(File(updatesDir, "empty-cl.apk.part").exists())

        server.enqueue(MockResponse().setResponseCode(200).setChunkedBody("", 1024))
        try {
            testDownloader(maxRetries = 2).download(
                context = context,
                downloadUrl = server.url("/empty-chunked.apk").toString(),
                fileName = "empty-chunked.apk",
            )
            fail("Expected 0-byte chunked rejection")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }
        assertEquals(2, server.requestCount)
        assertFalse(File(updatesDir, "empty-chunked.apk").exists())
        assertFalse(File(updatesDir, "empty-chunked.apk.part").exists())
    }

    @Test
    fun `content-length exceeding 200 MB cap is rejected pre-stream`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("")
                .setHeader("Content-Length", (UpdateApkDownloader.MAX_APK_BYTES + 1L).toString()),
        )

        var progressCalled = false
        try {
            testDownloader(maxRetries = 2).download(
                context = context,
                downloadUrl = server.url("/huge-header.apk").toString(),
                fileName = "huge-header.apk",
            ) { _, _ ->
                progressCalled = true
            }
            fail("Expected >200 MB Content-Length rejection")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }

        assertFalse(progressCalled)
        assertEquals(1, server.requestCount)
        assertFalse(File(updatesDir, "huge-header.apk").exists())
        assertFalse(File(updatesDir, "huge-header.apk.part").exists())
    }

    @Test
    fun `streaming chunked payload exceeding maxBytes is aborted mid-stream and deletes part`() = runBlocking {
        val oversized = ByteArray(4096) { 0x33 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setChunkedBody(Buffer().write(oversized), 512),
        )

        val cappedDownloader = UpdateApkDownloader(
            client = UpdateApkDownloader.defaultClient(),
            backoffMillis = { 0L },
            maxBytes = 1024L,
            maxRetries = 2,
            allowCleartextHttp = true,
        )

        try {
            cappedDownloader.download(
                context = context,
                downloadUrl = server.url("/chunked-oversize.apk").toString(),
                fileName = "chunked-oversize.apk",
            )
            fail("Expected streaming byte cap rejection")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }

        assertEquals(1, server.requestCount)
        assertFalse(File(updatesDir, "chunked-oversize.apk").exists())
        assertFalse(File(updatesDir, "chunked-oversize.apk.part").exists())
    }

    @Test
    fun `M-7 sanitizeApkFileName and download confine target inside updatesDir`() = runBlocking {
        assertEquals("evil.apk", sanitizeApkFileName("../../evil.apk"))
        assertEquals("x.apk", sanitizeApkFileName("..\\bad\\x.apk"))
        assertEquals("ysiken-update.apk", sanitizeApkFileName(""))
        assertEquals("ysiken-update.apk", sanitizeApkFileName("   "))
        assertEquals("ysiken-update.apk", sanitizeApkFileName("."))
        assertEquals("ysiken-update.apk", sanitizeApkFileName(".."))
        assertEquals("ysiken-update.apk", sanitizeApkFileName(".apk"))
        assertEquals("ysiken-update.apk", sanitizeApkFileName("../../"))
        assertEquals("app-arm64-v8a.apk", sanitizeApkFileName("app-arm64-v8a"))
        assertEquals("my_app__v1.0_.apk", sanitizeApkFileName("my app (v1.0).apk"))

        val payload = "safe-bytes".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val target = testDownloader().download(
            context = context,
            downloadUrl = server.url("/traversal.apk").toString(),
            fileName = "../../evil.apk",
        )

        assertEquals(updatesDir.canonicalFile, target.canonicalFile.parentFile)
        assertEquals("evil.apk", target.name)
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun `cleartext http url is rejected when allowCleartextHttp is false`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("cleartext"))
        val prodDownloader = UpdateApkDownloader(
            client = UpdateApkDownloader.defaultClient(),
            backoffMillis = { 0L },
            allowCleartextHttp = false,
        )

        try {
            prodDownloader.download(
                context = context,
                downloadUrl = server.url("/plain.apk").toString(),
                fileName = "plain.apk",
            )
            fail("Expected cleartext HTTP URL to be rejected")
        } catch (_: UpdateApkDownloader.NonRetryableDownloadException) {
            // Beklenen davranış
        }

        assertEquals(0, server.requestCount)
    }

    private fun testDownloader(maxRetries: Int = 2): UpdateApkDownloader =
        UpdateApkDownloader(
            client = UpdateApkDownloader.defaultClient(),
            backoffMillis = { 0L },
            maxBytes = UpdateApkDownloader.MAX_APK_BYTES,
            maxRetries = maxRetries,
            allowCleartextHttp = true,
        )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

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
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(keyManagerFactory.keyManagers, trustManagerFactory.trustManagers, null)
        }
        return sslContext to trustManager
    }
}
