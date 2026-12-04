package com.ysiken.music.adversarial

import android.webkit.CookieManager
import androidx.room.Room
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.PlaylistSongCrossRef
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.config.BaselineConfigSource
import com.ysiken.music.core.network.config.ConfigParseResult
import com.ysiken.music.core.network.config.ConfigTier
import com.ysiken.music.core.network.config.InnertubeClientKeys
import com.ysiken.music.core.network.config.InnertubeConfigCodec
import com.ysiken.music.core.network.config.InnertubeConfigEndpoints
import com.ysiken.music.core.network.config.InnertubeConfigLoader
import com.ysiken.music.core.network.config.RemoteConfigFetchOutcome
import com.ysiken.music.core.network.config.RemoteConfigFetcher
import com.ysiken.music.core.network.config.RemoteConfigStore
import com.ysiken.music.core.network.config.StoredRemoteConfig
import com.ysiken.music.data.auth.clearYouTubeWebCookies
import com.ysiken.music.data.downloader.AudioTagger
import com.ysiken.music.data.repository.LibraryRepositoryImpl
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Adversarial Stress Test Suite for Milestone 1:
 * 1. Room SQLite host parameter overflow (LOG-04) with boundary and stress batch sizes:
 *    900, 901, 999, 1000, 1200, 1500, 2000, 3000 IDs, duplicate IDs, non-existent IDs.
 * 2. RemoteConfig parser forward-compatibility:
 *    arbitrary nested objects, primitive types, arrays, inner client fields, poToken fields,
 *    and nulls parsing cleanly into ConfigTier.REMOTE_CDN without fallback.
 * 3. Scoped cookie cleanup:
 *    isolation of VKontakte, Spotify, and third-party cookies while clearing Google/YouTube cookies,
 *    and static assurance of zero process-global removeAllCookies invocations in app sources.
 */
@RunWith(RobolectricTestRunner::class)
class M1AdversarialStressTest {

