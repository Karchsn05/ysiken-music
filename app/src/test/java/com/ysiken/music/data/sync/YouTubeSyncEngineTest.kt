package com.ysiken.music.data.sync

import androidx.room.Room
import com.ysiken.music.core.database.FollowedArtistEntity
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.auth.YouTubeSession
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.domain.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.IOException

/**
 * Faz 5b — seçim duyarlılığı ve iki yönlü birleştirme sözleşmesi.
 *
 * Bu testler özellikle iki regresyonu kilitler:
 *  - kullanıcı bir kutucuğu kapattığında o bölümün HİÇ çağrılmaması;
 *  - birleştirme sırasında yerel şarkı/indirme durumunun EKSİLMEMESİ.
 */
@RunWith(RobolectricTestRunner::class)
class YouTubeSyncEngineTest {

    private fun engine(
        api: FakeApi,
        store: FakeLocalStore,
        mappings: FakePlaylistMappings = FakePlaylistMappings(),
        session: YouTubeSession? = YouTubeSession(cookie = "SAPISID=test-cookie"),
    ): YouTubeSyncEngine = YouTubeSyncEngine(
        api = api,
        localStore = store,
        playlistMappings = mappings,
        sessionProvider = FakeSessionProvider(session),
    )

    @Test
    fun `unchecked artists section is never fetched or pushed`() = runBlocking {
        val api = FakeApi()
        val store = FakeLocalStore().apply {
            songs["local1"] = songEntity("local1", liked = true)
        }

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(0, api.fetchFollowedArtistsCalls)
        assertEquals(0, api.followArtistCalls)
        assertEquals(0, store.followArtistCalls)
        assertFalse(result.partial)
    }

    @Test
    fun `unchecked liked songs section is never fetched or pushed`() = runBlocking {
        val api = FakeApi()
        val store = FakeLocalStore().apply {
            songs["local1"] = songEntity("local1", liked = true)
            artists["UC-local"] = FollowedArtistEntity("UC-local", "Local Artist")
        }
        api.remoteArtists = listOf(RemoteArtist("UC-remote", "Remote Artist"))

        engine(api, store).executeSync(
            SyncScope(syncLikedSongs = false, syncArtists = true, syncPlaylists = false),
        )

        assertEquals(0, api.fetchLikedSongsCalls)
        assertEquals(0, api.likeCalls.size)
        assertEquals(1, api.followArtistCalls)
        assertEquals(1, store.followArtistCalls)
    }

    @Test
    fun `two-way liked merge adds remote songs and preserves every local download`() = runBlocking {
        val api = FakeApi().apply {
            remoteLiked = listOf(remoteSong("a"), remoteSong("b"))
        }
        val store = FakeLocalStore().apply {
            songs["a"] = songEntity("a", liked = true, downloaded = true)
            songs["cYouTube001"] = songEntity("cYouTube001", liked = true, downloaded = true)
            songs["d"] = songEntity("d", liked = false, downloaded = true)
        }

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(1, result.likedSongsImported)
        assertEquals(1, result.likedSongsPushed)
        assertEquals(listOf("cYouTube001"), api.likedVideoIds)

        // Hiçbir satır silinmedi; indirme işaretleri korundu.
        assertEquals(setOf("a", "b", "cYouTube001", "d"), store.songs.keys)
        assertTrue(store.songs.getValue("a").downloaded)
        assertTrue(store.songs.getValue("cYouTube001").downloaded)
        assertTrue(store.songs.getValue("d").downloaded)
        assertTrue(store.songs.getValue("cYouTube001").liked)
        assertFalse(store.songs.getValue("d").liked)
        // Uzak şarkı eklendi; indirilmiş gibi İŞARETLENMEDİ.
        assertTrue(store.songs.getValue("b").liked)
        assertFalse(store.songs.getValue("b").downloaded)
        assertNull(store.songs.getValue("b").filePath)
        assertFalse(result.partial)
    }

