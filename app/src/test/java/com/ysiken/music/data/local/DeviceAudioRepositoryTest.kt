package com.ysiken.music.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceAudioRepositoryTest {

    @Test
    fun `maps eligible device tracks and ignores non-music or invalid rows`() {
        val songs = mapDeviceAudioRows(
            listOf(
                DeviceAudioRow(11, "Track", "Artist", "Album", 183_000, "track.mp3", true, albumId = 99L, dateAddedSec = 1700000000L),
                DeviceAudioRow(12, null, "<unknown>", null, 90_500, "Fallback title.ogg", true),
                DeviceAudioRow(13, "Podcast", "Host", null, 10_000, "podcast.mp3", false),
                DeviceAudioRow(14, "Empty", "Artist", null, 0, "empty.mp3", true),
                DeviceAudioRow(15, null, "Artist", null, 20_000, "   ", true),
                DeviceAudioRow(16, "Short Jingle", "Artist", null, 14_999, "jingle.mp3", true), // < 15s elenmeli
            ),
            uriForId = { "content://media/audio/$it" },
        )

        assertEquals(2, songs.size)
        assertEquals("device-audio:11", songs[0].videoId)
        assertEquals("Track", songs[0].title)
        assertEquals("Artist", songs[0].artist)
        assertEquals("Album", songs[0].albumName)
        assertEquals(183L, songs[0].durationSec)
        assertEquals("content://media/external/audio/albumart/99", songs[0].thumbnail)
        assertEquals("content://media/audio/11", songs[0].localAudioUri)
        assertEquals(1700000000L, songs[0].dateAddedSec)
        assertEquals("Fallback title", songs[1].title)
        assertEquals("", songs[1].artist)
        assertEquals("", songs[1].thumbnail)
    }

    @Test
    fun `device media ids round trip without confusing normal catalog ids`() {
        assertEquals(421L, DeviceAudioMediaId.decode(DeviceAudioMediaId.encode(421L)))
        assertNull(DeviceAudioMediaId.decode("youtube-video-id"))
        assertNull(DeviceAudioMediaId.decode("device-audio:not-a-number"))
    }
}
