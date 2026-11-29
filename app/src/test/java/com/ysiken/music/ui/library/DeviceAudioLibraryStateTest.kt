package com.ysiken.music.ui.library

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceAudioLibraryStateTest {

    @Test
    fun `permission states remain distinct from empty library`() {
        assertEquals(
            DeviceAudioLibraryState.PermissionRequired,
            deviceAudioStateFor(false, false, emptyList()),
        )
        assertEquals(
            DeviceAudioLibraryState.PermissionDenied,
            deviceAudioStateFor(false, true, emptyList()),
        )
        assertEquals(
            DeviceAudioLibraryState.Empty,
            deviceAudioStateFor(true, false, emptyList()),
        )
        assertEquals(
            DeviceAudioLibraryState.Loading,
            deviceAudioStateFor(true, false, emptyList(), loading = true),
        )
        assertEquals(
            DeviceAudioLibraryState.Error,
            deviceAudioStateFor(true, false, emptyList(), queryFailed = true),
        )
    }

    @Test
    fun `tracks produce ready state`() {
        val tracks = listOf(Song(videoId = "device-audio:1", title = "Local", artist = "Artist"))

        assertEquals(
            DeviceAudioLibraryState.Ready(tracks),
            deviceAudioStateFor(true, false, tracks),
        )
    }
}
