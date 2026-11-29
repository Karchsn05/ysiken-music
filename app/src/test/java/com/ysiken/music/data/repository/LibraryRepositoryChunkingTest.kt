package com.ysiken.music.data.repository

import androidx.room.Room
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.PlaylistSongCrossRef
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.downloader.AudioTagger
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
class LibraryRepositoryChunkingTest {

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

    @Test
    fun getSongsByIds_withEmptyList_returnsEmptyList() = runBlocking {
        val result = repository.getSongsByIds(emptyList())
        assertTrue(result.isEmpty())
    }

    @Test
    fun getSongsByIds_withLargeCollection_chunksAt900WithoutSQLiteException() = runBlocking {
        val totalSongs = 1500
        val songs = (1..totalSongs).map { index ->
            SongEntity(
                videoId = "video_$index",
                title = "Title $index",
                artist = "Artist $index",
                durationSec = 180,
                thumbnail = "",
            )
        }
        database.libraryDao().upsertSongs(songs)

        val queryIds = (1..totalSongs).map { "video_$it" }

        // LOG-04: Batch queries with 1,200+ IDs execute cleanly via LibraryDao.getSongsByIds with 0 SQLiteException
        val daoResult = database.libraryDao().getSongsByIds(queryIds)
        assertEquals(totalSongs, daoResult.size)

        // Verify repository-level chunked retrieval
        val repoResult = repository.getSongsByIds(queryIds)
        assertEquals(totalSongs, repoResult.size)
        assertEquals(queryIds.toSet(), repoResult.map { it.videoId }.toSet())
    }

    @Test
    fun playlistNamesForVideoIds_withEmptyList_returnsEmptyMap() = runBlocking {
        val result = repository.playlistNamesForVideoIds(emptyList())
        assertTrue(result.isEmpty())
    }

    @Test
    fun playlistNamesForVideoIds_withLargeCollection_chunksAt900WithoutSQLiteException() = runBlocking {
        val playlistId = database.libraryDao().insertPlaylist(PlaylistEntity(name = "Rock Classics", createdAt = 1L))
        val totalSongs = 1250
        val songs = (1..totalSongs).map { index ->
            SongEntity(
                videoId = "pl_track_$index",
                title = "Track $index",
                artist = "Band $index",
                durationSec = 200,
                thumbnail = "",
            )
        }
        database.libraryDao().upsertSongs(songs)

        // Insert playlist membership rows in chunks
        val playlistSongs = (1..totalSongs).map { index ->
            PlaylistSongCrossRef(
                playlistId = playlistId,
                videoId = "pl_track_$index",
                position = index,
            )
        }
        playlistSongs.chunked(500).forEach { batch ->
            database.libraryDao().addSongsToPlaylist(batch)
        }

        val queryIds = (1..totalSongs).map { "pl_track_$it" }

        // Verify DAO level chunking with 1250 IDs
        val daoTuples = database.libraryDao().playlistNamesForVideoIds(queryIds)
        assertEquals(totalSongs, daoTuples.size)

        // Verify repository level chunking and grouping
        val mapped = repository.playlistNamesForVideoIds(queryIds)
        assertEquals(totalSongs, mapped.size)
        assertEquals(listOf("Rock Classics"), mapped["pl_track_1"])
        assertEquals(listOf("Rock Classics"), mapped["pl_track_1250"])
    }

    @Test
    fun unlikeChunked_withLargeCollection_updatesTimestampAndUnlikesWithoutSQLiteException() = runBlocking {
        val totalSongs = 1200
        val songs = (1..totalSongs).map { index ->
            SongEntity(
                videoId = "liked_$index",
                title = "Title $index",
                artist = "Artist $index",
                durationSec = 180,
                thumbnail = "",
                liked = true,
                likedAt = 1000L,
            )
        }
        database.libraryDao().upsertSongs(songs)

        val unlikingIds = (1..totalSongs).map { "liked_$it" }
        val testNow = 2000L
        database.libraryDao().unlikeChunked(unlikingIds, testNow)

        val unlikedSongs = database.libraryDao().getSongsByIds(unlikingIds)
        assertEquals(totalSongs, unlikedSongs.size)
        assertTrue(unlikedSongs.all { !it.liked && it.likedAt == null && it.likedStateChangedAt == testNow })
    }

    @Test
    fun appendSongsBatch_withLargeCollection_chunksWithoutSQLiteException() = runBlocking {
        val playlistId = database.libraryDao().insertPlaylist(PlaylistEntity(name = "Mega List", createdAt = 1L))
        val totalSongs = 1200
        val songs = (1..totalSongs).map { index ->
            SongEntity(
                videoId = "batch_append_$index",
                title = "Title $index",
                artist = "Artist $index",
                durationSec = 180,
                thumbnail = "",
            )
        }
        database.libraryDao().appendSongsBatch(playlistId, songs)

        val count = database.libraryDao().playlistSongCount(playlistId)
        assertEquals(totalSongs, count)
    }
}
