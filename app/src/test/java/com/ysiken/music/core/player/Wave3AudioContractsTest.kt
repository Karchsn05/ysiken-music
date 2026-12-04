package com.ysiken.music.core.player

import android.content.ContextWrapper
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave3AudioContractsTest {

    private fun findSourceFile(relativePathFromApp: String): File {
        val candidates = listOf(
            File(relativePathFromApp),
            File("app/$relativePathFromApp"),
            File("../app/$relativePathFromApp"),
            com.ysiken.music.testutil.ProjectPaths.appFile(relativePathFromApp),
            com.ysiken.music.testutil.ProjectPaths.rootFile(relativePathFromApp),
            File(System.getProperty("user.dir"), relativePathFromApp),
            File(System.getProperty("user.dir"), "app/$relativePathFromApp"),
            File(System.getProperty("user.dir"), "../app/$relativePathFromApp"),
        )
        return candidates.firstOrNull { it.exists() && it.isFile }
            ?: error("Cannot locate source file: $relativePathFromApp")
    }

    @Test
    fun `selectRadioSessionSeed preserves seed and continuation token on radio-added tracks`() {
        val initial = selectRadioSessionSeed(
            videoId = "user_seed",
            isRadioAddedTrack = false,
            allowIntermediate = false,
            currentSessionSeedId = null,
            currentLoadedForVideoId = null,
            currentContinuationToken = null,
        )
        assertTrue(initial.shouldLoad)
        assertEquals("user_seed", initial.effectiveSeedId)
        assertEquals("user_seed", initial.nextSessionSeedId)
        assertNull(initial.nextContinuationToken)

        val onRadioTrack = selectRadioSessionSeed(
            videoId = "radio_track_14",
            isRadioAddedTrack = true,
            allowIntermediate = false,
            currentSessionSeedId = "user_seed",
            currentLoadedForVideoId = "user_seed",
            currentContinuationToken = "token_page_2",
        )
        assertTrue(onRadioTrack.shouldLoad)
        assertEquals("user_seed", onRadioTrack.effectiveSeedId)
        assertEquals("user_seed", onRadioTrack.nextSessionSeedId)
        assertEquals("token_page_2", onRadioTrack.nextContinuationToken)
    }

    @Test
    fun `selectRadioSessionSeed resets continuation when user plays a new non-radio track`() {
        val newUserTrack = selectRadioSessionSeed(
            videoId = "new_user_song",
            isRadioAddedTrack = false,
            allowIntermediate = false,
            currentSessionSeedId = "old_seed",
            currentLoadedForVideoId = "old_seed",
            currentContinuationToken = "stale_token",
        )
        assertTrue(newUserTrack.shouldLoad)
        assertEquals("new_user_song", newUserTrack.effectiveSeedId)
        assertEquals("new_user_song", newUserTrack.nextSessionSeedId)
        assertNull(newUserTrack.nextContinuationToken)
    }

    @Test
    fun `selectRadioSessionSeed skips duplicate non-intermediate load when continuation is null`() {
        val duplicate = selectRadioSessionSeed(
            videoId = "user_seed",
            isRadioAddedTrack = false,
            allowIntermediate = false,
            currentSessionSeedId = "user_seed",
            currentLoadedForVideoId = "user_seed",
            currentContinuationToken = null,
        )
        assertFalse(duplicate.shouldLoad)
        assertNull(duplicate.effectiveSeedId)
    }

    @Test
    fun `cacheManager verifies contentLength completeness and updates fullyCachedSet on span removal`() {
        val tempRoot = Files.createTempDirectory("ysiken_cache_test").toFile()
        val isolatedContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = tempRoot
        }
        val cacheManager = CacheManager(isolatedContext)
        fun writeSpan(cache: Cache, key: String, position: Long, bytes: ByteArray) {
            val length = bytes.size.toLong()
            val holeSpan = cache.startReadWrite(key, position, length)
            try {
                val part = cache.startFile(key, position, length)
                part.writeBytes(bytes)
                cache.commitFile(part, length)
            } finally {
                cache.releaseHoleSpan(holeSpan)
            }
        }
        try {
            val videoId = "dQw4w9WgXcQ"
            val key = PlaybackCacheKeys.audio(videoId, "high")
            val totalLength = 2048L

            // Partial write: 1024 / 2048 bytes -> must NOT be considered fully cached
            writeSpan(cacheManager.cache, key, 0L, ByteArray(1024) { 1 })
            cacheManager.cache.applyContentMetadataMutations(
                key,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), totalLength),
            )
            assertFalse(cacheManager.isKeyFullyCached(key))
            assertFalse(cacheManager.isFullyCached(videoId))

            // Complete write: remaining 1024 bytes -> now 2048 / 2048 bytes
            writeSpan(cacheManager.cache, key, 1024L, ByteArray(1024) { 2 })

            assertTrue(cacheManager.isKeyFullyCached(key))
            assertTrue(cacheManager.isFullyCached(videoId))

            // Populate fullyCachedSet via initial scan and track key listener
            assertTrue(videoId in cacheManager.fullyCachedVideoIds())
            assertTrue(cacheManager.isVideoFullyCached(videoId))

            // Remove one span -> onSpanRemoved must synchronously update fullyCachedSet
            val firstSpan = cacheManager.cache.getCachedSpans(key).first()
            cacheManager.cache.removeSpan(firstSpan)

            assertFalse(cacheManager.isKeyFullyCached(key))
            assertFalse(cacheManager.isVideoFullyCached(videoId))
            assertFalse(cacheManager.isFullyCached(videoId))
        } finally {
            runCatching { cacheManager.cache.release() }
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `downsampledBitmapLoader shutdown terminates its executor`() {
        val loader = DownsampledBitmapLoader(RuntimeEnvironment.getApplication())
        val executorField = DownsampledBitmapLoader::class.java.getDeclaredField("executor").apply {
            isAccessible = true
        }
        val executor = executorField.get(loader) as java.util.concurrent.ExecutorService
        assertFalse(executor.isShutdown)
        loader.shutdown()
        assertTrue(executor.isShutdown)
    }

    @Test
    fun `static wave3 player contracts match source hardening requirements`() {
        val playerConn = findSourceFile("src/main/java/com/ysiken/music/core/player/PlayerConnection.kt").readText()
        val playbackSvc = findSourceFile("src/main/java/com/ysiken/music/core/player/PlaybackService.kt").readText()
        val dataSource = findSourceFile("src/main/java/com/ysiken/music/core/player/PlayerDataSourceFactory.kt").readText()

        // F12: previous() must not directly invoke playbackHistoryCursor.onBackward (single source in onMediaItemTransition)
        val previousBody = playerConn.substringAfter("fun previous(").substringBefore("private var scheduledPlayJob")
        assertFalse(
            "previous() must not call playbackHistoryCursor.onBackward directly",
            previousBody.contains("playbackHistoryCursor.onBackward"),
        )
        assertTrue(
            "previous() must reset isNavigatingBackward = false before seekTo(0L)",
            previousBody.contains("isNavigatingBackward = false"),
        )

        // F12: shuffleUpcomingQueue must use atomic replaceMediaItems instead of moveMediaItem loop
        val shuffleBody = playerConn.substringAfter("fun shuffleUpcomingQueue()").substringBefore("fun getTechnicalTrackInfo()")
        assertTrue(shuffleBody.contains("replaceMediaItems("))
        assertFalse(shuffleBody.contains("moveMediaItem("))

        // F13: PlayerDataSourceFactory open() must not invoke onStreamClosed; close() handles it
        val openBody = dataSource.substringAfter("override fun open(dataSpec: DataSpec)").substringBefore("private fun resolveAsync(")
        val closeBody = dataSource.substringAfter("override fun close()").substringBefore("private suspend fun resolveToCache(")
        assertFalse("open() must not call onStreamClosed", openBody.contains("onStreamClosed("))
        assertTrue("close() must call onStreamClosed", closeBody.contains("onStreamClosed("))

        // F14: PlaybackService onDestroy must shut down bitmapLoader
        val destroyBody = playbackSvc.substringAfter("override fun onDestroy()").substringBefore("companion object")
        assertTrue(destroyBody.contains("bitmapLoader?.shutdown()"))
    }
}
