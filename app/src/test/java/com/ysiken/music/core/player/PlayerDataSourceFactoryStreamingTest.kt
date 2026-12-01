package com.ysiken.music.core.player

import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.ysiken.music.core.network.Clients
import com.ysiken.music.core.network.InnertubeClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerDataSourceFactoryStreamingTest {

    @Test
    fun `resolveStreamingHttpClient disables callTimeout while keeping rawClient at 15s`() {
        val innertubeClient = InnertubeClient()
        assertEquals(15_000, innertubeClient.rawClient.callTimeoutMillis)
        assertEquals(0, innertubeClient.streamingClient.callTimeoutMillis)
        assertTrue(innertubeClient.streamingClient.readTimeoutMillis >= 30_000)

        val resolvedClient = PlayerDataSourceFactory.resolveStreamingHttpClient(innertubeClient)
        assertEquals(0, resolvedClient.callTimeoutMillis)
        assertTrue(resolvedClient.readTimeoutMillis >= 30_000)
    }

    @Test
    fun `resolveStreamUserAgent maps c query parameter for all Innertube fallback clients`() {
        val innertubeClient = InnertubeClient()
        assertEquals(
            Clients.ANDROID_NO_SDK.userAgent,
            PlayerDataSourceFactory.resolveStreamUserAgent("https://rr1.googlevideo.com/videoplayback?c=ANDROID&itag=140", innertubeClient),
        )
        assertEquals(
            Clients.IOS.userAgent,
            PlayerDataSourceFactory.resolveStreamUserAgent("https://rr1.googlevideo.com/videoplayback?c=IOS&itag=140", innertubeClient),
        )
        assertEquals(
            Clients.WEB_REMIX.userAgent,
            PlayerDataSourceFactory.resolveStreamUserAgent("https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&itag=251", innertubeClient),
        )
        assertEquals(
            Clients.VISIONOS.userAgent,
            PlayerDataSourceFactory.resolveStreamUserAgent("https://rr1.googlevideo.com/videoplayback?itag=140", innertubeClient),
        )
    }

    @Test
    fun `okHttpDataSource with streaming client sends exact per-stream User-Agent without duplicates and survives delayed body`() {
        val server = MockWebServer()
        val payload = "AUDIO_CHUNK_0123456789".repeat(32)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(payload)
                .throttleBody(64, 25, TimeUnit.MILLISECONDS),
        )
        server.start()

        try {
            val innertubeClient = InnertubeClient()
            val streamingClient = PlayerDataSourceFactory.resolveStreamingHttpClient(innertubeClient)
            val streamUrl = server.url("/videoplayback?c=ANDROID&itag=140").toString()
            val expectedUa = PlayerDataSourceFactory.resolveStreamUserAgent(streamUrl, innertubeClient)

            val dataSource = OkHttpDataSource.Factory(streamingClient)
                .setUserAgent(null)
                .createDataSource()

            val spec = DataSpec.Builder()
                .setUri(Uri.parse(streamUrl))
                .setHttpRequestHeaders(mapOf("User-Agent" to expectedUa))
                .build()

            val openedLength = dataSource.open(spec)
            assertEquals(payload.length.toLong(), openedLength)

            val readBuffer = ByteArray(payload.length)
            var totalRead = 0
            while (totalRead < readBuffer.size) {
                val n = dataSource.read(readBuffer, totalRead, readBuffer.size - totalRead)
                if (n <= 0) break
                totalRead += n
            }
            dataSource.close()

            assertEquals(payload, String(readBuffer, 0, totalRead))
            val recorded = server.takeRequest()
            assertEquals(listOf(expectedUa), recorded.headers.values("User-Agent"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `PlaybackCacheKeys supports 4-part itag audio keys alongside legacy 3-part keys and colon IDs`() {
        val key140 = PlaybackCacheKeys.audio("dQw4w9WgXcQ", "high", 140)
        val key251 = PlaybackCacheKeys.audio("dQw4w9WgXcQ", "high", 251)
        val legacy3 = PlaybackCacheKeys.audio("dQw4w9WgXcQ", "high")
        val hifiKey = PlaybackCacheKeys.audio("vk:12345_678", "medium", 250)

        assertEquals("a:dQw4w9WgXcQ:high:140", key140)
        assertEquals("a:dQw4w9WgXcQ:high:251", key251)
        assertNotEquals(key140, key251)
        assertEquals("a:dQw4w9WgXcQ:high", legacy3)

        assertTrue(PlaybackCacheKeys.isValid(key140))
        assertTrue(PlaybackCacheKeys.isValid(key251))
        assertTrue(PlaybackCacheKeys.isValid(legacy3))
        assertTrue(PlaybackCacheKeys.isValid(hifiKey))

        assertEquals("dQw4w9WgXcQ", PlaybackCacheKeys.videoId(key140))
        assertEquals("dQw4w9WgXcQ", PlaybackCacheKeys.videoId(legacy3))
        assertEquals("vk:12345_678", PlaybackCacheKeys.videoId(hifiKey))

        assertTrue(PlaybackCacheKeys.matchesAudioQuality(key140, "dQw4w9WgXcQ", "high"))
        assertTrue(PlaybackCacheKeys.matchesAudioQuality(legacy3, "dQw4w9WgXcQ", "high"))
        assertFalse(PlaybackCacheKeys.matchesAudioQuality(key140, "dQw4w9WgXcQ", "low"))

        assertNull(PlaybackCacheKeys.videoId("a:dQw4w9WgXcQ:high:invalid"))
        assertNull(PlaybackCacheKeys.videoId("a::high:140"))

        assertEquals(
            key251,
            PlayerDataSourceFactory.selectFullyCachedPlaybackKey(
                keys = listOf(key251, legacy3),
                videoId = "dQw4w9WgXcQ",
                audioQuality = "high",
                wantVideo = false,
            ),
        )
        assertEquals(
            legacy3,
            PlayerDataSourceFactory.selectFullyCachedPlaybackKey(
                keys = listOf(legacy3),
                videoId = "dQw4w9WgXcQ",
                audioQuality = "high",
                wantVideo = false,
            ),
        )
    }

    @Test
    fun `cacheManager clearIncomplete purges only partial spans and preserves complete and unrelated tracks`() {
        val tempRoot = Files.createTempDirectory("ysiken_clear_incomplete_test").toFile()
        val isolatedContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = tempRoot
        }
        val cacheManager = CacheManager(isolatedContext)

        fun writeSpan(cache: Cache, key: String, position: Long, bytes: ByteArray) {
            val length = bytes.size.toLong()
            val hole = cache.startReadWrite(key, position, length)
            try {
                val part = cache.startFile(key, position, length)
                part.writeBytes(bytes)
                cache.commitFile(part, length)
            } finally {
                cache.releaseHoleSpan(hole)
            }
        }

        try {
            val partialKey = PlaybackCacheKeys.audio("trackA", "high", 140)
            val completeSameTrack = PlaybackCacheKeys.audio("trackA", "high", 251)
            val partialOtherTrack = PlaybackCacheKeys.audio("trackB", "high", 140)

            // Partial key on trackA (512 / 2048 bytes)
            writeSpan(cacheManager.cache, partialKey, 0L, ByteArray(512) { 1 })
            cacheManager.cache.applyContentMetadataMutations(
                partialKey,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), 2048L),
            )

            // Complete key on trackA (1024 / 1024 bytes)
            writeSpan(cacheManager.cache, completeSameTrack, 0L, ByteArray(1024) { 2 })
            cacheManager.cache.applyContentMetadataMutations(
                completeSameTrack,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), 1024L),
            )

            // Partial key on unrelated trackB
            writeSpan(cacheManager.cache, partialOtherTrack, 0L, ByteArray(256) { 3 })
            cacheManager.cache.applyContentMetadataMutations(
                partialOtherTrack,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), 2048L),
            )

            val removed = cacheManager.clearIncomplete("trackA")
            assertEquals(1, removed)
            assertEquals(0L, cacheManager.cache.getCachedBytes(partialKey, 0L, Long.MAX_VALUE))
            assertTrue(cacheManager.isKeyFullyCached(completeSameTrack))
            assertEquals(256L, cacheManager.cache.getCachedBytes(partialOtherTrack, 0L, Long.MAX_VALUE))
        } finally {
            runCatching { cacheManager.cache.release() }
            tempRoot.deleteRecursively()
        }
    }
}
