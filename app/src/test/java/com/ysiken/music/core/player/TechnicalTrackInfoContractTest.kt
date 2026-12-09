package com.ysiken.music.core.player

import android.content.ContextWrapper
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TechnicalTrackInfoContractTest {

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

    private fun createTestPlayerConnection(
        isolatedContext: ContextWrapper,
        persistence: PlaybackPersistence,
    ): Pair<PlayerConnection, CacheManager> {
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
        return connection to cacheManager
    }

    @Test
    fun `getTechnicalTrackInfo without controller returns NA technical fields`() {
        val tempDir = Files.createTempDirectory("ysiken_tech_info_test").toFile()
        val isolatedContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = tempDir
            override fun getFilesDir(): File = tempDir
        }
        val persistence = PlaybackPersistence(isolatedContext)
        val (connection, cacheManager) = createTestPlayerConnection(isolatedContext, persistence)
        connection.cancelInitialConnectForTest()

        try {
            connection.seedSessionStateForTest(
                nowPlaying = NowPlaying(
                    videoId = "vid_1",
                    title = "Track 1",
                    artist = "Artist 1",
                    thumbnail = "https://example.invalid/thumb_1.jpg",
                    durationSec = 180L,
                ),
                queue = listOf(
                    QueueEntry(
                        videoId = "vid_1",
                        title = "Track 1",
                        artist = "Artist 1",
                        thumbnail = "https://example.invalid/thumb_1.jpg",
                        durationSec = 180L,
                        isCurrent = true,
                    ),
                ),
                positionMs = 0L,
                durationMs = 180_000L,
                isPlaying = false,
            )

            assertNull("Precondition: no controller connected", connection.controller)

            val info = connection.getTechnicalTrackInfo()
            assertEquals("vid_1", info.videoId)
            assertEquals("N/A", info.mimeType)
            assertEquals("N/A", info.codec)
            assertEquals(0, info.bitrateKbps)
            assertEquals(0, info.sampleRateHz)
            assertEquals("N/A", info.loudnessDb)
        } finally {
            connection.release()
            runCatching { cacheManager.cache.release() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `source uses measured loudness and selected audio track only`() {
        val source = findSourceFile(
            "src/main/java/com/ysiken/music/core/player/PlayerConnection.kt",
        ).readText()

        assertFalse("Hardcoded loudness string must be gone", source.contains("-14.0 LUFS"))
        assertTrue(
            "Measured loudness must come from PlayerDataSourceFactory cache",
            source.contains("getCachedLoudnessDb("),
        )
        assertTrue(source.contains("C.TRACK_TYPE_AUDIO"))

        val body = source
            .substringAfter("fun getTechnicalTrackInfo()")
            .substringBefore("fun seekTo(")
        assertTrue(
            "getTechnicalTrackInfo must query the cached loudness for the current videoId",
            body.contains("dataSourceFactory.getCachedLoudnessDb(vid)"),
        )
        assertTrue(
            "Only selected tracks may be read",
            body.contains("isTrackSelected(i)"),
        )
        assertFalse(body.contains("-14.0 LUFS"))
    }

    @Test
    fun `TechnicalTrackInfo field types and getter signature are preserved`() {
        val fieldsByName = TechnicalTrackInfo::class.java.declaredFields
            .associate { it.name to it.type }

        assertEquals(String::class.java, fieldsByName["videoId"])
        assertEquals(String::class.java, fieldsByName["mimeType"])
        assertEquals(String::class.java, fieldsByName["codec"])
        assertEquals(Integer.TYPE, fieldsByName["bitrateKbps"])
        assertEquals(Integer.TYPE, fieldsByName["sampleRateHz"])
        assertEquals(String::class.java, fieldsByName["loudnessDb"])
        assertEquals(String::class.java, fieldsByName["cacheState"])

        val method = PlayerConnection::class.java.getMethod("getTechnicalTrackInfo")
        assertEquals(TechnicalTrackInfo::class.java, method.returnType)
    }
}
