package com.ysiken.music.ui

import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PF-UI performans sözleşmesi:
 * 1) Sanatçı browseId negatif sonucu TTL'li önbelleğe yazılır (10 dk) —
 *    süre dolunca yeniden denenir, pozitif kayıt negatifi temizler.
 * 2) Genel arama fallback'i AYNI sorgu için `search`'ü TEK kez çağırır
 *    (eski kod eşleşme yoksa ikinci kez arıyordu) ve filtrelenmiş arama
 *    sonuç verirse genel arama hiç yapılmaz.
 *
 * Sahte saat enjekte edilir; SystemClock/Android bağımlılığı yoktur.
 */
class ArtistBrowseIdResolverTest {

    @Test
    fun `negative result is suppressed for ten minutes then retried`() {
        var now = 1_000L
        val memo = ArtistBrowseIdMemo(negativeTtlMs = 600_000L, clockMs = { now })

        memo.recordNegative("tarkan")
        assertTrue(memo.hasFreshNegative("tarkan"))

        now += 599_999L
        assertTrue(memo.hasFreshNegative("tarkan"))

        now += 1L // TTL doldu
        assertFalse(memo.hasFreshNegative("tarkan"))
        // Süresi dolan kayıt temizlendi: sonraki çağrı yine false döner.
        assertFalse(memo.hasFreshNegative("tarkan"))
    }

    @Test
    fun `positive result wins and clears stale negative`() {
        var now = 0L
        val memo = ArtistBrowseIdMemo(negativeTtlMs = 600_000L, clockMs = { now })

        memo.recordNegative("sezen aksu")
        memo.recordPositive("sezen aksu", "UC_SEZEN")

        assertEquals("UC_SEZEN", memo.positive("sezen aksu"))
        assertFalse(memo.hasFreshNegative("sezen aksu"))
        now += 600_001L
        assertFalse(memo.hasFreshNegative("sezen aksu"))
    }

    @Test
    fun `general search is called at most once per target`() = runBlocking {
        var searchCalls = 0
        val result = resolveArtistBrowseIdFromSearch(
            searchTarget = "Duman",
            searchFiltered = { _, _ -> Result.success(null) },
            search = { query ->
                searchCalls++
                assertEquals("Duman", query)
                Result.success(
                    SearchResult(
                        shelves = listOf(
                            shelfWithArtists(
                                Artist(browseId = "UC_DUMAN", name = "Duman", thumbnail = ""),
                            ),
                        ),
                    ),
                )
            },
        )

        assertEquals("UC_DUMAN", result)
        assertEquals(1, searchCalls)
    }

    @Test
    fun `matching artist is preferred over first artist, still one search`() = runBlocking {
        var searchCalls = 0
        val result = resolveArtistBrowseIdFromSearch(
            searchTarget = "Manga",
            searchFiltered = { _, _ -> Result.success(null) },
            search = {
                searchCalls++
                Result.success(
                    SearchResult(
                        shelves = listOf(
                            shelfWithArtists(
                                Artist(browseId = "UC_OTHER", name = "Başka Sanatçı", thumbnail = ""),
                                Artist(browseId = "UC_MANGA", name = "maNga", thumbnail = ""),
                            ),
                        ),
                    ),
                )
            },
        )

        assertEquals("UC_MANGA", result)
        assertEquals(1, searchCalls)
    }

    @Test
    fun `filtered hit short-circuits general search`() = runBlocking {
        var searchCalls = 0
        var filteredCalls = 0
        val result = resolveArtistBrowseIdFromSearch(
            searchTarget = "Teoman",
            searchFiltered = { query, params ->
                filteredCalls++
                assertEquals("Teoman", query)
                assertEquals(ARTIST_SEARCH_FILTER_PARAMS, params)
                Result.success(
                    Shelf(
                        title = "Sanatçılar",
                        songs = emptyList(),
                        albums = emptyList(),
                        artists = listOf(
                            Artist(browseId = "UC_TEOMAN", name = "Teoman", thumbnail = ""),
                        ),
                        playlists = emptyList(),
                    ),
                )
            },
            search = {
                searchCalls++
                Result.success(SearchResult(shelves = emptyList()))
            },
        )

        assertEquals("UC_TEOMAN", result)
        assertEquals(1, filteredCalls)
        assertEquals(0, searchCalls)
    }

    @Test
    fun `empty fallback yields null without extra search`() = runBlocking {
        var searchCalls = 0
        val result = resolveArtistBrowseIdFromSearch(
            searchTarget = "Yok Böyle Biri",
            searchFiltered = { _, _ -> Result.failure(IllegalStateException("offline")) },
            search = {
                searchCalls++
                Result.success(SearchResult(shelves = emptyList()))
            },
        )

        assertNull(result)
        assertEquals(1, searchCalls)
    }

    private fun shelfWithArtists(vararg artists: Artist) = Shelf(
        title = "Sanatçılar",
        songs = emptyList(),
        albums = emptyList(),
        artists = artists.toList(),
        playlists = emptyList(),
    )
}
