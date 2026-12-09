package com.ysiken.music.ui.home

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.StrictMode
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import coil.Coil
import coil.ImageLoader
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.ysiken.music.core.database.FollowedArtistDao
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.CipherResolver
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.Innertube
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.NetworkMonitor
import com.ysiken.music.core.player.CacheManager
import com.ysiken.music.core.player.OfflineRadioEngine
import com.ysiken.music.core.player.PlayableIndex
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.core.player.PlayerDataSourceFactory
import com.ysiken.music.core.util.DevicePerformanceManager
import com.ysiken.music.data.jam.JamController
import com.ysiken.music.data.player.PlaybackPersistence
import com.ysiken.music.data.repository.FeedbackRepository
import com.ysiken.music.data.repository.HomeRecommendationRepository
import com.ysiken.music.data.repository.HomeShelf
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import com.ysiken.music.ui.components.LocalIsLowSpec
import com.ysiken.music.ui.theme.YMusicTheme
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [34])
class HomeScreenUiPerfContractTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScopes = mutableListOf<CoroutineScope>()
    private val tempFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        DevicePerformanceManager.setLowSpecForTesting(null)
        Coil.reset()
        testScopes.forEach { it.cancel() }
        testScopes.clear()
        tempFiles.forEach { it.delete() }
        tempFiles.clear()
    }

    private fun installTestCoilLoader(context: Context) {
        val failingClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                },
            )
            .build()
        Coil.setImageLoader(
            ImageLoader.Builder(context)
                .okHttpClient(failingClient)
                .build(),
        )
    }

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { testScopes += it }

    private fun createHomeTestHarness(
        snapshotShelves: List<HomeShelf> = emptyList(),
        recentEntities: List<SongEntity> = emptyList(),
        likedEntities: List<SongEntity> = emptyList(),
        downloadedEntities: List<SongEntity> = emptyList(),
        frequentDaoEntitiesProvider: () -> List<SongEntity> = { emptyList() },
        downloadedIdsFlowProvider: () -> Flow<List<String>> = { flowOf(emptyList()) },
        likedIdsFlowProvider: () -> Flow<List<String>> = { flowOf(emptyList()) },
        onRefreshLookupCalled: ((String) -> Unit)? = null,
    ): HomeViewModel {
        val context = RuntimeEnvironment.getApplication()
        val appScope = newScope()
        val settingsRepository = SettingsRepository(context, appScope)
        settingsRepository.setOfflineMode(true)

        val networkMonitor = object : NetworkMonitor {
            override val isOnline: StateFlow<Boolean> = MutableStateFlow(false)
        }
        val connectivityPolicy = ConnectivityPolicy(networkMonitor, settingsRepository)
        val feedbackPrefs = context.getSharedPreferences(
            "home_perf_feedback_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        val feedbackRepository = FeedbackRepository(feedbackPrefs, syncPersistence = true)

        val libraryRepository = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "likedWindow" -> flowOf(likedEntities)
                "downloadedWindow" -> flowOf(downloadedEntities)
                "downloadedVideoIds" -> downloadedIdsFlowProvider()
                "likedVideoIds" -> likedIdsFlowProvider()
                "recentlyPlayed" -> flowOf(recentEntities)
                "downloadedFilesIncludingHidden" -> flowOf(emptyList<SongEntity>())
                "downloadedSongsOnce" -> emptyList<SongEntity>()
                "playHistoryAll" -> flowOf(emptyList<SongEntity>())
                "likedAll" -> flowOf(emptyList<SongEntity>())
                "songById" -> null
                "getSongsByIds" -> emptyList<SongEntity>()
                else -> defaultReturnValue(method.returnType)
            }
        } as LibraryRepository

        val libraryDao = Proxy.newProxyInstance(
            LibraryDao::class.java.classLoader,
            arrayOf(LibraryDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "downloadedSongsOnce" -> emptyList<SongEntity>()
                "getSongsByIds" -> emptyList<SongEntity>()
                "forgottenDownloadedSongs" -> emptyList<SongEntity>()
                "getAllLibraryVideoIds" -> {
                    onRefreshLookupCalled?.invoke(Thread.currentThread().name)
                    emptyList<String>()
                }
                "frequentPlays" -> frequentDaoEntitiesProvider()
                else -> defaultReturnValue(method.returnType)
            }
        } as LibraryDao

        val followedArtistDao = Proxy.newProxyInstance(
            FollowedArtistDao::class.java.classLoader,
            arrayOf(FollowedArtistDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "followedOnce" -> emptyList<Any>()
                else -> defaultReturnValue(method.returnType)
            }
        } as FollowedArtistDao

        val musicRepository = Proxy.newProxyInstance(
            MusicRepository::class.java.classLoader,
            arrayOf(MusicRepository::class.java),
        ) { _, method, _ ->
            defaultReturnValue(method.returnType)
        } as MusicRepository

        val downloadRepository = Proxy.newProxyInstance(
            DownloadRepository::class.java.classLoader,
            arrayOf(DownloadRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "tasks" -> MutableStateFlow(emptyList<Any>())
                else -> defaultReturnValue(method.returnType)
            }
        } as DownloadRepository

        val innertubeClient = InnertubeClient(connectivityPolicy)
        val innertube = Innertube(innertubeClient, CipherResolver(innertubeClient))
        val homeRecommendationRepository = HomeRecommendationRepository(
            innertube = innertube,
            libraryDao = libraryDao,
            followedArtistDao = followedArtistDao,
            musicRepository = musicRepository,
            feedbackRepository = feedbackRepository,
            connectivityPolicy = connectivityPolicy,
            playableIndex = null,
        )
        if (snapshotShelves.isNotEmpty()) {
            val snapFile = File.createTempFile("home_snap_", ".json", context.cacheDir)
            tempFiles += snapFile
            snapFile.writeText(Json.encodeToString(snapshotShelves), Charsets.UTF_8)
            homeRecommendationRepository.snapshotFileOverride = snapFile
        }

        val cacheManager = CacheManager(context)
        val playableIndex = PlayableIndex(libraryRepository, cacheManager, appScope)
        val dataSourceFactory = PlayerDataSourceFactory(
            context = context,
            musicRepository = musicRepository,
            cacheManager = cacheManager,
            settingsRepository = settingsRepository,
            libraryRepository = Lazy { libraryRepository },
            networkMonitor = networkMonitor,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            innertubeClient = innertubeClient,
        )
        val playerConnection = PlayerConnection(
            context = context,
            libraryRepository = libraryRepository,
            settingsRepository = settingsRepository,
            dataSourceFactory = dataSourceFactory,
            playableIndex = playableIndex,
            connectivityPolicy = connectivityPolicy,
            playbackPersistence = PlaybackPersistence(context),
        ).apply { cancelInitialConnectForTest() }
        val jamController = JamController(
            playerConnection = playerConnection,
            settingsRepository = settingsRepository,
            libraryRepository = libraryRepository,
            context = context,
        )
        val offlineRadioEngine = OfflineRadioEngine(
            libraryRepository = libraryRepository,
            playableIndex = playableIndex,
            feedbackRepository = feedbackRepository,
        )

        return HomeViewModel(
            libraryRepository = libraryRepository,
            homeRecommendationRepository = homeRecommendationRepository,
            musicRepository = musicRepository,
            playerConnection = playerConnection,
            downloadRepository = downloadRepository,
            settingsRepository = settingsRepository,
            jamController = jamController,
            connectivityPolicy = connectivityPolicy,
            playableIndex = playableIndex,
            offlineRadioEngine = offlineRadioEngine,
            feedbackRepository = feedbackRepository,
            appScope = appScope,
        )
    }

    private fun defaultReturnValue(returnType: Class<*>): Any? = when {
        returnType == Boolean::class.javaPrimitiveType -> false
        returnType == Int::class.javaPrimitiveType -> 0
        returnType == Long::class.javaPrimitiveType -> 0L
        returnType == Float::class.javaPrimitiveType -> 0f
        returnType == Double::class.javaPrimitiveType -> 0.0
        returnType == List::class.java -> emptyList<Any>()
        returnType == Set::class.java -> emptySet<Any>()
        returnType == Map::class.java -> emptyMap<Any, Any>()
        returnType == Flow::class.java -> flowOf<Any>()
        returnType == StateFlow::class.java -> MutableStateFlow<Any?>(null)
        else -> null
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10L))
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        org.junit.Assert.assertTrue("Koşul ${timeoutMs}ms içinde sağlanmadı", condition())
    }

    @Test
    fun `HomeViewModel deduplicates shelves and songs off Main Thread on loadFeed and refreshShelf`() {
        val duplicateShelves = listOf(
            HomeShelf(
                id = "quick_picks",
                title = "Hızlı Seçimler",
                songs = listOf(
                    Song(videoId = "qp_1", title = "QP Track 1", artist = "Artist 1"),
                    Song(videoId = "qp_1", title = "QP Track 1 Dup", artist = "Artist 1"),
                    Song(videoId = "qp_2", title = "QP Track 2", artist = "Artist 2"),
                ),
            ),
            HomeShelf(
                id = "trend",
                title = "Trend Müzikler",
                songs = listOf(
                    Song(videoId = "tr_1", title = "Trend One", artist = "Trend Artist"),
                    Song(videoId = "tr_1", title = "Trend One Dup", artist = "Trend Artist"),
                    Song(videoId = "tr_2", title = "Trend Two", artist = "Trend Artist 2"),
                ),
            ),
            HomeShelf(
                id = "trend",
                title = "Trend Duplicate Shelf",
                songs = listOf(
                    Song(videoId = "tr_3", title = "Should Be Dropped", artist = "Artist 3"),
                ),
            ),
            HomeShelf(
                id = "frequent_plays",
                title = "Sık Dinlenenler",
                songs = listOf(
                    Song(videoId = "fq_1", title = "Old Frequent", artist = "Freq Artist"),
                ),
            ),
        )

        val frequentEntities = mutableListOf<SongEntity>()
        val refreshCallerThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
        val vm = createHomeTestHarness(
            snapshotShelves = duplicateShelves,
            frequentDaoEntitiesProvider = { frequentEntities.toList() },
            onRefreshLookupCalled = { threadName -> refreshCallerThreads += threadName },
        )

        // Pump Robolectric MainLooper while Dispatchers.Default/IO load initial shelves
        awaitCondition { vm.feedState.value.shelves.isNotEmpty() }

        val loadedShelves = vm.feedState.value.shelves
        assertEquals(listOf("quick_picks", "trend", "frequent_plays"), loadedShelves.map { it.id })
        assertEquals(listOf("qp_1", "qp_2"), loadedShelves[0].songs.map { it.videoId })
        assertEquals(listOf("tr_1", "tr_2"), loadedShelves[1].songs.map { it.videoId })

        // Also test deduplicateHomeShelves helper directly
        val directDeduped = deduplicateHomeShelves(duplicateShelves)
        assertEquals(3, directDeduped.size)
        assertEquals(listOf("qp_1", "qp_2"), directDeduped[0].songs.map { it.videoId })

        // Verify refreshShelf runs off Main Thread & deduplicates refreshed shelf
        frequentEntities.addAll(
            listOf(
                SongEntity(videoId = "fq_new_1", title = "Fresh Frequent 1", artist = "Artist A", thumbnail = "", durationSec = 180L),
                SongEntity(videoId = "fq_new_2", title = "Fresh Frequent 2", artist = "Artist B", thumbnail = "", durationSec = 200L),
                SongEntity(videoId = "fq_new_3", title = "Fresh Frequent 3", artist = "Artist C", thumbnail = "", durationSec = 210L),
                SongEntity(videoId = "fq_new_4", title = "Fresh Frequent 4", artist = "Artist D", thumbnail = "", durationSec = 220L),
            ),
        )
        val mainThreadName = Thread.currentThread().name
        refreshCallerThreads.clear()
        vm.refreshShelf("frequent_plays")

        awaitCondition {
            vm.refreshingShelfId.value == null &&
                vm.feedState.value.shelves.firstOrNull { it.id == "frequent_plays" }?.songs?.size == 4
        }

        assertTrue("refreshShelf should invoke repository", refreshCallerThreads.isNotEmpty())
        assertTrue(
            "refreshShelf work must run off Main Thread '$mainThreadName', saw $refreshCallerThreads",
            refreshCallerThreads.none { it.startsWith("main", ignoreCase = true) },
        )
        val refreshedFrequent = vm.feedState.value.shelves.first { it.id == "frequent_plays" }
        assertEquals(4, refreshedFrequent.songs.size)
        assertEquals(
            refreshedFrequent.songs.size,
            refreshedFrequent.songs.distinctBy { it.videoId }.size,
        )
    }

    @Test
    fun `HomeViewModel downloadedIds and likedIds execute toSet off Main Thread`() {
        val mainThreadName = Thread.currentThread().name
        val downloadedMapperThread = AtomicReference<String?>(null)
        val likedMapperThread = AtomicReference<String?>(null)

        val vm = createHomeTestHarness(
            downloadedIdsFlowProvider = {
                flow {
                    downloadedMapperThread.set(Thread.currentThread().name)
                    emit(listOf("dl_1", "dl_1", "dl_2"))
                }
            },
            likedIdsFlowProvider = {
                flow {
                    likedMapperThread.set(Thread.currentThread().name)
                    emit(listOf("lk_1", "lk_2", "lk_2"))
                }
            },
        )

        val downloaded = AtomicReference<Set<String>>(emptySet())
        val liked = AtomicReference<Set<String>>(emptySet())
        val collectorScope = newScope()
        collectorScope.launch {
            downloaded.set(vm.downloadedIds.first { it.isNotEmpty() })
        }
        collectorScope.launch {
            liked.set(vm.likedIds.first { it.isNotEmpty() })
        }

        awaitCondition { downloaded.get().isNotEmpty() && liked.get().isNotEmpty() }

        assertEquals(setOf("dl_1", "dl_2"), downloaded.get())
        assertEquals(setOf("lk_1", "lk_2"), liked.get())

        val dlThread = downloadedMapperThread.get()
        val lkThread = likedMapperThread.get()
        assertTrue(
            "downloadedIds upstream/toSet must run on background DefaultDispatcher (not '$mainThreadName'), got '$dlThread'",
            dlThread != null && dlThread != mainThreadName && !dlThread.startsWith("main", ignoreCase = true),
        )
        assertTrue(
            "likedIds upstream/toSet must run on background DefaultDispatcher (not '$mainThreadName'), got '$lkThread'",
            lkThread != null && lkThread != mainThreadName && !lkThread.startsWith("main", ignoreCase = true),
        )
    }

    @Test
    fun `HomeScreen renders shelves in low-spec mode without Main-Thread File IO or collecting likedIds`() {
        val context = RuntimeEnvironment.getApplication()
        installTestCoilLoader(context)
        DevicePerformanceManager.setLowSpecForTesting(true)

        val likedIdsCollected = AtomicBoolean(false)
        val downloadedIdsCollected = AtomicBoolean(false)
        val clickedOptions = AtomicReference<Song?>(null)
        val settingsClicked = AtomicBoolean(false)

        val snapshotShelves = listOf(
            HomeShelf(
                id = "quick_picks",
                title = "Hızlı Seçimler",
                songs = listOf(
                    Song(
                        videoId = "qp_home_1",
                        title = "Quick Pick Alpha",
                        artist = "Alpha Artist",
                        localThumbPath = "/nonexistent/home_perf/qp1.jpg",
                        localCoverPath = "/nonexistent/home_perf/qp1_cov.jpg",
                    ),
                    Song(
                        videoId = "qp_home_2",
                        title = "Quick Pick Beta",
                        artist = "Beta Artist",
                        thumbnail = "https://example.invalid/qp2.jpg",
                    ),
                ),
            ),
            HomeShelf(
                id = "trend",
                title = "Trend Raflar",
                songs = listOf(
                    Song(
                        videoId = "shelf_card_1",
                        title = "Shelf Card Gamma",
                        artist = "Gamma Artist",
                        localThumbPath = "/nonexistent/home_perf/gamma.jpg",
                        thumbnail = "https://example.invalid/gamma.jpg",
                    ),
                ),
            ),
        )
        val recentEntities = listOf(
            SongEntity(
                videoId = "recent_1",
                title = "Recent Track Delta",
                artist = "Delta Artist",
                thumbnail = "",
                localThumbPath = "/nonexistent/home_perf/recent.jpg",
                durationSec = 195L,
            ),
        )
        val downloadedEntities = listOf(
            SongEntity(
                videoId = "dl_1",
                title = "Downloaded Track Epsilon",
                artist = "Epsilon Artist",
                thumbnail = "",
                localThumbPath = "/nonexistent/home_perf/dl.jpg",
                downloaded = true,
                durationSec = 210L,
            ),
        )

        val vm = createHomeTestHarness(
            snapshotShelves = snapshotShelves,
            recentEntities = recentEntities,
            downloadedEntities = downloadedEntities,
            downloadedIdsFlowProvider = {
                flow {
                    downloadedIdsCollected.set(true)
                    emit(listOf("dl_1"))
                }
            },
            likedIdsFlowProvider = {
                flow {
                    likedIdsCollected.set(true)
                    emit(listOf("lk_unused"))
                }
            },
        )

        // Wait for initial offline feed snapshot load (off Main Thread) before enforcing StrictMode on UI composition
        awaitCondition { vm.feedState.value.shelves.isNotEmpty() }
        assertTrue("Feed shelves should be populated before UI render", vm.feedState.value.shelves.isNotEmpty())

        val previousPolicy = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .penaltyDeath()
                .build(),
        )
        try {
            composeRule.setContent {
                YMusicTheme {
                    CompositionLocalProvider(LocalIsLowSpec provides true) {
                        HomeScreen(
                            onOpenOptions = { clickedOptions.set(it) },
                            backdrop = null,
                            onOpenSettings = { settingsClicked.set(true) },
                            viewModel = vm,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Ysiken Music").assertIsDisplayed()
            composeRule.onNodeWithText("Hızlı Seçimler").assertIsDisplayed()
            composeRule.onNodeWithText("Quick Pick Alpha").assertIsDisplayed()
            composeRule.onNodeWithText("Trend Raflar").assertIsDisplayed()
            composeRule.onNodeWithText("Shelf Card Gamma").assertIsDisplayed()

            composeRule.onNodeWithText("Shelf Card Gamma").performClick()
            composeRule.waitForIdle()

            assertTrue("downloadedIds should still be collected by HomeScreen", downloadedIdsCollected.get())
            assertFalse("HomeScreen must NOT collect unused likedIds flow", likedIdsCollected.get())
        } finally {
            StrictMode.setThreadPolicy(previousPolicy)
        }
    }
}