    @Test
    fun `already liked remote song is not pushed back and local metadata survives`() = runBlocking {
        val api = FakeApi().apply { remoteLiked = listOf(remoteSong("a")) }
        val store = FakeLocalStore().apply {
            songs["a"] = songEntity(
                "a",
                liked = true,
                downloaded = true,
                title = "Yerel Başlık",
                playCount = 42,
            )
        }

        engine(api, store).executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(0, api.likeCalls.size)
        assertEquals("Yerel Başlık", store.songs.getValue("a").title)
        assertEquals(42L, store.songs.getValue("a").playCount)
        assertTrue(store.songs.getValue("a").downloaded)
    }

    @Test
    fun `zombie re-like is skipped when local song has newer likedStateChangedAt than remote`() = runBlocking {
        val api = FakeApi().apply {
            remoteLiked = listOf(
                remoteSong("unlikedLocal").copy(dateAddedSec = 50L), // 50_000 ms
            )
        }
        val store = FakeLocalStore().apply {
            songs["unlikedLocal"] = songEntity(
                "unlikedLocal",
                liked = false,
                likedStateChangedAt = 80_000L, // unliked at 80_000 ms (local wins)
            )
        }

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(0, result.likedSongsImported)
        assertFalse(store.songs.getValue("unlikedLocal").liked)
    }

    @Test
    fun `network failure in one section keeps all local data and marks partial`() = runBlocking {
        val api = FakeApi().apply { failLikedSongs = true }
        val store = FakeLocalStore().apply {
            songs["a"] = songEntity("a", liked = true, downloaded = true)
            songs["b"] = songEntity("b", liked = false, downloaded = true)
        }

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertTrue(result.partial)
        assertTrue(result.warnings.any { it.contains("Beğenilen şarkılar") })
        assertEquals(setOf("a", "b"), store.songs.keys)
        assertTrue(store.songs.getValue("a").liked)
        assertTrue(store.songs.getValue("a").downloaded)
        assertTrue(store.songs.getValue("b").downloaded)
    }

