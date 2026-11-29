package com.ysiken.music.core.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PlaybackCacheContractsTest {

    @Test
    fun `composite keys retain one playable video id`() {
        val audioKey = PlaybackCacheKeys.audio("song_id", "high")
        val videoKey = PlaybackCacheKeys.video("song_id", 137)

        assertEquals("song_id", PlaybackCacheKeys.videoId(audioKey))
        assertEquals("song_id", PlaybackCacheKeys.videoId(videoKey))
        assertTrue(PlaybackCacheKeys.belongsTo(audioKey, "song_id"))
        assertTrue(PlaybackCacheKeys.belongsTo(videoKey, "song_id"))
        assertFalse(PlaybackCacheKeys.isValid("v:song_id:137"))
        assertTrue(PlaybackCacheKeys.isLegacy("v:song_id:137"))
    }

    @Test
    fun `cache entry aggregation groups audio and video formats by playable id`() {
        val entries = aggregateCacheEntries(
            mapOf(
                PlaybackCacheKeys.audio("song_id", "high") to 100L,
                PlaybackCacheKeys.video("song_id", 137) to 200L,
                "song_id_low" to 50L,
                "https://stream.example/audio" to 999L,
                "v:song_id:22" to 888L,
            ),
        )

        assertEquals(1, entries.size)
        assertEquals("song_id", entries.single().videoId)
        assertEquals(350L, entries.single().cachedBytes)
        assertEquals(3, entries.single().cacheKeys.size)
    }

    @Test
    fun `cache screen bytes equal visible cache entries`() {
        val entries = listOf(
            CacheEntry("downloaded", 120L),
            CacheEntry("streamed", 80L),
        )

        assertEquals(80L, visibleCacheBytes(entries, setOf("downloaded")))
    }

    @Test
    fun `offline playback selects composite key for requested media type`() {
        val audioKey = PlaybackCacheKeys.audio("song_id", "high")
        val videoKey = PlaybackCacheKeys.video("song_id", 137)
        val keys = listOf(audioKey, videoKey)

        assertEquals(
            audioKey,
            PlayerDataSourceFactory.selectFullyCachedPlaybackKey(
                keys = keys,
                videoId = "song_id",
                audioQuality = "high",
                wantVideo = false,
            ),
        )
        assertEquals(
            videoKey,
            PlayerDataSourceFactory.selectFullyCachedPlaybackKey(
                keys = keys,
                videoId = "song_id",
                audioQuality = "high",
                wantVideo = true,
            ),
        )
    }

    @Test
    fun `audio playback still recognizes previous quality-suffixed cache keys`() {
        val oldAudioKey = "song_id_high"

        assertEquals(
            oldAudioKey,
            PlayerDataSourceFactory.selectFullyCachedPlaybackKey(
                keys = listOf(oldAudioKey),
                videoId = "song_id",
                audioQuality = "high",
                wantVideo = false,
            ),
        )
    }

    @Test
    fun `same-key concurrent cache misses share one resolution`() = runBlocking {
        val cache = TtlSingleFlightCache<String, String>(60_000L)
        val enteredResolver = CompletableDeferred<Unit>()
        val releaseResolver = CompletableDeferred<Unit>()
        val calls = AtomicInteger()

        val first = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("song") {
                calls.incrementAndGet()
                enteredResolver.complete(Unit)
                releaseResolver.await()
                "resolved"
            }
        }
        enteredResolver.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            cache.get("song") {
                calls.incrementAndGet()
                "duplicate"
            }
        }

        releaseResolver.complete(Unit)
        assertEquals("resolved", first.await())
        assertEquals("resolved", second.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `expired streams are replaced and removed from snapshots`() = runBlocking {
        var time = 100L
        val cache = TtlSingleFlightCache<String, String>(
            ttlMs = 10L,
            now = { time },
        )

        assertEquals("first", cache.get("song") { "first" })
        assertEquals(1, cache.valuesSnapshot.size)
        time += 11L
        assertTrue(cache.valuesSnapshot.isEmpty())
        assertEquals("second", cache.get("song") { "second" })
        assertEquals(1, cache.size)
    }
}
