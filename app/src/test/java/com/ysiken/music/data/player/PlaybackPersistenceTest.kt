package com.ysiken.music.data.player

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PlaybackPersistenceTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var persistence: PlaybackPersistence

    @Before
    fun setup() {
        context.getSharedPreferences("ysiken_playback", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        persistence = PlaybackPersistence(context)
    }

    @Test
    fun `radio source survives queue persistence and position updates`() {
        val snapshot = PlaybackPersistence.PersistedPlayback(
            tracks = listOf(
                PlaybackPersistence.PersistedTrack(
                    videoId = "radio-track",
                    title = "Radio",
                    artist = "Artist",
                    durationSec = 180L,
                    thumbnail = "",
                    source = "radio",
                ),
            ),
            index = 0,
            positionMs = 1_000L,
            savedAt = 10L,
        )
        persistence.save(snapshot)
        persistence.savePosition(index = 0, positionMs = 2_000L)

        val loaded = persistence.load()
        assertNotNull(loaded)
        assertEquals("radio", loaded!!.tracks.single().source)
        assertEquals(2_000L, loaded.positionMs)
    }
}
