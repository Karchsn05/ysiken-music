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

/**
 * P2 (release-readiness) — `LibraryDao.likedAll` tam-kuyruk sözleşmesi.
 *
 * Eski sorgu `LIMIT 500` içeriyordu ve 501+. beğeniyi sessizce kırpıyordu
 * (tam-kuyruk doktriniyle çelişki; `likedSongsOnce` zaten limitsizdi).
 * Bu test eski tavanın ÜZERİNE çıkarak kırpmanın kalktığını kanıtlar ve
 * `likedAll`/`likedSongsOnce` tam liste tutarlılığını (invariant) doğrular.
 */
@RunWith(RobolectricTestRunner::class)
class LikedAllFullQueueTest {

    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            MusicDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `likedAll returns the complete liked queue beyond the old 500 ceiling`() = runBlocking {
        val total = 600 // eski LIMIT 500'in bilinçli olarak üzerinde
        val songs = (1..total).map { index ->
            SongEntity(
                videoId = "liked_$index",
                title = "Title $index",
                artist = "Artist $index",
                durationSec = 180,
                thumbnail = "",
                liked = true,
                likedAt = index.toLong(),
            )
        }
        // Karışıklık (confusion) faktörü: beğenilmeyen satırlar da kuyrukta durur.
        val all = songs + (1..10).map { index ->
            SongEntity(
                videoId = "plain_$index",
                title = "Plain $index",
                artist = "Artist $index",
                durationSec = 180,
                thumbnail = "",
            )
        }
        database.libraryDao().upsertSongs(all)

        val likedAll = database.libraryDao().likedAll().first()

        assertEquals(total, likedAll.size)
        assertTrue(likedAll.all { it.liked })
    }

    @Test
    fun `likedAll and likedSongsOnce agree on the full liked set`() = runBlocking {
        val total = 520
        val songs = (1..total).map { index ->
            SongEntity(
                videoId = "liked_$index",
                title = "Title $index",
                artist = "Artist $index",
                durationSec = 200,
                thumbnail = "",
                liked = true,
                likedAt = (total - index).toLong(),
            )
        }
        database.libraryDao().upsertSongs(songs)

        val flowResult = database.libraryDao().likedAll().first()
        val onceResult = database.libraryDao().likedSongsOnce()

        assertEquals(onceResult.size, flowResult.size)
        assertEquals(onceResult.map { it.videoId }.toSet(), flowResult.map { it.videoId }.toSet())
        // Sıralama sözleşmesi: likedAt DESC. Entity'de likedAt null olabilir;
        // SQLite NULL'u en küçük sayar (DESC'te en sona düşer), bu yüzden
        // nulls-last karşılaştırıcı ile tam sıra (null satırlar dahil) doğrulanır.
        assertEquals(
            flowResult.map { it.likedAt },
            flowResult.map { it.likedAt }.sortedByDescending { it ?: Long.MIN_VALUE },
        )
    }
}
