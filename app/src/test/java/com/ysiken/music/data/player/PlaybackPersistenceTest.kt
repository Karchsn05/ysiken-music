package com.ysiken.music.data.player

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun `clear wipes saved queue index and position synchronously so load returns null`() {
        val snapshot = PlaybackPersistence.PersistedPlayback(
            tracks = listOf(
                PlaybackPersistence.PersistedTrack(
                    videoId = "track-1",
                    title = "Song 1",
                    artist = "Artist 1",
                    durationSec = 210L,
                    thumbnail = "https://example.com/thumb.jpg",
                ),
            ),
            index = 0,
            positionMs = 45_000L,
            savedAt = 999L,
        )
        persistence.save(snapshot)
        persistence.savePosition(index = 0, positionMs = 60_000L)
        assertNotNull(persistence.load())

        persistence.clear()

        assertNull(persistence.load())
        assertNull(PlaybackPersistence(context).load())
        val prefs = context.getSharedPreferences("ysiken_playback", Context.MODE_PRIVATE)
        assertFalse(prefs.contains("queue_snapshot"))
        assertFalse(prefs.contains("queue_index"))
        assertFalse(prefs.contains("queue_position"))
    }

    @Test
    fun `clear avoids synchronous commit while guaranteeing immediate null load and false hasPersistedSession`() {
        val delegatePrefs = context.getSharedPreferences("ysiken_playback", Context.MODE_PRIVATE)
        var commitCalls = 0
        var applyCalls = 0
        // Simulate deferred disk/map flush on remove() to verify in-memory cleared state
        // still guarantees immediate load() == null and hasPersistedSession() == false.
        var deferApplyRemoval = false

        val spyPrefs = object : SharedPreferences by delegatePrefs {
            override fun edit(): SharedPreferences.Editor {
                val delegateEditor = delegatePrefs.edit()
                return object : SharedPreferences.Editor by delegateEditor {
                    override fun remove(key: String?): SharedPreferences.Editor {
                        if (!deferApplyRemoval) {
                            delegateEditor.remove(key)
                        }
                        return this
                    }

                    override fun commit(): Boolean {
                        commitCalls++
                        return delegateEditor.commit()
                    }

                    override fun apply() {
                        applyCalls++
                        delegateEditor.apply()
                    }
                }
            }
        }
        val spyContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = spyPrefs
        }

        val spyPersistence = PlaybackPersistence(spyContext)
        val snapshot = PlaybackPersistence.PersistedPlayback(
            tracks = listOf(
                PlaybackPersistence.PersistedTrack(
                    videoId = "track-nonblocking",
                    title = "Non-blocking Song",
                    artist = "Artist",
                    durationSec = 180L,
                    thumbnail = "",
                ),
            ),
            index = 0,
            positionMs = 12_000L,
            savedAt = 1_000L,
        )

        spyPersistence.save(snapshot)
        assertTrue(spyPersistence.hasPersistedSession())
        assertNotNull(spyPersistence.load())

        val commitsBeforeClear = commitCalls
        val appliesBeforeClear = applyCalls
        deferApplyRemoval = true
        spyPersistence.clear()

        assertEquals("clear() must NOT call synchronous SharedPreferences.Editor.commit()", commitsBeforeClear, commitCalls)
        assertTrue("clear() must persist via apply()", applyCalls > appliesBeforeClear)
        assertFalse(spyPersistence.hasPersistedSession())
        assertNull(spyPersistence.load())

        // Saving a fresh session resets the in-memory cleared flag cleanly.
        deferApplyRemoval = false
        spyPersistence.save(snapshot.copy(positionMs = 25_000L))
        assertTrue(spyPersistence.hasPersistedSession())
        assertEquals(25_000L, spyPersistence.load()?.positionMs)
    }
}
