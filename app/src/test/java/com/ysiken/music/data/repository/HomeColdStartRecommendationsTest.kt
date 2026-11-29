package com.ysiken.music.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeColdStartRecommendationsTest {

    @Test
    fun `cold start retains followed artists alongside trend recommendations`() {
        val followed = HomeShelf("followed_artists", "Takip Ettiklerin", emptyList())
        val trend = HomeShelf("trend", "Trend Müzikler", emptyList())

        assertEquals(listOf(followed, trend), coldStartHomeShelves(followed, trend))
    }

    @Test
    fun `cold start keeps trend as fallback when no followed artists are available`() {
        val trend = HomeShelf("trend", "Trend Müzikler", emptyList())

        assertEquals(listOf(trend), coldStartHomeShelves(null, trend))
    }
    @Test
    fun `cold start populates popular hits and new releases alongside trend when library is empty`() {
        val trend = HomeShelf("trend", "Trend Müzikler", emptyList())
        val popular = HomeShelf("popular_hits", "Popüler Hit Parçalar", emptyList())
        val newReleases = HomeShelf("new_releases", "Yeni Çıkanlar ve Keşifler", emptyList())

        assertEquals(
            listOf(trend, popular, newReleases),
            coldStartHomeShelves(null, trend, popular, newReleases),
        )
    }
}
