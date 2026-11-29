package com.ysiken.music.ui.search

import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchViewModelStateTest {

    @Test
    fun `yeni arama nesli eski yanitin statei guncellemesini engeller`() {
        val generations = SearchGeneration()
        val oldQueryGeneration = generations.next()

        val newQueryGeneration = generations.next()

        assertFalse(generations.isCurrent(oldQueryGeneration))
        assertTrue(generations.isCurrent(newQueryGeneration))
    }

    @Test
    fun `sorgu degisince onceki arama ve sayfalama durumu temizlenir`() {
        val shelf = shelf("Eski sonuç", listOf(song("old", "Eski sonuç")))
        val oldState = SearchState(
            query = "eski",
            loading = true,
            loadingMore = true,
            result = SearchResult(listOf(shelf), continuation = "next"),
            suggestions = listOf("eski öneri"),
            visibleCount = 24,
            selectedFilter = SearchFilter.SONGS,
            filteredShelf = shelf,
            filterLoading = true,
            precomputedSongs = shelf.songs,
            isOfflineSearch = true,
        )

        val changed = oldState.withQueryChange("yeni")

        assertEquals("yeni", changed.query)
        assertFalse(changed.loading)
        assertFalse(changed.loadingMore)
        assertFalse(changed.filterLoading)
        assertNull(changed.result)
        assertNull(changed.filteredShelf)
        assertTrue(changed.suggestions.isEmpty())
        assertTrue(changed.precomputedSongs.isEmpty())
        assertFalse(changed.isOfflineSearch)
        assertEquals(SEARCH_PAGE_WINDOW, changed.visibleCount)
        assertEquals(SearchFilter.SONGS, changed.selectedFilter)
    }

    @Test
    fun `genel arama raflari tek listede birlikte siralanir`() {
        val lowRankFromFirstShelf = song("partial", "Kuzu Kuzu Remixleri")
        val exactFromSecondShelf = song("exact", "Kuzu Kuzu")
        val result = SearchResult(
            shelves = listOf(
                shelf("İlk raf", listOf(lowRankFromFirstShelf)),
                shelf("İkinci raf", listOf(exactFromSecondShelf)),
            ),
        )

        val ranked = rankMainSearchSongs(result, "Kuzu Kuzu")

        assertEquals(listOf("exact", "partial"), ranked.map { it.videoId })
    }

    @Test
    fun `playlists filter params uses literal equals instead of percent encoding`() {
        assertTrue(SearchFilter.PLAYLISTS.params.endsWith("="))
        assertFalse(SearchFilter.PLAYLISTS.params.contains("%3D"))
    }

    @Test
    fun `loadMore shelf matcher recognizes both Turkish and English Songs titles`() {
        assertTrue(isSongsShelfTitle("Şarkılar"))
        assertTrue(isSongsShelfTitle("Songs"))
        assertFalse(isSongsShelfTitle("Albümler"))
    }

    @Test
    fun `nextContinuationToken blocks repeated continuation loops`() {
        val seen = setOf("tok-1", "tok-2")
        assertNull(nextContinuationToken("tok-1", seen))
        assertNull(nextContinuationToken("tok-2", seen))
        assertNull(nextContinuationToken("   ", seen))
        assertEquals("tok-3", nextContinuationToken("tok-3", seen))
    }

    @Test
    fun `appendUnfilteredSearchPage keeps page1 order and deduplicates page2`() {
        val page1A = song("id1", "First Page Song")
        val page1B = song("id2", "Kuzu Kuzu")
        val page1 = listOf(page1A, page1B)
        val initial = SearchResult(
            shelves = listOf(shelf("Songs", page1)),
            continuation = "tok-1",
        )
        val page2Dup = song("id1", "First Page Song Duplicate")
        val page2New1 = song("id3", "Kuzu Kuzu Live")
        val page2New2 = song("id4", "Kuzu Kuzu")
        val page2Shelf = Shelf(
            title = "Songs",
            songs = listOf(page2Dup, page2New1, page2New2),
            albums = emptyList(),
            artists = emptyList(),
            playlists = emptyList(),
            continuation = "tok-1",
        )

        val (updatedResult, precomputed, _) = appendUnfilteredSearchPage(
            existing = initial,
            existingPrecomputed = page1,
            existingLyrics = emptyList(),
            page = page2Shelf,
            query = "Kuzu Kuzu",
            sortOrder = SearchSortOrder.RELEVANCE,
            seenContinuations = setOf("tok-1"),
        )

        // Page-1 order ("id1", "id2") must remain intact at the front
        assertEquals(listOf("id1", "id2"), precomputed.take(2).map { it.videoId })
        assertEquals(setOf("id1", "id2", "id3", "id4"), precomputed.map { it.videoId }.toSet())
        assertEquals(4, precomputed.size)
        // Repeated continuation token "tok-1" is cleared to prevent infinite loop
        assertNull(updatedResult.continuation)
        // Shelf merged into "Songs" instead of creating a duplicate shelf
        assertEquals(1, updatedResult.shelves.size)
    }

    private fun shelf(title: String, songs: List<Song>) = Shelf(
        title = title,
        songs = songs,
        albums = emptyList(),
        artists = emptyList(),
        playlists = emptyList(),
    )

    private fun song(id: String, title: String) = Song(
        videoId = id,
        title = title,
        artist = "Tarkan",
        durationSec = 210,
        albumId = null,
        albumName = null,
        artistBrowseId = null,
        kind = "Şarkı",
        playCount = 1_000,
    )
}
