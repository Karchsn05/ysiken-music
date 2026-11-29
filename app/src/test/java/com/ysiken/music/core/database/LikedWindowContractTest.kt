package com.ysiken.music.core.database

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * perf-audit P1-4 — `likedWindow(limit)` sözleşmesi.
 *
 * Ev rafı yalnız ilk N beğeniyi gösterir; bu yüzden DAO penceresi:
 *  - `likedAt DESC` sırasını korur,
 *  - LIMIT'i uygular,
 *  - pasif Hi-Fi dosyalarını (`hidden = 1`, kitaplık listelerinde görünmez)
 *    akıtmaz ve `likedCount` aynı görünür kümeyi sayar (paging tutarlılığı).
 * Tam liste tüketicileri (`likedAll`, `likedSongs`) bu değişiklikten etkilenmez.
 */
@RunWith(RobolectricTestRunner::class)
class LikedWindowContractTest {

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
    fun `likedWindow returns newest liked non-hidden rows within the limit`() = runBlocking {
        val visible = (1..20).map { index ->
            song("liked_$index", liked = true, likedAt = index.toLong())
        }
        val hiddenLiked = song("hidden_liked", liked = true, likedAt = 999L, hidden = true)
        val unliked = song("unliked", liked = false, likedAt = null)
        dao.upsertSongs(visible + hiddenLiked + unliked)

        val window = dao.likedWindow(5).first()

        assertEquals(
            listOf("liked_20", "liked_19", "liked_18", "liked_17", "liked_16"),
            window.map { it.videoId },
        )
        // Görünür pencere sayacı: hidden=1 beğeni sayılmaz (paging asla
        // ulaşılamayacak bir toplamla sonsuz "daha fazla" istemez).
        assertEquals(20, dao.likedCount().first())

        // Tam-kuyruk tüketicileri eski davranışta kalır (hidden satır dahil).
        assertEquals(21, dao.likedSongs().first().size)
        assertEquals(21, dao.likedAll().first().size)
    }

    @Test
    fun `likedWindow limit fifteen matches the home shelf contract`() = runBlocking {
        dao.upsertSongs((1..20).map { index ->
            song("liked_$index", liked = true, likedAt = index.toLong())
        })

        val window = dao.likedWindow(15).first()

        assertEquals(15, window.size)
        assertEquals("liked_20", window.first().videoId)
        assertEquals("liked_6", window.last().videoId)
    }

    @Test
    fun `empty library yields empty window and zero count`() = runBlocking {
        assertEquals(emptyList<SongEntity>(), dao.likedWindow(15).first())
        assertEquals(0, dao.likedCount().first())
    }

    private fun song(
        id: String,
        liked: Boolean,
        likedAt: Long?,
        hidden: Boolean = false,
    ) = SongEntity(
        videoId = id,
        title = id,
        artist = "artist",
        durationSec = 180,
        thumbnail = "",
        liked = liked,
        likedAt = likedAt,
        hidden = hidden,
    )
}