    @Test
    fun `playlist access failure is reported as partial instead of being skipped`() = runBlocking {
        val api = FakeApi().apply { failPlaylists = true }
        val store = FakeLocalStore()

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = false, syncArtists = false, syncPlaylists = true),
        )

        assertTrue(result.partial)
        assertTrue(result.warnings.any { it.contains("Çalma listeleri") })
        assertEquals(0, store.playlists.size)
    }

    @Test
    fun `artists are merged both ways without removing local follows`() = runBlocking {
        val api = FakeApi().apply {
            remoteArtists = listOf(RemoteArtist("UC-remote", "Remote Artist", "thumb"))
        }
        val store = FakeLocalStore().apply {
            artists["UC-local"] = FollowedArtistEntity("UC-local", "Local Artist")
        }

        val result = engine(api, store).executeSync(
            SyncScope(syncLikedSongs = false, syncArtists = true, syncPlaylists = false),
        )

        assertEquals(1, result.artistsImported)
        assertEquals(1, result.artistsPushed)
        assertEquals(setOf("UC-local", "UC-remote"), store.artists.keys)
        assertEquals(listOf("UC-local"), api.followedArtistIds)
    }

    @Test
    fun `playlist import is idempotent and never overwrites downloaded songs`() = runBlocking {
        val api = FakeApi().apply {
            remotePlaylists = listOf(
                RemotePlaylist(
                    playlistId = "VLPL1",
                    title = "Yaz Listesi",
                    songs = listOf(remoteSong("a"), remoteSong("e")),
                ),
            )
        }
        val mappings = FakePlaylistMappings()
        val store = FakeLocalStore().apply {
            songs["a"] = songEntity("a", liked = true, downloaded = true)
        }
        val syncEngine = engine(api, store, mappings)

        val first = syncEngine.executeSync(
            SyncScope(syncLikedSongs = false, syncArtists = false, syncPlaylists = true),
        )
        val second = syncEngine.executeSync(
            SyncScope(syncLikedSongs = false, syncArtists = false, syncPlaylists = true),
        )

        assertEquals(1, first.playlistsImported)
        assertEquals(2, first.playlistSongsImported)
        assertEquals(0, second.playlistSongsImported)
        assertEquals(1, store.playlists.size)
        assertEquals(1L, mappings.localIdFor("VLPL1"))
        assertTrue(store.songs.getValue("a").downloaded)
        assertTrue(store.songs.getValue("a").liked)
        assertNotNull(store.songs["e"])
        assertFalse(store.songs.getValue("e").downloaded)
    }

    @Test
    fun `sync imported likes are not candidates for automatic audio download`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            MusicDatabase::class.java,
        )
            .allowMainThreadQueries()
            .build()
        try {
            val api = FakeApi().apply {
                remoteLiked = listOf(remoteSong("sync-import"), remoteSong("already-local"))
            }
            val dao = database.libraryDao()
            dao.insertSongIgnore(
                songEntity("already-local", liked = false, downloaded = true),
            )
            val syncEngine = YouTubeSyncEngine(
                api = api,
                localStore = RoomSyncLocalStore(dao, database.followedArtistDao()),
                playlistMappings = FakePlaylistMappings(),
                sessionProvider = FakeSessionProvider(YouTubeSession(cookie = "SAPISID=test-cookie")),
            )

            val result = syncEngine.executeSync(
                SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
            )

            assertEquals(2, result.likedSongsImported)
            assertTrue(dao.likedNotDownloadedSongs().isEmpty())
            assertFalse(dao.songById("sync-import")!!.autoDownloadEligible)
            assertFalse(dao.songById("already-local")!!.autoDownloadEligible)
            assertTrue(dao.songById("already-local")!!.downloaded)
            assertTrue(database.downloadQueueDao().allOnce().isEmpty())

            // Explicit local like actions remain eligible for the opt-in
            // automatic-download setting.
            dao.ensureAndSetLikedAtomic(
                songEntity("user-like", liked = false),
                liked = true,
            )
            assertEquals(listOf("user-like"), dao.likedNotDownloadedSongs().map { it.videoId })
        } finally {
            database.close()
        }
    }

    @Test
    fun `empty scope performs no authentication and no network work`() = runBlocking {
        val api = FakeApi()
        val store = FakeLocalStore()
        val tokenProvider = FakeSessionProvider(YouTubeSession(cookie = "SAPISID=test-cookie"))
        val syncEngine = YouTubeSyncEngine(api, store, FakePlaylistMappings(), tokenProvider)

        val result = syncEngine.executeSync(SyncScope.NONE)

        assertTrue(result.skipped)
        assertEquals(0, tokenProvider.calls)
        assertEquals(0, api.totalCalls)
        assertEquals(0, store.songs.size)
    }

    @Test
    fun `missing session blocks all network work`() = runBlocking {
        val api = FakeApi()
        val store = FakeLocalStore()
        val syncEngine = engine(api, store, session = null)

        val result = syncEngine.executeSync(SyncScope.ALL)

        assertTrue(result.skipped)
        assertEquals(0, api.totalCalls)
        assertEquals(0, store.songs.size)
    }

    // ─────────────────────────── fakes ───────────────────────────

    private fun remoteSong(id: String): Song = Song(
        videoId = id,
        title = "Remote $id",
        artist = "Artist $id",
        durationSec = 180,
        thumbnail = "https://img/$id",
    )

    private fun songEntity(
        id: String,
        liked: Boolean,
        downloaded: Boolean = false,
        title: String = "Song $id",
        playCount: Long = 0,
        likedStateChangedAt: Long = 0L,
    ): SongEntity = SongEntity(
        videoId = id,
        title = title,
        artist = "Artist $id",
        durationSec = 180,
        thumbnail = "https://img/$id",
        liked = liked,
        likedAt = if (liked) 1L else null,
        downloaded = downloaded,
        filePath = if (downloaded) "/music/$id.m4a" else null,
        playCount = playCount,
        likedStateChangedAt = likedStateChangedAt,
    )

    private class FakeSessionProvider(private val session: YouTubeSession?) : YouTubeSessionProvider {
        var calls = 0
        override fun currentSession(): YouTubeSession? {
            calls++
            return session?.takeIf { it.isLoggedIn }
        }
    }

    private class FakeApi : YouTubeMusicApi {
        var remoteLiked: List<Song> = emptyList()
        var remoteArtists: List<RemoteArtist> = emptyList()
        var remotePlaylists: List<RemotePlaylist> = emptyList()
        var failLikedSongs = false
        var failArtists = false
        var failPlaylists = false

        var fetchLikedSongsCalls = 0
        var fetchFollowedArtistsCalls = 0
        var fetchPlaylistsCalls = 0
        var followArtistCalls = 0
        val likeCalls = mutableListOf<String>()
        val likedVideoIds = mutableListOf<String>()
        val followedArtistIds = mutableListOf<String>()

        val totalCalls: Int
            get() = fetchLikedSongsCalls + fetchFollowedArtistsCalls +
                fetchPlaylistsCalls + followArtistCalls + likeCalls.size

        override suspend fun fetchLikedSongs(): List<Song> {
            fetchLikedSongsCalls++
            if (failLikedSongs) throw IOException("offline")
            return remoteLiked
        }

        override suspend fun likeSong(videoId: String): Boolean {
            likeCalls += videoId
            likedVideoIds += videoId
            return true
        }

        override suspend fun fetchFollowedArtists(): List<RemoteArtist> {
            fetchFollowedArtistsCalls++
            if (failArtists) throw IOException("offline")
            return remoteArtists
        }

        override suspend fun followArtist(artistId: String): Boolean {
            followArtistCalls++
            followedArtistIds += artistId
            return true
        }

        override suspend fun fetchPlaylists(): List<RemotePlaylist> {
            fetchPlaylistsCalls++
            if (failPlaylists) throw IOException("offline")
            return remotePlaylists
        }
    }

    private class FakePlaylistMappings : PlaylistMappingStore {
        private val map = mutableMapOf<String, Long>()
        override fun localIdFor(remotePlaylistId: String): Long? = map[remotePlaylistId]
        override fun bind(remotePlaylistId: String, localId: Long) {
            map[remotePlaylistId] = localId
        }
    }

    private class FakeLocalStore : SyncLocalStore {
        val songs = LinkedHashMap<String, SongEntity>()
        val playlists = mutableListOf<PlaylistEntity>()
        val playlistSongs = mutableMapOf<Long, MutableSet<String>>()
        val artists = LinkedHashMap<String, FollowedArtistEntity>()
        var followArtistCalls = 0
        private var nextPlaylistId = 1L

        override suspend fun getSong(videoId: String): SongEntity? = songs[videoId]

        override suspend fun likedSongsOnce(): List<SongEntity> =
            songs.values.filter { it.liked }

        override suspend fun playlistsOnce(): List<PlaylistEntity> = playlists.toList()

        override suspend fun followedArtistsOnce(): List<FollowedArtistEntity> =
            artists.values.toList()

        override suspend fun ensureLiked(song: SongEntity) {
            val existing = songs[song.videoId]
            songs[song.videoId] = if (existing == null) {
                song.copy(liked = true, likedAt = System.currentTimeMillis())
            } else {
                // Üretimdeki ensureAndSetLikedAtomic gibi YALNIZ beğeni alanları.
                existing.copy(liked = true, likedAt = System.currentTimeMillis())
            }
        }

        override suspend fun followArtist(artistId: String, name: String, thumbnail: String?) {
            followArtistCalls++
            artists.putIfAbsent(
                artistId,
                FollowedArtistEntity(
                    artistId = artistId,
                    name = name,
                    thumbnail = thumbnail,
                    followedAt = System.currentTimeMillis(),
                ),
            )
        }

        override suspend fun createPlaylist(name: String): Long {
            val id = nextPlaylistId++
            playlists += PlaylistEntity(id = id, name = name, createdAt = System.currentTimeMillis())
            return id
        }

        override suspend fun appendPlaylistSongs(playlistId: Long, songs: List<SongEntity>): Int {
            val members = playlistSongs.getOrPut(playlistId) { linkedSetOf() }
            var added = 0
            for (song in songs) {
                this.songs.putIfAbsent(song.videoId, song.copy(liked = false, likedAt = null))
                if (members.add(song.videoId)) added++
            }
            return added
        }
    }
}
