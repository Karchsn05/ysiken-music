package com.ysiken.music.data.repository

import androidx.room.Room
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.MusicDatabase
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

/**
 * perf-audit P1-2 — `LibraryRepositoryImpl.searchLocalSongs` LIKE ön-filtresi.
 *
 * Kanıt stratejisi: DAO'yu delege eden sayaçlı bir sarmalayıcı ile
 * `getAllSearchableSongs()` (tam tablo) çağrısının geniş eşleşmelerde HİÇ
 * yapılmadığını yapısal olarak doğrular. Gecikme sayısı ölçülmez (BUILD/
 * cihaz gerekir) — bu test yalnız "tam tablo heap'e alınmıyor" kontratını
 * ölçer.
 *
 * Fallback kontratı: LIKE, SQLite'ta ASCII-dışı büyük/küçük harf ve Türkçe
 * diakritik/kesme işareti normalizasyonunu bilemez; ayrıca ranker'ın fuzzy
 * eşleşmelerini üretemez. Aday kümesi istenen limiti dolduramazsa mevcut
 * tam-tablo ranker davranışı korunur (kalite regresyonu yok).
 */
@RunWith(RobolectricTestRunner::class)
class LibrarySearchPrefilterTest {

    private lateinit var database: MusicDatabase
    private lateinit var countingDao: CountingLibraryDao
    private lateinit var repository: LibraryRepositoryImpl

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MusicDatabase::class.java,
        ).allowMainThreadQueries().build()

        countingDao = CountingLibraryDao(database.libraryDao())
        repository = LibraryRepositoryImpl(
            libraryDao = countingDao,
            searchHistoryDao = database.searchHistoryDao(),
            audioTagger = AudioTagger(context, InnertubeClient()),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `blank query and non-positive limit return empty without touching the table`() = runBlocking {
        assertEquals(emptyList<SongEntity>(), repository.searchLocalSongs("   ", 10))
        assertEquals(emptyList<SongEntity>(), repository.searchLocalSongs("needle", 0))
        assertEquals(0, countingDao.searchLocalSongsCalls)
        assertEquals(0, countingDao.getAllSearchableSongsCalls)
    }

    @Test
    fun `broad LIKE match ranks only the bounded candidate set`() = runBlocking {
        insert((1..200).map { index ->
            song("needle_$index", title = "Needle Song $index", playCount = index.toLong())
        })

        val results = repository.searchLocalSongs("needle", limit = 20)

        assertEquals(20, results.size)
        assertTrue(results.all { it.title.contains("Needle") })
        // Performans kontratı: tam tablo yüklenmedi; DAO LIMIT tavanı (100)
        // aday kümesi kullanıldı.
        assertEquals(0, countingDao.getAllSearchableSongsCalls)
        assertEquals(1, countingDao.searchLocalSongsCalls)
        assertEquals(100, countingDao.lastSearchLimit)
    }

    @Test
    fun `limit is respected on the LIKE candidate path`() = runBlocking {
        insert((1..200).map { index -> song("needle_$index", title = "Needle Song $index") })

        val results = repository.searchLocalSongs("needle", limit = 7)

        assertEquals(7, results.size)
        assertEquals(0, countingDao.getAllSearchableSongsCalls)
    }

    @Test
    fun `turkish diacritic and apostrophe variants still match via fallback`() = runBlocking {
        insert(
            listOf(
                song("ulasa", title = "Ulaş'a Ağıt", artist = "Grup Yorum"),
                song("noise", title = "Kuzu Kuzu", artist = "Tarkan"),
            ),
        )

        // LIKE '%ulasa agit%' ham başlıkla eşleşmez (kesme işareti + ASCII-dışı
        // katlama yok) → tam-tablo ranker fallback'i SearchRanker.normalize ile
        // eşleşmeyi korur.
        val results = repository.searchLocalSongs("ulasa agit", limit = 10)

        assertEquals(listOf("ulasa"), results.map { it.videoId })
        assertEquals(1, countingDao.getAllSearchableSongsCalls)
    }

    @Test
    fun `fuzzy typo query still finds the intended song via fallback`() = runBlocking {
        insert(
            listOf(
                song("kuzu", title = "Kuzu Kuzu", artist = "Tarkan"),
                song("noise", title = "Unrelated Track", artist = "Other Artist"),
            ),
        )

        val results = repository.searchLocalSongs("tarkn", limit = 10)

        assertEquals(listOf("kuzu"), results.map { it.videoId })
        assertEquals(1, countingDao.getAllSearchableSongsCalls)
    }

    @Test
    fun `hidden rows never surface on either path`() = runBlocking {
        insert(
            listOf(
                song("visible", title = "Needle Visible"),
                song("hidden", title = "Needle Hidden", hidden = true),
            ),
        )

        // Fast path (aday >= limit): DAO hidden = 0 filtresi.
        val fast = repository.searchLocalSongs("needle", limit = 1)
        assertEquals(listOf("visible"), fast.map { it.videoId })
        assertEquals(0, countingDao.getAllSearchableSongsCalls)

        // Fallback (aday < limit): getAllSearchableSongs da hidden = 0.
        val fallback = repository.searchLocalSongs("needle", limit = 10)
        assertEquals(listOf("visible"), fallback.map { it.videoId })
        assertEquals(1, countingDao.getAllSearchableSongsCalls)
    }

    /**
     * 10k satır senaryosu — yapısal test: 10.250 şarkılık tabloda geniş bir
     * LIKE sorgusu tam tabloyu Kotlin nesnesi olarak materialize ETMEZ
     * (`getAllSearchableSongsCalls == 0`). Gerçek tuş-başına gecikme ölçümü
     * BUILD + emülatör gerektirir; burada ÖLÇÜLMEZ.
     */
    @Test
    fun `ten thousand rows use the LIKE candidate path without full-table materialization`() = runBlocking {
        val total = 10_000
        val needleCount = 250
        val songs = ArrayList<SongEntity>(total + needleCount)
        for (index in 0 until total) {
            songs.add(song("track_$index", title = "Track $index"))
        }
        for (index in 0 until needleCount) {
            songs.add(song("needle_$index", title = "Needle Song $index"))
        }
        songs.chunked(500).forEach { database.libraryDao().upsertSongs(it) }

        val results = repository.searchLocalSongs("needle", limit = 40)

        assertEquals(40, results.size)
        assertTrue(results.all { it.title.contains("Needle") })
        assertEquals(0, countingDao.getAllSearchableSongsCalls)
        assertEquals(100, countingDao.lastSearchLimit)
    }

    private suspend fun insert(songs: List<SongEntity>) = database.libraryDao().upsertSongs(songs)

    private fun song(
        id: String,
        title: String,
        artist: String = "Artist",
        hidden: Boolean = false,
        playCount: Long = 0,
    ) = SongEntity(
        videoId = id,
        title = title,
        artist = artist,
        durationSec = 200,
        thumbnail = "",
        hidden = hidden,
        playCount = playCount,
    )

    /**
     * Room DAO'sunun gerçek implementasyonunu delege eder; yalnız iki sorgu
     * sayılır. Kotlin interface delegation sayesinde DAO'nun diğer tüm
     * (transaction dahil) metotları aynen çalışır.
     */
    private class CountingLibraryDao(
        private val delegate: LibraryDao,
    ) : LibraryDao by delegate {

        var searchLocalSongsCalls = 0
            private set
        var getAllSearchableSongsCalls = 0
            private set
        var lastSearchLimit = -1
            private set

        override suspend fun searchLocalSongs(query: String, limit: Int): List<SongEntity> {
            searchLocalSongsCalls++
            lastSearchLimit = limit
            return delegate.searchLocalSongs(query, limit)
        }

        override suspend fun getAllSearchableSongs(): List<SongEntity> {
            getAllSearchableSongsCalls++
            return delegate.getAllSearchableSongs()
        }
    }
}
