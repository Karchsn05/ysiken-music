package com.ysiken.music.data.settings

import android.content.Context
import com.ysiken.music.data.sync.SyncResult
import com.ysiken.music.data.sync.SyncScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Faz 5b — kullanıcının kapsam seçimleri ve son eşitleme özeti
 * SettingsRepository üzerinden kalıcıdır (uygulama yeniden açılsa da hatırlanır).
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncPreferencesPersistenceTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun repository(): SettingsRepository = SettingsRepository(
        context = context,
        appScope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Test
    fun `default scope selects every section`() {
        val scope = repository().settings.value.syncScope

        assertTrue(scope.syncLikedSongs)
        assertTrue(scope.syncArtists)
        assertTrue(scope.syncPlaylists)
        assertTrue(scope.hasSelection)
    }

    @Test
    fun `scope choices are remembered by the next repository instance`() {
        repository().setSyncScope(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = true),
        )

        val reloaded = repository().settings.value

        assertTrue(reloaded.syncLikedSongs)
        assertFalse(reloaded.syncArtists)
        assertTrue(reloaded.syncPlaylists)
        assertEquals(
            SyncScope(syncLikedSongs = true, syncArtists = false, syncPlaylists = true),
            reloaded.syncScope,
        )
    }

    @Test
    fun `last sync summary is persisted`() {
        val repository = repository()
        val at = 1_790_000_000_000L
        repository.recordSyncResult(
            SyncResult(
                completedAtMillis = at,
                scope = SyncScope.ALL,
                likedSongsImported = 4,
                likedSongsPushed = 2,
                playlistSongsImported = 6,
                playlistsImported = 3,
                artistsImported = 1,
            ),
        )

        val reloaded = repository().settings.value
        assertEquals(at, reloaded.lastSyncAtMillis)
        assertEquals(12, reloaded.lastSyncSongCount)
        assertEquals(3, reloaded.lastSyncPlaylistCount)
        assertEquals(1, reloaded.lastSyncArtistCount)
        assertFalse(reloaded.lastSyncPartial)
    }

    @Test
    fun `skipped sync does not overwrite last summary`() {
        val repository = repository()
        repository.recordSyncResult(
            SyncResult(
                completedAtMillis = 100L,
                scope = SyncScope.ALL,
                likedSongsImported = 7,
            ),
        )

        repository.recordSyncResult(SyncResult.skipped("onay yok"))

        val reloaded = repository().settings.value
        assertEquals(100L, reloaded.lastSyncAtMillis)
        assertEquals(7, reloaded.lastSyncSongCount)
    }
}
