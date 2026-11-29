package com.ysiken.music.data.sync

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ysiken.music.core.database.FollowedArtistEntity
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.EffectiveNetworkState
import com.ysiken.music.core.network.parser.PlayerResult
import com.ysiken.music.data.auth.YouTubeSession
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.data.jam.JamInternetLink
import com.ysiken.music.data.repository.MusicRepositoryImpl
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.model.StreamFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

class M2DataAndJamTest {

    // ─────────────────────────── 1. Room Migration v13 -> v14 ───────────────────────────

    @Test
    fun `migration 13 to 14 executes non-destructive DDL and backfills likedStateChangedAt`() {
        val migration = MusicDatabase.MIGRATION_13_14
        assertEquals(13, migration.startVersion)
        assertEquals(14, migration.endVersion)

        val executedSql = mutableListOf<String>()
        val handler = InvocationHandler { _, method, args ->
            if (method.name == "execSQL") {
                executedSql += args?.firstOrNull().toString()
            }
            null
        }
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
            handler,
        ) as SupportSQLiteDatabase

        migration.migrate(db)

        assertEquals(
            listOf(
                "ALTER TABLE songs ADD COLUMN likedStateChangedAt INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE songs ADD COLUMN syncPending INTEGER NOT NULL DEFAULT 0",
                "UPDATE songs SET likedStateChangedAt = COALESCE(likedAt, 0)",
            ),
            executedSql,
        )

