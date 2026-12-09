package com.ysiken.music.core.player

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.session.CommandButton
import com.ysiken.music.MusicApp
import com.ysiken.music.R
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.NetworkMonitor
import com.ysiken.music.data.player.PlaybackPersistence
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.PlayerStream
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.InterruptedIOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackSessionContinuityTest {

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

    private fun sampleSnapshot(count: Int = 3, index: Int = 1): PlaybackPersistence.PersistedPlayback {
        val tracks = (0 until count).map { i ->
            PlaybackPersistence.PersistedTrack(
                videoId = "vid_$i",
                title = "Track $i",
                artist = "Artist $i",
                durationSec = 180L,
                thumbnail = "https://example.invalid/thumb_$i.jpg",
                source = if (i == 2) "radio" else "user",
            )
        }
        return PlaybackPersistence.PersistedPlayback(
            tracks = tracks,
            index = index,
            positionMs = 45_000L,
            savedAt = 1_700_000_000_000L,
        )
    }

    @Test
    fun `shouldApplyPersistedRestore allows fresh empty player with matching generation`() {
        assertTrue(
            shouldApplyPersistedRestore(
                entryGeneration = 5L,
                currentGeneration = 5L,
                currentMediaItemCount = 0,
                snapshotTrackCount = 3,
                sessionClearedByUser = false,
            ),
        )
    }

    @Test
    fun `shouldApplyPersistedRestore aborts when user queue command bumped generation`() {
        // Prevents async onCreate restore from overwriting user-initiated play() or causing double playback.
        assertFalse(
            shouldApplyPersistedRestore(
                entryGeneration = 5L,
                currentGeneration = 6L,
                currentMediaItemCount = 0,
                snapshotTrackCount = 3,
                sessionClearedByUser = false,
            ),
        )
    }

    @Test
    fun `shouldApplyPersistedRestore aborts when player already loaded or session cleared by user`() {
        assertFalse(
            shouldApplyPersistedRestore(
                entryGeneration = 5L,
                currentGeneration = 5L,
                currentMediaItemCount = 1,
                snapshotTrackCount = 3,
                sessionClearedByUser = false,
            ),
        )
        assertFalse(
            shouldApplyPersistedRestore(
                entryGeneration = 5L,
                currentGeneration = 5L,
                currentMediaItemCount = 0,
                snapshotTrackCount = 3,
                sessionClearedByUser = true,
            ),
        )
        assertFalse(
            shouldApplyPersistedRestore(
                entryGeneration = 5L,
                currentGeneration = 5L,
                currentMediaItemCount = 0,
                snapshotTrackCount = 0,
                sessionClearedByUser = false,
            ),
        )
    }

    @Test
    fun `notifyUserQueueCommand monotonically increments generation counter`() {
        val before = PlaybackService.currentUserQueueCommandGeneration()
        val afterFirst = PlaybackService.notifyUserQueueCommand()
        val afterSecond = PlaybackService.notifyUserQueueCommand()

        assertTrue(afterFirst > before)
        assertEquals(afterFirst + 1L, afterSecond)
    }

    @Test
    fun `computePersistedSnapshotSignature differentiates index and track list`() {
        val s1 = sampleSnapshot(count = 3, index = 0)
        val s2 = sampleSnapshot(count = 3, index = 1)
        val s3 = sampleSnapshot(count = 4, index = 0)

        assertEquals(computePersistedSnapshotSignature(s1), computePersistedSnapshotSignature(s1.copy()))
        assertFalse(computePersistedSnapshotSignature(s1) == computePersistedSnapshotSignature(s2))
        assertFalse(computePersistedSnapshotSignature(s1) == computePersistedSnapshotSignature(s3))
    }

    @Test
    fun `playback control buttons place close X first with notification and lock screen slots`() {
        val buttons = buildPlaybackControlButtons(isLiked = false)
        assertEquals(2, buttons.size)

        val closeButton = buttons[0]
        assertEquals(PlaybackService.COMMAND_CLOSE, closeButton.sessionCommand?.customAction)
        assertEquals(R.drawable.ic_close, closeButton.iconResId)
        assertTrue(closeButton.slots.contains(CommandButton.SLOT_FORWARD_SECONDARY))
        assertTrue(closeButton.slots.contains(CommandButton.SLOT_OVERFLOW))

        val likeButton = buttons[1]
        assertEquals(PlaybackService.COMMAND_TOGGLE_LIKE, likeButton.sessionCommand?.customAction)
        assertEquals(R.drawable.ic_heart_outline, likeButton.iconResId)
        assertTrue(likeButton.slots.contains(CommandButton.SLOT_BACK_SECONDARY))
        assertTrue(likeButton.slots.contains(CommandButton.SLOT_OVERFLOW))

        val likedButtons = buildPlaybackControlButtons(isLiked = true)
        assertEquals(R.drawable.ic_heart_filled, likedButtons[1].iconResId)
    }

    @Test
    fun `resolvePreferredArtworkUri prioritizes localCoverPath over localThumbPath and remote URLs`() {
        val tempDir = Files.createTempDirectory("ysiken_cover_prio_test").toFile()
        try {
            val coverFile = File(tempDir, "cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val thumbFile = File(tempDir, "thumb.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val missingFile = File(tempDir, "missing.jpg").absolutePath

            // 1. Both exist -> localCoverPath wins
            assertEquals(
                Uri.fromFile(coverFile),
                resolvePreferredArtworkUri(
                    localCoverPath = coverFile.absolutePath,
                    localThumbPath = thumbFile.absolutePath,
                    thumbnailHigh = "https://example.invalid/high.jpg",
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )

            // 2. Cover missing on disk -> falls back to localThumbPath
            assertEquals(
                Uri.fromFile(thumbFile),
                resolvePreferredArtworkUri(
                    localCoverPath = missingFile,
                    localThumbPath = thumbFile.absolutePath,
                    thumbnailHigh = "https://example.invalid/high.jpg",
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )

            // 3. No local files -> thumbnailHigh -> thumbnail
            assertEquals(
                Uri.parse("https://example.invalid/high.jpg"),
                resolvePreferredArtworkUri(
                    localCoverPath = missingFile,
                    localThumbPath = null,
                    thumbnailHigh = "https://example.invalid/high.jpg",
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )
            assertEquals(
                Uri.parse("https://example.invalid/default.jpg"),
                resolvePreferredArtworkUri(
                    localCoverPath = null,
                    localThumbPath = null,
                    thumbnailHigh = null,
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `playerConnection stopAndClear clears persistence and state flows even when unbound`() {
        val tempDir = Files.createTempDirectory("ysiken_pc_stop_test").toFile()
        val isolatedContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = tempDir
            override fun getFilesDir(): File = tempDir
        }
        val persistence = PlaybackPersistence(isolatedContext)
        persistence.save(sampleSnapshot())
        assertNotNull(persistence.load())

        val libraryProxy = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "downloadedFilesIncludingHidden" -> flowOf(emptyList<Any>())
                else -> null
            }
        } as LibraryRepository
        val musicProxy = Proxy.newProxyInstance(
            MusicRepository::class.java.classLoader,
            arrayOf(MusicRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "resolveStream" -> Result.failure<PlayerStream>(IllegalStateException("unused"))
                else -> null
            }
        } as MusicRepository

        val cacheManager = CacheManager(isolatedContext)
        val appScope = CoroutineScope(Dispatchers.IO)
        val settingsRepo = SettingsRepository(isolatedContext, appScope)
        val networkMonitor = object : NetworkMonitor {
            override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
        }
        val connectivityPolicy = ConnectivityPolicy(networkMonitor, settingsRepo)
        val playableIndex = PlayableIndex(libraryProxy, cacheManager, appScope)
        val dataSourceFactory = PlayerDataSourceFactory(
            context = isolatedContext,
            musicRepository = musicProxy,
            cacheManager = cacheManager,
            settingsRepository = settingsRepo,
            libraryRepository = dagger.Lazy { libraryProxy },
            networkMonitor = networkMonitor,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            innertubeClient = null,
        )

        val connection = PlayerConnection(
            context = isolatedContext,
            libraryRepository = libraryProxy,
            settingsRepository = settingsRepo,
            dataSourceFactory = dataSourceFactory,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            playbackPersistence = persistence,
        )

        try {
            val genBefore = PlaybackService.currentUserQueueCommandGeneration()
            connection.stopAndClear()

            assertTrue(PlaybackService.currentUserQueueCommandGeneration() > genBefore)
            assertNull("stopAndClear must synchronously wipe PlaybackPersistence", persistence.load())
            assertNull(connection.nowPlaying.value)
            assertTrue(connection.queue.value.isEmpty())
            assertEquals(0L, connection.positionMs.value)
            assertEquals(0L, connection.durationMs.value)
            assertFalse(connection.isPlaying.value)

            // stop() delegates to stopAndClear()
            persistence.save(sampleSnapshot())
            connection.stop()
            assertNull(persistence.load())
        } finally {
            connection.release()
            runCatching { cacheManager.cache.release() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `playbackService source wiring guarantees paused restore and unified stopAndClearSession`() {
        val svcSource = findSourceFile("src/main/java/com/ysiken/music/core/player/PlaybackService.kt").readText()

        assertTrue(svcSource.contains("restoreQueueFromPersistenceLocked(autoPlay = false)"))
        assertTrue(svcSource.contains("setMediaButtonPreferences("))
        assertTrue(svcSource.contains("AcceptedResultBuilder(session)"))
        assertTrue(svcSource.contains("isMediaNotificationController(controller)"))
        assertTrue(svcSource.contains("stopAndClearSession()"))
        assertTrue(svcSource.contains("playbackPersistence.clear()"))
        assertTrue(svcSource.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue(svcSource.contains("DownsampledBitmapLoader("))
        val loaderSource = findSourceFile("src/main/java/com/ysiken/music/core/player/DownsampledBitmapLoader.kt").readText()
        assertTrue(loaderSource.contains("MediaMetadataRetriever"))
        assertTrue(loaderSource.contains("loadThumbnail"))
    }

    @Test
    fun `downsampledBitmapLoader loads content URI stream and throws clear IOException when all fallbacks miss`() {
        val context = RuntimeEnvironment.getApplication()
        val loader = DownsampledBitmapLoader(context)
        try {
            val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            val pngBytes = baos.toByteArray()
            bmp.recycle()

            val registeredUri = Uri.parse("content://com.ysiken.music.test/art/1")
            org.robolectric.Shadows.shadowOf(context.contentResolver)
                .registerInputStream(registeredUri, java.io.ByteArrayInputStream(pngBytes))

            val decoded = loader.loadBitmap(registeredUri).get()
            assertNotNull(decoded)
            assertEquals(16, decoded.width)

            val missingUri = Uri.parse("content://com.ysiken.music.test/art/missing")
            var threwIo = false
            try {
                loader.loadBitmap(missingUri).get()
            } catch (e: java.util.concurrent.ExecutionException) {
                threwIo = e.cause is java.io.IOException
            }
            assertTrue("Missing content URI after exhausting fallbacks must surface IOException", threwIo)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    @Config(application = MusicApp::class, sdk = [34])
    fun `playbackService skips to next track after 3 mid-track retries instead of tripping circuit breaker`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val service = controller.get()
            service.connectivityPolicy = ConnectivityPolicy(
                object : NetworkMonitor {
                    override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
                },
                service.settingsRepository,
            )
            val player = service.getPlayerForTest()
            assertNotNull("PlaybackService must initialize ExoPlayer on create", player)
            player!!

            val items = listOf(
                MediaItem.Builder()
                    .setMediaId("remote_track_1")
                    .setUri("${PlayerDataSourceFactory.SCHEME}://remote_track_1")
                    .build(),
                MediaItem.Builder()
                    .setMediaId("remote_track_2")
                    .setUri("${PlayerDataSourceFactory.SCHEME}://remote_track_2")
                    .build(),
            )
            player.setMediaItems(items)
            player.playWhenReady = true

            val timeoutError = PlaybackException(
                "timeout",
                InterruptedIOException("timeout"),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )

            // Attempts 1, 2, 3 recover in-place on track 0 without tripping the cross-track breaker.
            repeat(3) { attempt ->
                service.dispatchPlayerErrorForTest(timeoutError)
                assertEquals(
                    "Retry attempt ${attempt + 1} must stay on track 0",
                    0,
                    player.currentMediaItemIndex,
                )
                assertTrue(
                    "playWhenReady must remain true during in-place retry",
                    player.playWhenReady,
                )
            }

            // 4th error exhausts MAX_MID_TRACK_RETRIES (3) -> SKIP_NEXT advances to track 1.
            service.dispatchPlayerErrorForTest(timeoutError)
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals("remote_track_2", player.currentMediaItem?.mediaId)
            assertTrue(player.playWhenReady)
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(application = MusicApp::class, sdk = [34])
    fun `playbackService cross-track circuit breaker pauses playback after 4 consecutive failing tracks`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val service = controller.get()
            service.connectivityPolicy = ConnectivityPolicy(
                object : NetworkMonitor {
                    override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
                },
                service.settingsRepository,
            )
            val player = service.getPlayerForTest()
            assertNotNull("PlaybackService must initialize ExoPlayer on create", player)
            player!!

            val items = (1..5).map { idx ->
                MediaItem.Builder()
                    .setMediaId("remote_track_$idx")
                    .setUri("${PlayerDataSourceFactory.SCHEME}://remote_track_$idx")
                    .build()
            }
            player.setMediaItems(items)
            player.playWhenReady = true

            val timeoutError = PlaybackException(
                "timeout",
                InterruptedIOException("timeout"),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )

            // First 3 consecutive tracks each exhaust 3 in-place retries and skip to the next track.
            for (trackIndex in 0 until 3) {
                repeat(4) {
                    service.dispatchPlayerErrorForTest(timeoutError)
                }
                assertEquals(
                    "Track $trackIndex must advance to track ${trackIndex + 1} after exhausting retries",
                    trackIndex + 1,
                    player.currentMediaItemIndex,
                )
                assertTrue(player.playWhenReady)
            }

            // On the 4th consecutive failing track (index 3), in-place retries run first...
            repeat(3) {
                service.dispatchPlayerErrorForTest(timeoutError)
                assertEquals(3, player.currentMediaItemIndex)
                assertTrue(player.playWhenReady)
            }

            // ...then exhausting retries on the 4th failing track trips the circuit breaker and pauses.
            service.dispatchPlayerErrorForTest(timeoutError)
            assertEquals(3, player.currentMediaItemIndex)
            assertFalse("Circuit breaker must pause playback on 4th consecutive failing track", player.playWhenReady)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `resolvePreferredArtworkUri ignores zero-byte files and directories`() {
        val tempDir = Files.createTempDirectory("ysiken_cover_zero_test").toFile()
        try {
            val zeroCover = File(tempDir, "zero_cover.jpg").apply { createNewFile() }
            val dirCover = File(tempDir, "dir_cover").apply { mkdirs() }
            val zeroThumb = File(tempDir, "zero_thumb.jpg").apply { createNewFile() }
            val validThumb = File(tempDir, "valid_thumb.jpg").apply { writeBytes(byteArrayOf(7, 8, 9)) }

            assertEquals(
                Uri.fromFile(validThumb),
                resolvePreferredArtworkUri(
                    localCoverPath = zeroCover.absolutePath,
                    localThumbPath = validThumb.absolutePath,
                    thumbnailHigh = "https://example.invalid/high.jpg",
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )
            assertEquals(
                Uri.parse("https://example.invalid/high.jpg"),
                resolvePreferredArtworkUri(
                    localCoverPath = dirCover.absolutePath,
                    localThumbPath = zeroThumb.absolutePath,
                    thumbnailHigh = "https://example.invalid/high.jpg",
                    thumbnail = "https://example.invalid/default.jpg",
                ),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun createSpyPrefsContext(
        tempDir: File,
        mainThreadReads: AtomicInteger,
        bgThreadReads: AtomicInteger,
        readStarted: CountDownLatch? = null,
        readGate: CountDownLatch? = null,
    ): ContextWrapper {
        val baseApp = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(baseApp) {
            override fun getCacheDir(): File = tempDir
            override fun getFilesDir(): File = tempDir
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val delegate = super.getSharedPreferences(name, mode)
                if (name != "ysiken_playback") return delegate
                return object : SharedPreferences by delegate {
                    override fun getString(key: String?, defValue: String?): String? {
                        if (Looper.getMainLooper().isCurrentThread) {
                            mainThreadReads.incrementAndGet()
                        } else {
                            bgThreadReads.incrementAndGet()
                            readStarted?.countDown()
                            readGate?.await(5, TimeUnit.SECONDS)
                        }
                        return delegate.getString(key, defValue)
                    }
                }
            }
        }
    }

    private fun createTestPlayerConnection(
        isolatedContext: ContextWrapper,
        persistence: PlaybackPersistence,
    ): Triple<PlayerConnection, CacheManager, CoroutineScope> {
        val libraryProxy = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "downloadedFilesIncludingHidden" -> flowOf(emptyList<Any>())
                else -> null
            }
        } as LibraryRepository
        val musicProxy = Proxy.newProxyInstance(
            MusicRepository::class.java.classLoader,
            arrayOf(MusicRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "resolveStream" -> Result.failure<PlayerStream>(IllegalStateException("unused"))
                else -> null
            }
        } as MusicRepository

        val cacheManager = CacheManager(isolatedContext)
        val appScope = CoroutineScope(Dispatchers.IO)
        val settingsRepo = SettingsRepository(isolatedContext, appScope)
        val networkMonitor = object : NetworkMonitor {
            override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
        }
        val connectivityPolicy = ConnectivityPolicy(networkMonitor, settingsRepo)
        val playableIndex = PlayableIndex(libraryProxy, cacheManager, appScope)
        val dataSourceFactory = PlayerDataSourceFactory(
            context = isolatedContext,
            musicRepository = musicProxy,
            cacheManager = cacheManager,
            settingsRepository = settingsRepo,
            libraryRepository = dagger.Lazy { libraryProxy },
            networkMonitor = networkMonitor,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            innertubeClient = null,
        )
        val connection = PlayerConnection(
            context = isolatedContext,
            libraryRepository = libraryProxy,
            settingsRepository = settingsRepo,
            dataSourceFactory = dataSourceFactory,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            playbackPersistence = persistence,
        )
        return Triple(connection, cacheManager, appScope)
    }

    private fun drainDisconnectCheck(connection: PlayerConnection) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (connection.isDisconnectCheckActiveForTest() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Disconnect IO check should finish within timeout", connection.isDisconnectCheckActiveForTest())
    }

    @Test
    fun `playerConnection onDisconnected offloads persistence check off main thread and preserves paused session or clears when cleared`() {
        assertTrue("Test must execute on Main Looper", Looper.getMainLooper().isCurrentThread)
        val tempDir = Files.createTempDirectory("ysiken_pc_disconnect_test").toFile()
        val mainThreadReads = AtomicInteger(0)
        val bgThreadReads = AtomicInteger(0)
        val spyContext = createSpyPrefsContext(tempDir, mainThreadReads, bgThreadReads)
        val persistence = PlaybackPersistence(spyContext)
        persistence.save(sampleSnapshot())
        val (connection, cacheManager, _) = createTestPlayerConnection(spyContext, persistence)
        connection.cancelInitialConnectForTest()

        try {
            val seededNow = NowPlaying(
                videoId = "vid_1",
                title = "Track 1",
                artist = "Artist 1",
                thumbnail = "https://example.invalid/thumb_1.jpg",
                durationSec = 180L,
            )
            val seededQueue = listOf(
                QueueEntry("vid_0", "Track 0", "Artist 0", "https://example.invalid/thumb_0.jpg", 180L, false, 0),
                QueueEntry("vid_1", "Track 1", "Artist 1", "https://example.invalid/thumb_1.jpg", 180L, true, 0),
            )
            connection.seedSessionStateForTest(
                nowPlaying = seededNow,
                queue = seededQueue,
                positionMs = 45_000L,
                durationMs = 180_000L,
                isPlaying = true,
            )

            mainThreadReads.set(0)
            bgThreadReads.set(0)
            connection.handleControllerDisconnectedForTest()

            assertEquals("onDisconnected must not touch SharedPreferences synchronously on Main Thread", 0, mainThreadReads.get())
            assertFalse(connection.isPlaying.value)
            assertFalse(connection.isBuffering.value)

            drainDisconnectCheck(connection)

            assertEquals("Zero SharedPreferences reads allowed on Main Thread across entire onDisconnected flow", 0, mainThreadReads.get())
            assertTrue("Persisted session check must execute on background IO thread", bgThreadReads.get() > 0)
            assertNotNull("Paused-session nowPlaying must remain intact when persisted session exists", connection.nowPlaying.value)
            assertEquals("vid_1", connection.nowPlaying.value?.videoId)
            assertEquals(2, connection.queue.value.size)
            assertEquals(45_000L, connection.positionMs.value)
            assertEquals(180_000L, connection.durationMs.value)

            // When session is cleared, subsequent onDisconnected clears UI state off-thread without Main-Thread prefs I/O.
            persistence.clear()
            mainThreadReads.set(0)
            bgThreadReads.set(0)
            connection.handleControllerDisconnectedForTest()
            drainDisconnectCheck(connection)

            assertEquals(0, mainThreadReads.get())
            assertNull(connection.nowPlaying.value)
            assertTrue(connection.queue.value.isEmpty())
            assertEquals(0L, connection.positionMs.value)
            assertEquals(0L, connection.durationMs.value)
        } finally {
            connection.release()
            runCatching { cacheManager.cache.release() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `playerConnection onDisconnected aborts stale IO result when stopAndClear runs in flight`() {
        assertTrue("Test must execute on Main Looper", Looper.getMainLooper().isCurrentThread)
        val tempDir = Files.createTempDirectory("ysiken_pc_disconnect_race_test").toFile()
        val mainThreadReads = AtomicInteger(0)
        val bgThreadReads = AtomicInteger(0)
        val readStarted = CountDownLatch(1)
        val readGate = CountDownLatch(1)
        val spyContext = createSpyPrefsContext(
            tempDir = tempDir,
            mainThreadReads = mainThreadReads,
            bgThreadReads = bgThreadReads,
            readStarted = readStarted,
            readGate = readGate,
        )
        val persistence = PlaybackPersistence(spyContext)
        persistence.save(sampleSnapshot())
        val (connection, cacheManager, _) = createTestPlayerConnection(spyContext, persistence)
        connection.cancelInitialConnectForTest()

        try {
            connection.seedSessionStateForTest(
                nowPlaying = NowPlaying("vid_1", "Track 1", "Artist 1", "https://example.invalid/thumb_1.jpg", durationSec = 180L),
                queue = listOf(QueueEntry("vid_1", "Track 1", "Artist 1", "https://example.invalid/thumb_1.jpg", 180L, true, 0)),
                positionMs = 45_000L,
                durationMs = 180_000L,
                isPlaying = true,
            )

            mainThreadReads.set(0)
            connection.handleControllerDisconnectedForTest()
            assertTrue("Background IO load must start", readStarted.await(5, TimeUnit.SECONDS))

            // User dismisses mini player while IO load is still blocked in flight.
            connection.stopAndClear()
            readGate.countDown()
            drainDisconnectCheck(connection)

            assertEquals(0, mainThreadReads.get())
            assertNull(connection.nowPlaying.value)
            assertTrue(connection.queue.value.isEmpty())
            assertEquals(0L, connection.positionMs.value)
            assertNull(persistence.load())
        } finally {
            readGate.countDown()
            connection.release()
            runCatching { cacheManager.cache.release() }
            tempDir.deleteRecursively()
        }
    }
}
