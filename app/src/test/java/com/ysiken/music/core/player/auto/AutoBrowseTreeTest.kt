package com.ysiken.music.core.player.auto

import android.net.Uri
import com.ysiken.music.core.database.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AutoBrowseTree saf kontratı: browse kimlik dönüşümleri ve MediaItem
 * kurucularının metadata eşlemesi. Uri.parse gerçek davranışa ihtiyaç
 * duyduğu için Robolectric ile koşulur (PlaybackSessionContinuityTest deseni).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoBrowseTreeTest {

    @Test
    fun `root ve kategori sabitleri beklenen degerlerde`() {
        assertEquals("root", AutoBrowseTree.ROOT_ID)
        assertEquals("favorites", AutoBrowseTree.FAVORITES_ID)
        assertEquals("downloads", AutoBrowseTree.DOWNLOADS_ID)
        assertEquals("playlists", AutoBrowseTree.PLAYLISTS_ID)
        assertEquals("history", AutoBrowseTree.HISTORY_ID)
        assertEquals("playlist:", AutoBrowseTree.PLAYLIST_PREFIX)
    }

    @Test
    fun `playlistMediaId ve playlistIdOf birbirini tersine cevirir`() {
        assertEquals("playlist:42", AutoBrowseTree.playlistMediaId(42L))
        assertEquals(42L, AutoBrowseTree.playlistIdOf("playlist:42"))
        assertEquals(7L, AutoBrowseTree.playlistIdOf(AutoBrowseTree.playlistMediaId(7L)))
    }

    @Test
    fun `playlistIdOf gecersiz onek ve bicimlerde null doner`() {
        assertNull(AutoBrowseTree.playlistIdOf("root"))
        assertNull(AutoBrowseTree.playlistIdOf("favorites"))
        assertNull(AutoBrowseTree.playlistIdOf("video123"))
        assertNull(AutoBrowseTree.playlistIdOf("playlist:"))
        assertNull(AutoBrowseTree.playlistIdOf("playlist:abc"))
        assertNull(AutoBrowseTree.playlistIdOf("playlist:12x"))
        assertNull(AutoBrowseTree.playlistIdOf("Playlist:12"))
        assertNull(AutoBrowseTree.playlistIdOf(""))
    }

    @Test
    fun `categoryMediaItem browsable ve oynatilamaz olmalidir`() {
        val item = categoryMediaItem(AutoBrowseTree.FAVORITES_ID, "Beğenilenler")

        assertEquals(AutoBrowseTree.FAVORITES_ID, item.mediaId)
        assertEquals("Beğenilenler", item.mediaMetadata.title?.toString())
        assertTrue(item.mediaMetadata.isBrowsable == true)
        assertFalse(item.mediaMetadata.isPlayable == true)
    }

    @Test
    fun `categoryMediaItem playlist kimligini aynen tasir`() {
        val item = categoryMediaItem(AutoBrowseTree.playlistMediaId(9L), "Yolculuk")

        assertEquals("playlist:9", item.mediaId)
        assertEquals("Yolculuk", item.mediaMetadata.title?.toString())
        assertTrue(item.mediaMetadata.isBrowsable == true)
        assertFalse(item.mediaMetadata.isPlayable == true)
    }

    @Test
    fun `songToAutoMediaItem metadata eslemesi dogru olmalidir`() {
        val entity = SongEntity(
            videoId = "abc123XYZ_-",
            title = "Gece Sürüşü",
            artist = "Ysiken Band",
            durationSec = 213,
            thumbnail = "https://i.ytimg.com/vi/abc123XYZ_-/hqdefault.jpg",
        )

        val item = songToAutoMediaItem(entity)

        assertEquals("abc123XYZ_-", item.mediaId)
        assertEquals("Gece Sürüşü", item.mediaMetadata.title?.toString())
        assertEquals("Ysiken Band", item.mediaMetadata.artist?.toString())
        assertEquals(
            Uri.parse("https://i.ytimg.com/vi/abc123XYZ_-/hqdefault.jpg"),
            item.mediaMetadata.artworkUri,
        )
        assertTrue(item.mediaMetadata.isPlayable == true)
        assertFalse(item.mediaMetadata.isBrowsable == true)
    }

    @Test
    fun `songToAutoMediaItem bos thumbnailde artworkUri null olmalidir`() {
        val entity = SongEntity(
            videoId = "vid1",
            title = "Kapaksız",
            artist = "Sanatçı",
            durationSec = 60,
            thumbnail = "",
        )

        val item = songToAutoMediaItem(entity)

        assertEquals("vid1", item.mediaId)
        assertNull(item.mediaMetadata.artworkUri)
        assertTrue(item.mediaMetadata.isPlayable == true)
        assertFalse(item.mediaMetadata.isBrowsable == true)
    }
}
