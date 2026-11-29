package com.ysiken.music.ui.library

import com.ysiken.music.core.database.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistDetailDataTest {

    @Test
    fun `select all identities include every loaded playlist row`() {
        val entities = listOf(song("first"), song("outside-first-page"), song("last"))

        assertEquals(
            setOf("first", "outside-first-page", "last"),
            entities.playlistSelectionIds(),
        )
    }

    @Test
    fun `playlist download request preserves complete song metadata`() {
        val entity = song("metadata").copy(
            thumbnailHigh = "high-thumb",
            localThumbPath = "/thumb.webp",
            localCoverPath = "/cover.webp",
            albumId = "album-id",
            albumName = "Album",
            artistBrowseId = "artist-id",
        )

        val request = entity.toPlaylistDownloadRequest()

        assertEquals(entity.videoId, request.song.videoId)
        assertEquals(entity.title, request.song.title)
        assertEquals(entity.artist, request.song.artist)
        assertEquals(entity.durationSec, request.song.durationSec)
        assertEquals(entity.thumbnail, request.thumbnailUrl)
        assertEquals(entity.thumbnailHigh, request.song.thumbnailHigh)
        assertEquals(entity.localThumbPath, request.song.localThumbPath)
        assertEquals(entity.localCoverPath, request.song.localCoverPath)
        assertEquals(entity.albumId, request.song.albumId)
        assertEquals(entity.albumName, request.song.albumName)
        assertEquals(entity.artistBrowseId, request.song.artistBrowseId)
    }

    private fun song(id: String) = SongEntity(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        durationSec = 180,
        thumbnail = "thumb-$id",
    )
}
