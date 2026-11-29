package com.ysiken.music.ui.browse

import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.BrowseResult
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowableArtistTest {

    @Test
    fun `artist without browse id is not followable`() {
        val result = BrowseResult.ArtistDetail(
            artist = Artist(browseId = "", name = "Artist", thumbnail = ""),
            songs = emptyList(),
            albums = emptyList(),
        )

        assertEquals(null, followableArtistId(result))
    }

    @Test
    fun `artist with browse id remains followable`() {
        val result = BrowseResult.ArtistDetail(
            artist = Artist(browseId = "UC123", name = "Artist", thumbnail = ""),
            songs = emptyList(),
            albums = emptyList(),
        )

        assertEquals("UC123", followableArtistId(result))
    }
}