        // Verify default entity instantiation maintains non-null values
        val song = SongEntity(
            videoId = "v1",
            title = "Title",
            artist = "Artist",
            durationSec = 200,
            thumbnail = "thumb",
        )
        assertEquals(0L, song.likedStateChangedAt)
        assertFalse(song.syncPending)
    }

    // ─────────────────────────── 2. YouTube Sync Timestamp Conflict Resolution ───────────────────────────

    @Test
    fun `zombie re-liking is eliminated when local unlike is newer than remote like`() = runBlocking {
        val api = FakeApi().apply {
            remoteLiked = listOf(
                remoteSong("zombie1", dateAddedSec = 1L), // 1,000ms
                remoteSong("fresh2", dateAddedSec = 5L),  // 5,000ms
            )
        }
        val store = FakeLocalStore().apply {
            // Local unlike occurred at t=2,000ms (> remote t=1,000ms)
            songs["zombie1"] = songEntity("zombie1", liked = false, likedStateChangedAt = 2000L)
            // Fresh song does not exist locally
        }

        val syncEngine = YouTubeSyncEngine(
            api = api,
            localStore = store,
            playlistMappings = FakePlaylistMappings(),
            sessionProvider = FakeSessionProvider(YouTubeSession(cookie = "SAPISID=cookie")),
        )

        val result = syncEngine.executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        // Only fresh2 should be imported; zombie1 must NOT be re-liked
        assertEquals(1, result.likedSongsImported)
        assertFalse("Zombie song must remain unliked locally", store.songs.getValue("zombie1").liked)
        assertTrue("Fresh song must be imported as liked", store.songs.getValue("fresh2").liked)
    }

    @Test
    fun `zombie re-liking is eliminated when remote timestamp is missing and local unlike exists`() = runBlocking {
        val api = FakeApi().apply {
            // Remote response with 0L timestamp (typical VLLM playlist response)
            remoteLiked = listOf(remoteSong("zombie_notime", dateAddedSec = 0L))
        }
        val store = FakeLocalStore().apply {
            songs["zombie_notime"] = songEntity("zombie_notime", liked = false, likedStateChangedAt = 1000L)
        }

        val syncEngine = YouTubeSyncEngine(
            api = api,
            localStore = store,
            playlistMappings = FakePlaylistMappings(),
            sessionProvider = FakeSessionProvider(YouTubeSession(cookie = "SAPISID=cookie")),
        )

        val result = syncEngine.executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(0, result.likedSongsImported)
        assertFalse(store.songs.getValue("zombie_notime").liked)
    }

    @Test
    fun `remote like is accepted when remote timestamp is newer than local unlike`() = runBlocking {
        val api = FakeApi().apply {
            // Remote like at t=10,000ms occurred AFTER local unlike at t=2,000ms
            remoteLiked = listOf(remoteSong("reliked_remote", dateAddedSec = 10L))
        }
        val store = FakeLocalStore().apply {
            songs["reliked_remote"] = songEntity("reliked_remote", liked = false, likedStateChangedAt = 2000L)
        }

        val syncEngine = YouTubeSyncEngine(
            api = api,
            localStore = store,
            playlistMappings = FakePlaylistMappings(),
            sessionProvider = FakeSessionProvider(YouTubeSession(cookie = "SAPISID=cookie")),
        )

        val result = syncEngine.executeSync(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = false),
        )

        assertEquals(1, result.likedSongsImported)
        assertTrue("Newer remote like should override older local unlike", store.songs.getValue("reliked_remote").liked)
    }

    // ─────────────────────────── 3. JamInternetLink KeepAlive ───────────────────────────

    @Test
    fun `jam internet link keepalive defaults to 120s and supports 180s non-interactive`() {
        assertEquals(120, JamInternetLink.KEEPALIVE_INTERACTIVE)
        assertEquals(180, JamInternetLink.KEEPALIVE_NON_INTERACTIVE)

        val link = JamInternetLink(room = "testroom", isHost = true)
        assertTrue(link.isInteractive)

        link.isInteractive = false
        assertFalse(link.isInteractive)
    }

    // ─────────────────────────── 4. Metered Data Saver Stream Resolution ───────────────────────────

    @Test
    fun `metered data saver enforces 48-64 kbps opus format resolution`() {
        val aac128 = StreamFormat(
            itag = 140,
            url = "https://stream/140",
            mimeType = "audio/mp4",
            bitrate = 128_000,
        )
        val opus160 = StreamFormat(
            itag = 251,
            url = "https://stream/251",
            mimeType = "audio/webm; codecs=\"opus\"",
            bitrate = 160_000,
        )
        val opus50 = StreamFormat(
            itag = 249,
            url = "https://stream/249",
            mimeType = "audio/webm; codecs=\"opus\"",
            bitrate = 50_000,
        )
        val muxedVideo = StreamFormat(
            itag = 22,
            url = "https://stream/22",
            mimeType = "video/mp4",
            bitrate = 1_500_000,
            hasVideo = true,
            isMuxed = true,
            height = 720,
        )

        val player = PlayerResult(
            videoId = "test_vid",
            title = "Test",
            author = "Artist",
            durationSec = 200,
            thumbnail = "thumb",
            formats = listOf(muxedVideo, aac128, opus160, opus50),
            ok = true,
        )

        // Standard resolution with high quality selects highest audio
        val standard = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = false,
            audioQuality = "high",
            videoQuality = null,
            isMeteredDataSaver = false,
        )
        assertEquals(140, standard?.itag) // bestPlayback / bestM4a

        // Metered data saver MUST restrict to 48-64 kbps Opus stream
        val dataSaver = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = false,
            audioQuality = "high",
            videoQuality = null,
            isMeteredDataSaver = true,
        )
        assertNotNull(dataSaver)
        assertEquals(249, dataSaver?.itag)
        assertEquals(50_000, dataSaver?.bitrate)
        assertTrue(dataSaver!!.mimeType.contains("opus"))

        // Even when video is requested, data saver restricts to 48-64 kbps Opus audio
        val dataSaverVideo = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = true,
            audioQuality = "high",
            videoQuality = 720,
            isMeteredDataSaver = true,
        )
        assertEquals(249, dataSaverVideo?.itag)
        assertFalse(dataSaverVideo!!.hasVideo)
    }

    // ─────────────────────────── Test Fakes ───────────────────────────

    private fun remoteSong(id: String, dateAddedSec: Long = 0L): Song = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist $id",
        durationSec = 180,
        thumbnail = "https://thumb/$id",
        dateAddedSec = dateAddedSec,
    )

    private fun songEntity(
        id: String,
        liked: Boolean,
        likedStateChangedAt: Long = 0L,
    ): SongEntity = SongEntity(
        videoId = id,
        title = "Title $id",
        artist = "Artist $id",
        durationSec = 180,
        thumbnail = "https://thumb/$id",
        liked = liked,
        likedAt = if (liked) 1000L else null,
        likedStateChangedAt = likedStateChangedAt,
    )

    private class FakeSessionProvider(private val session: YouTubeSession?) : YouTubeSessionProvider {
        override fun currentSession(): YouTubeSession? = session?.takeIf { it.isLoggedIn }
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
        val artists = LinkedHashMap<String, FollowedArtistEntity>()

        override suspend fun getSong(videoId: String): SongEntity? = songs[videoId]

        override suspend fun likedSongsOnce(): List<SongEntity> =
            songs.values.filter { it.liked }

        override suspend fun playlistsOnce(): List<PlaylistEntity> = playlists.toList()

        override suspend fun followedArtistsOnce(): List<FollowedArtistEntity> =
            artists.values.toList()

        override suspend fun ensureLiked(song: SongEntity) {
            val existing = songs[song.videoId]
            songs[song.videoId] = if (existing == null) {
                song.copy(liked = true, likedAt = System.currentTimeMillis(), likedStateChangedAt = System.currentTimeMillis())
            } else {
                existing.copy(liked = true, likedAt = System.currentTimeMillis(), likedStateChangedAt = System.currentTimeMillis())
            }
        }

        override suspend fun followArtist(artistId: String, name: String, thumbnail: String?) {
            artists.putIfAbsent(artistId, FollowedArtistEntity(artistId, name, thumbnail, System.currentTimeMillis()))
        }

        override suspend fun createPlaylist(name: String): Long = 1L

        override suspend fun appendPlaylistSongs(playlistId: Long, songs: List<SongEntity>): Int = 0
    }

    private class FakeApi : YouTubeMusicApi {
        var remoteLiked: List<Song> = emptyList()

        override suspend fun fetchLikedSongs(): List<Song> = remoteLiked
        override suspend fun likeSong(videoId: String): Boolean = true
        override suspend fun fetchFollowedArtists(): List<RemoteArtist> = emptyList()
        override suspend fun followArtist(artistId: String): Boolean = true
        override suspend fun fetchPlaylists(): List<RemotePlaylist> = emptyList()
    }
}
