package com.ysiken.music.core.database

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LibraryDaoTransactionInvariantTest {
    private lateinit var database: MusicDatabase
    private lateinit var dao: LibraryDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            MusicDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.libraryDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `playlist append preserves existing song state and dense remove restore order`() = runBlocking {
        val playlistId = dao.insertPlaylist(PlaylistEntity(name = "list", createdAt = 1))
        val existing = song("b").copy(liked = true, likedAt = 42, downloaded = true, filePath = "saved")
        dao.upsertSong(existing)
        dao.appendSongToPlaylist(playlistId, song("a"))
        dao.appendSongToPlaylist(playlistId, song("b"))
        dao.appendSongToPlaylist(playlistId, song("c"))
        dao.appendSongToPlaylist(playlistId, song("b").copy(title = "replacement"))

        assertEquals(listOf("a", "b", "c"), dao.playlistSongs(playlistId).first().map { it.videoId })
        val preserved = dao.songById("b")!!
        assertTrue(preserved.liked)
        assertEquals(42L, preserved.likedAt)
        assertTrue(preserved.downloaded)
        assertEquals("saved", preserved.filePath)
        assertEquals("b", preserved.title)

        val removedPosition = dao.removeSongFromPlaylistDense(playlistId, "b")
        assertEquals(1, removedPosition)
        assertEquals(listOf("a", "c"), dao.playlistSongs(playlistId).first().map { it.videoId })
        dao.restoreSongToPlaylist(playlistId, song("b"), removedPosition)
        assertEquals(listOf("a", "b", "c"), dao.playlistSongs(playlistId).first().map { it.videoId })
    }

    @Test
    fun `playlist deletion removes membership rows atomically`() = runBlocking {
        val playlistId = dao.insertPlaylist(PlaylistEntity(name = "list", createdAt = 1))
        dao.appendSongToPlaylist(playlistId, song("a"))

        dao.deletePlaylist(playlistId)

        assertEquals(0, dao.playlistSongCount(playlistId))
        assertEquals(null, dao.playlistById(playlistId))
    }

    @Test
    fun `legacy list and search DAO entry points enforce finite result bounds`() = runBlocking {
        dao.upsertSongs((0 until 501).map { index ->
            song("song-$index").copy(liked = true, likedAt = index.toLong(), lastPlayedAt = index.toLong())
        })

        // Track 3: playHistoryAll is now unbounded (infinite history)
        assertEquals(501, dao.playHistoryAll().first().size)
        // P2 (release-readiness): likedAll tam kuyruğa döndü (eski LIMIT 500
        // kalktı) — 501. beğeni de dönmeli; tavan davranışı LikedAllFullQueueTest
        // 600'e kadar taşarak ayrıca doğrular.
        assertEquals(501, dao.likedAll().first().size)
        assertEquals(100, dao.searchLocalSongs("song", Int.MAX_VALUE).size)
    }

    private fun song(id: String) = SongEntity(
        videoId = id,
        title = id,
        artist = "artist",
        durationSec = 1,
        thumbnail = "",
    )
}