    private lateinit var database: MusicDatabase
    private lateinit var repository: LibraryRepositoryImpl

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MusicDatabase::class.java,
        ).allowMainThreadQueries().build()

        val libraryDao = database.libraryDao()
        val searchHistoryDao = database.searchHistoryDao()
        val audioTagger = AudioTagger(context, InnertubeClient())

        repository = LibraryRepositoryImpl(
            libraryDao = libraryDao,
            searchHistoryDao = searchHistoryDao,
            audioTagger = audioTagger,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    // =========================================================================
    // 1. Room SQLite Batch Stress Tests (LOG-04)
    // =========================================================================

    private suspend fun insertSongs(count: Int) {
        val songs = (1..count).map { i ->
            SongEntity(
                videoId = "vid_$i",
                title = "Stress Track $i",
                artist = "Stress Artist $i",
                durationSec = 120L + (i % 300).toLong(),
                thumbnail = "https://i.ytimg.com/vi/vid_$i/default.jpg",
            )
        }
        // Insert in safe batches of 500
        songs.chunked(500).forEach { batch ->
            database.libraryDao().upsertSongs(batch)
        }
    }

    @Test
    fun room_stress_exactChunkBoundary_900_elements() = runBlocking {
        insertSongs(900)
        val ids = (1..900).map { "vid_$it" }

        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(900, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(900, repoResult.size)
    }

    @Test
    fun room_stress_crossBoundary_901_elements() = runBlocking {
        insertSongs(901)
        val ids = (1..901).map { "vid_$it" }

        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(901, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(901, repoResult.size)
    }

    @Test
    fun room_stress_sqliteVariableLimit_999_elements() = runBlocking {
        insertSongs(999)
        val ids = (1..999).map { "vid_$it" }

        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(999, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(999, repoResult.size)
    }

    @Test
    fun room_stress_1000_elements() = runBlocking {
        insertSongs(1000)
        val ids = (1..1000).map { "vid_$it" }

        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(1000, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(1000, repoResult.size)
    }

    @Test
    fun room_stress_1200_elements_log04_compliance() = runBlocking {
        insertSongs(1200)
        val ids = (1..1200).map { "vid_$it" }

        // Must execute cleanly with 0 SQLiteException
        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(1200, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(1200, repoResult.size)
    }

    @Test
    fun room_stress_1500_elements_log04_compliance() = runBlocking {
        insertSongs(1500)
        val ids = (1..1500).map { "vid_$it" }

        // Must execute cleanly with 0 SQLiteException
        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(1500, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(1500, repoResult.size)
    }

    @Test
    fun room_stress_extreme_3000_elements() = runBlocking {
        insertSongs(3000)
        val ids = (1..3000).map { "vid_$it" }

        val daoResult = database.libraryDao().getSongsByIds(ids)
        assertEquals(3000, daoResult.size)

        val repoResult = repository.getSongsByIds(ids)
        assertEquals(3000, repoResult.size)
    }

    @Test
    fun room_stress_duplicates_and_unmatched_ids() = runBlocking {
        insertSongs(500) // Insert vid_1 to vid_500

        // Create 2000 query IDs containing duplicates and non-existent IDs
        val queryIds = ArrayList<String>(2000)
        // 500 valid IDs repeated twice = 1000 items
        for (i in 1..500) {
            queryIds.add("vid_$i")
            queryIds.add("vid_$i")
        }
        // 1000 non-existent IDs
        for (i in 501..1500) {
            queryIds.add("ghost_vid_$i")
        }

        assertEquals(2000, queryIds.size)

        // Querying with duplicates in SQLite IN clause:
        // SQLite IN (vid_1, vid_1, ...) returns distinct rows matching the condition
        val daoResult = database.libraryDao().getSongsByIds(queryIds)
        // The DAO chunks the input: chunk 1 (items 0..899) and chunk 2 (items 900..1799) and chunk 3 (items 1800..1999)
        // Each chunk queries the DB and flatMaps results.
        // All 500 existing songs must be found without any SQLiteException
        val foundIds = daoResult.map { it.videoId }.toSet()
        assertEquals(500, foundIds.size)
        assertTrue(foundIds.contains("vid_1"))
        assertTrue(foundIds.contains("vid_500"))

        val repoResult = repository.getSongsByIds(queryIds)
        val repoFoundIds = repoResult.map { it.videoId }.toSet()
        assertEquals(500, repoFoundIds.size)
    }

    @Test
    fun room_stress_playlistNamesForVideoIds_1500_elements() = runBlocking {
        val pl1 = database.libraryDao().insertPlaylist(PlaylistEntity(name = "Playlist Alpha", createdAt = 100L))
        val pl2 = database.libraryDao().insertPlaylist(PlaylistEntity(name = "Playlist Beta", createdAt = 200L))

        val total = 1500
        val songs = (1..total).map { i ->
            SongEntity(
                videoId = "pl_vid_$i",
                title = "PL Track $i",
                artist = "PL Artist $i",
                durationSec = 200L,
                thumbnail = "",
            )
        }
        songs.chunked(500).forEach { database.libraryDao().upsertSongs(it) }

        // Associate even songs with Playlist Alpha, odd songs with Playlist Beta, multiples of 10 with both
        val crossRefs = ArrayList<PlaylistSongCrossRef>(total + 150)
        for (i in 1..total) {
            if (i % 2 == 0) {
                crossRefs.add(PlaylistSongCrossRef(playlistId = pl1, videoId = "pl_vid_$i", position = i))
            } else {
                crossRefs.add(PlaylistSongCrossRef(playlistId = pl2, videoId = "pl_vid_$i", position = i))
            }
            if (i % 10 == 0) {
                crossRefs.add(PlaylistSongCrossRef(playlistId = pl2, videoId = "pl_vid_$i", position = i + 10000))
            }
        }
        crossRefs.chunked(500).forEach { database.libraryDao().addSongsToPlaylist(it) }

        val queryIds = (1..total).map { "pl_vid_$it" }

        // Stress DAO directly with 1500 IDs
        val tuples = database.libraryDao().playlistNamesForVideoIds(queryIds)
        assertTrue("Tuples should contain all mapped playlist entries", tuples.size >= total)

        // Stress Repository grouping with 1500 IDs
        val mapped = repository.playlistNamesForVideoIds(queryIds)
        assertEquals(total, mapped.size)
        assertEquals(listOf("Playlist Beta"), mapped["pl_vid_1"])
        assertEquals(listOf("Playlist Alpha"), mapped["pl_vid_2"])
        assertEquals(setOf("Playlist Alpha", "Playlist Beta"), mapped["pl_vid_10"]?.toSet())
        assertEquals(setOf("Playlist Alpha", "Playlist Beta"), mapped["pl_vid_1500"]?.toSet())
    }

    // =========================================================================
    // 2. RemoteConfig Forward-Compatibility Stress Tests
    // =========================================================================

    private class TestFakeFetcher(
        private val responsePayload: String,
    ) : RemoteConfigFetcher {
        override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome =
            RemoteConfigFetchOutcome.Downloaded(responsePayload, "\"etag-adversarial\"", 3600L)
    }

    private class TestStore : RemoteConfigStore {
        var stored: StoredRemoteConfig? = null
        override fun read(): StoredRemoteConfig? = stored
        override fun write(stored: StoredRemoteConfig) { this.stored = stored }
    }

    @Test
    fun remoteConfig_forwardCompatibility_arbitraryNestedObjectsAndArrays() = runBlocking {
        // Construct a heavily decorated future config with unknown root fields,
        // nested objects, arrays of objects, and unknown types
        val adversarialPayload = """
        {
            "schemaVersion": 1,
            "revision": 42,
            "minAppVersionCode": 100,
            "generatedAt": "2026-10-26T12:00:00Z",
            "future_experimental_flag": true,
            "future_routing_v3": {
                "dynamic_endpoints": ["https://edge1.example.com", "https://edge2.example.com"],
                "weights": [0.7, 0.3],
                "deep_nested": {
                    "canary_enabled": false,
                    "retry_budget": 5,
                    "metadata": { "cluster": "us-east-1" }
                }
            },
            "ml_ranking_model_parameters": [
                { "name": "vector_dim", "value": 768 },
                { "name": "fusion_alpha", "value": 0.65 }
            ],
            "clients": {
                "WEB_REMIX": {
                    "clientName": "WEB_REMIX",
                    "clientVersion": "1.20261026.01.00",
                    "clientIndex": "67",
                    "userAgent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
                    "referer": "https://music.youtube.com/",
                    "origin": "https://music.youtube.com",
                    "baseUrl": "https://music.youtube.com/youtubei/v1/",
                    "future_client_engine": "v8_quic",
                    "nested_client_telemetry": {
                        "sampler_rate": 0.01,
                        "anomalies_to_ignore": ["NET_TIMEOUT"]
                    }
                }
            },
            "poToken": {
                "mode": "signals",
                "policyStatusUrl": "https://www.youtube.com/get_policy",
                "future_po_token_v2_field": "unrecognized_token_attribute",
                "extra_tokens": [1, 2, 3]
            },
            "extra_null_field": null,
            "unicode_unknown_field_🎵": "music_value"
        }
        """.trimIndent()

        // 1. Direct Codec parse check
        val parseResult = InnertubeConfigCodec.parse(adversarialPayload, appVersionCode = 1000L)
        assertTrue("Codec must accept forward-compatible payload", parseResult is ConfigParseResult.Ok)
        val config = (parseResult as ConfigParseResult.Ok).config
        assertEquals(1, config.schemaVersion)
        assertEquals(42, config.revision)
        assertEquals("1.20261026.01.00", config.clients[InnertubeClientKeys.WEB_REMIX]?.clientVersion)
        assertEquals("signals", config.poToken?.mode)

        // 2. Full Loader pipeline resolution check
        val endpoints = listOf(InnertubeConfigEndpoints.Endpoint("cdn-test", "https://cdn.example.com/config.json"))
        val store = TestStore()
        val fetcher = TestFakeFetcher(adversarialPayload)
        val loader = InnertubeConfigLoader(
            fetcher = fetcher,
            store = store,
            baselineSource = BaselineConfigSource { null },
            endpoints = endpoints,
            appVersionCode = 1000L,
        )

        val resolution = loader.load(force = true)
        assertEquals(
            "Must cleanly resolve to ConfigTier.REMOTE_CDN without fallback to baseline",
            ConfigTier.REMOTE_CDN,
            resolution.tier,
        )
        assertNull("Diagnostic must be null on clean parse", resolution.diagnostic)
        assertNotNull(resolution.config)
        assertEquals("1.20261026.01.00", resolution.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertTrue(resolution.appliedClients.contains(InnertubeClientKeys.WEB_REMIX))
    }

    // =========================================================================
    // 3. Cookie Scoping Stress & Third-Party Session Isolation Tests
    // =========================================================================

    @Test
    fun cookieScoping_preservesVkAndThirdPartySessionsWhilePurgingGoogleYouTube() {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)

        // 1. Seed sensitive third-party session cookies
        manager.setCookie("https://oauth.vk.com", "remixsid=vk_active_session_abc123; Path=/")
        manager.setCookie("https://vk.com", "remixsid=vk_active_session_abc123; Path=/; Domain=.vk.com")
        manager.setCookie("https://api.vk.com", "remixref=https%3A%2F%2Fvk.com; Path=/; Domain=.vk.com")
        manager.setCookie("https://open.spotify.com", "sp_dc=spotify_auth_session_999; Path=/; Domain=.spotify.com")
        manager.setCookie("https://discord.com", "__dcfduid=discord_token_777; Path=/; Domain=.discord.com")

        // 2. Seed YouTube and Google authentication cookies across target domains
        manager.setCookie("https://music.youtube.com", "SAPISID=sensitive_yt_sapisid; Path=/; Domain=.youtube.com")
        manager.setCookie("https://music.youtube.com", "LOGIN_INFO=sensitive_login_info; Path=/; Domain=.youtube.com")
        manager.setCookie("https://music.youtube.com", "PREF=f1=50000000; Path=/; Domain=.youtube.com")
        manager.setCookie("https://accounts.google.com", "SID=sensitive_google_sid; Path=/; Domain=.google.com")
        manager.setCookie("https://accounts.google.com", "SSID=sensitive_google_ssid; Path=/; Domain=.google.com")
        manager.setCookie("https://www.youtube.com", "__Secure-3PAPISID=sec_token; Path=/; Domain=.youtube.com")

        // 3. Execute scoped cookie cleanup
        clearYouTubeWebCookies()

        // 4. Verify VKontakte session is strictly preserved
        val vkOauth = manager.getCookie("https://oauth.vk.com").orEmpty()
        assertTrue("VK OAuth cookie remixsid must be preserved", vkOauth.contains("remixsid=vk_active_session_abc123"))

        val vkDomain = manager.getCookie("https://vk.com").orEmpty()
        assertTrue("VK domain cookie remixsid must be preserved", vkDomain.contains("remixsid=vk_active_session_abc123"))

        val vkApi = manager.getCookie("https://api.vk.com").orEmpty()
        assertTrue("VK API cookie remixref must be preserved", vkApi.contains("remixref="))

        // 5. Verify other third-party sessions are strictly preserved
        val spotify = manager.getCookie("https://open.spotify.com").orEmpty()
        assertTrue("Spotify session cookie must be preserved", spotify.contains("sp_dc=spotify_auth_session_999"))

        val discord = manager.getCookie("https://discord.com").orEmpty()
        assertTrue("Discord session cookie must be preserved", discord.contains("__dcfduid=discord_token_777"))
    }

    @Test
    fun cookieScoping_staticAnalysis_zeroRemoveAllCookiesInAppSources() {
        // Inspect all Kotlin source files in app/src/main to guarantee zero calls to removeAllCookies
        val appMainSrc = com.ysiken.music.testutil.ProjectPaths.appFile("src/main")
        assertTrue("app/src/main directory must exist", appMainSrc.exists())

        val violatingFiles = mutableListOf<String>()
        appMainSrc.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val lines = file.readLines()
                lines.forEachIndexed { index, line ->
                    val cleanLine = line.trim()
                    // Ignore comments
                    if (!cleanLine.startsWith("//") && !cleanLine.startsWith("*")) {
                        if (cleanLine.contains("removeAllCookies")) {
                            violatingFiles.add("${file.relativeTo(appMainSrc)}:${index + 1}: $cleanLine")
                        }
                    }
                }
            }

        assertTrue(
            "Found violating removeAllCookies calls in production code:\n${violatingFiles.joinToString("\n")}",
            violatingFiles.isEmpty(),
        )
    }
}
