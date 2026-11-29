package com.ysiken.music.data.lyrics

import com.ysiken.music.core.database.LyricsDao
import com.ysiken.music.core.database.LyricsEntity
import com.ysiken.music.core.network.InnertubeClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class LyricsOfflineCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeLyricsDao : LyricsDao {
        private val store = LinkedHashMap<String, LyricsEntity>()

        override suspend fun byVideoId(videoId: String): LyricsEntity? = store[videoId]

        override suspend fun upsert(entity: LyricsEntity) {
            store[entity.videoId] = entity
        }

        override suspend fun delete(videoId: String) {
            store.remove(videoId)
        }

        override suspend fun count(): Int = store.size
    }

    @Test
    fun `LrcParser format and parse round-trip preserves lines and millisecond shifts`() {
        val original = listOf(
            LyricLine(0L, "Giriş"),
            LyricLine(12_340L, "Birinci satır"),
            LyricLine(12_341L, "İkinci satır (kaydırılmış +1ms)"),
            LyricLine(75_000L, ""),
            LyricLine(185_990L, "Son satır"),
        )
        val formatted = LrcParser.format(original)
        assertTrue(formatted.contains("[00:12.34] Birinci satır"))
        assertTrue(formatted.contains("[00:12.341] İkinci satır (kaydırılmış +1ms)"))

        val parsed = LrcParser.parse(formatted)
        assertEquals(original, parsed)
    }

    @Test
    fun `LrcParser parses offset metadata tag and shifts line timestamps`() {
        val lrc = """
            [ti:Test Title]
            [offset:+500]
            [00:01.00] First line
            [00:03.00] Second line
        """.trimIndent()

        val parsed = LrcParser.parse(lrc)
        assertEquals(2, parsed.size)
        assertEquals(1500L, parsed[0].timeMs)
        assertEquals("First line", parsed[0].text)
        assertEquals(3500L, parsed[1].timeMs)
        assertEquals("Second line", parsed[1].text)
    }

    @Test
    fun `LrcParser clamps extreme negative offset to 0ms preserving line order`() {
        val lrc = """
            [offset:-999999]
            [00:01.00] Line 1
            [00:02.00] Line 2
            [00:03.00] Line 3
        """.trimIndent()

        val parsed = LrcParser.parse(lrc)
        assertEquals(3, parsed.size)
        assertEquals(0L, parsed[0].timeMs)
        assertEquals("Line 1", parsed[0].text)
        assertEquals(0L, parsed[1].timeMs)
        assertEquals("Line 2", parsed[1].text)
        assertEquals(0L, parsed[2].timeMs)
        assertEquals("Line 3", parsed[2].text)
    }

    @Test
    fun `saveLyrics writes both Room DAO and local lrc file and getCachedLyrics reads offline`() = runTest {
        val dao = FakeLyricsDao()
        val lyricsDir = tempFolder.newFolder("lyrics")
        val repo = LyricsRepository(InnertubeClient(), dao, null).apply {
            lyricsDirOverride = lyricsDir
            httpCallOverride = { throw IOException("Must not hit network when cached") }
        }

        val sample = SyncedLyrics(
            lines = listOf(
                LyricLine(5_000L, "Merhaba dünya"),
                LyricLine(10_500L, "Çevrimdışı sözler"),
            ),
            plainLyrics = "Merhaba dünya\nÇevrimdışı sözler",
        )

        repo.saveLyrics("vid_123", sample)
        assertEquals(1, dao.count())
        val lrcFile = File(lyricsDir, "vid_123.lrc")
        assertTrue(lrcFile.exists())

        // 1) Room üzerinden okuma
        val fromRoom = repo.getCachedLyrics("vid_123")
        assertNotNull(fromRoom)
        assertEquals(sample.lines, fromRoom?.lines)

        // 2) Room silinse bile .lrc dosyasından okuma ve Room'a geri besleme
        dao.delete("vid_123")
        assertEquals(0, dao.count())
        val fromFile = repo.getCachedLyrics("vid_123")
        assertNotNull(fromFile)
        assertEquals(sample.lines, fromFile?.lines)
        assertEquals(1, dao.count())

        // 3) fetchSyncedLyricsResult çevrimdışıyken bile önbellekten Found döner
        val lookup = repo.fetchSyncedLyricsResult("vid_123", "Test", "Sanatçı", 180L)
        assertTrue(lookup is LyricsLookupResult.Found)
        assertEquals(sample.lines, (lookup as LyricsLookupResult.Found).lyrics.lines)
    }

    @Test
    fun `fetchSyncedLyricsResult distinguishes NetworkError from NotFound and Found`() = runTest {
        val dao = FakeLyricsDao()
        val lyricsDir = tempFolder.newFolder("lyrics_net")
        val repo = LyricsRepository(InnertubeClient(), dao, null).apply {
            lyricsDirOverride = lyricsDir
        }

        // 1) IOException -> NetworkError (B4: söz yok olarak işaretlenmez)
        repo.httpCallOverride = { throw IOException("No network connection") }
        val errResult = repo.fetchSyncedLyricsResult("vid_net_err", "Song", "Artist", 200L)
        assertTrue(errResult is LyricsLookupResult.NetworkError)
        assertNull(repo.getCachedLyrics("vid_net_err"))

        // 2) Boş JSON dizisi (200 OK ama eşleşme yok) -> NotFound
        repo.httpCallOverride = { "[]" }
        val notFoundResult = repo.fetchSyncedLyricsResult("vid_miss", "Unknown Song", "Artist", 200L)
        assertEquals(LyricsLookupResult.NotFound, notFoundResult)

        // 3) Eşleşme bulunduğunda -> Found + otomatik Room ve .lrc kaydı
        var requestCount = 0
        repo.httpCallOverride = {
            requestCount++
            """[{"syncedLyrics":"[00:01.00] First line\n[00:04.50] Second line","plainLyrics":"First line\nSecond line","duration":200}]"""
        }
        val foundResult = repo.fetchSyncedLyricsResult("vid_hit", "Hit Song", "Artist", 200L)
        assertTrue(foundResult is LyricsLookupResult.Found)
        assertEquals(1, requestCount)
        repo.httpCallOverride = { error("A cached video ID must not trigger another request") }
        assertTrue(repo.fetchSyncedLyricsResult("vid_hit", "Hit Song", "Artist", 200L) is LyricsLookupResult.Found)
        assertEquals(1, requestCount)
        val cached = repo.getCachedLyrics("vid_hit")
        assertNotNull(cached)
        assertEquals(2, cached?.lines?.size)
        assertTrue(File(lyricsDir, "vid_hit.lrc").exists())
    }
}
