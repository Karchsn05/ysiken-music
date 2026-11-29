package com.ysiken.music.data.repository

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
class FeedbackRepositoryTest {

    private lateinit var repository: FeedbackRepository

    @Before
    fun setup() {
        repository = FeedbackRepository.forTesting()
    }

    @Test
    fun `kara liste - şarkı ekleme ve kontrol`() {
        assertFalse(repository.isSongBlacklisted("v123"))
        repository.blacklistSong("v123")
        assertTrue(repository.isSongBlacklisted("v123"))
        assertTrue(repository.isBlacklisted("v123", "Some Artist"))

        repository.unblacklistSong("v123")
        assertFalse(repository.isSongBlacklisted("v123"))
    }

    @Test
    fun `kara liste - sanatçı ekleme ve kontrol`() {
        assertFalse(repository.isArtistBlacklisted("Tarkan"))
        repository.blacklistArtist("Tarkan")
        assertTrue(repository.isArtistBlacklisted("Tarkan"))
        assertTrue(repository.isBlacklisted("other_song", "Tarkan"))

        repository.unblacklistArtist("Tarkan")
        assertFalse(repository.isArtistBlacklisted("Tarkan"))
    }

    @Test
    fun `atlama cezası - 20s altı atlamalar yüksek orana ulaşınca ceza keser`() {
        assertFalse(repository.isHighSkipRatio("songA", "ArtistA"))

        // 1 atlama, 1 çalma -> %50 (< %60) ve şarkı atlama < 2
        repository.recordSkip("songA", "ArtistA")
        repository.recordPlay("songA", "ArtistA")
        assertFalse(repository.isHighSkipRatio("songA", "ArtistA"))

        // 2 atlama, 1 çalma -> 2/3 = %66.7 (>= %60) ve atlama >= 2 -> CEZA!
        repository.recordSkip("songA", "ArtistA")
        assertTrue(repository.isHighSkipRatio("songA", "ArtistA"))
    }

    @Test
    fun `persisted feedback keys safely round trip delimiters`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("feedback-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val firstRepository = FeedbackRepository.forTesting(prefs)
        firstRepository.recordSkip("song;=id", "artist;=name")
        firstRepository.recordSkip("song;=id", "artist;=name")

        val reloadedRepository = FeedbackRepository.forTesting(prefs)
        assertTrue(reloadedRepository.isHighSkipRatio("song;=id", "artist;=name"))
    }

    @Test
    fun `legacy feedback counts remain readable and malformed entries are ignored`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("feedback-legacy-test", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("song_skips", "legacy-song=2;broken")
            .putString("song_plays", "v2:%%%not-base64=5")
            .commit()

        val reloadedRepository = FeedbackRepository.forTesting(prefs)
        assertTrue(reloadedRepository.isHighSkipRatio("legacy-song", ""))
    }

    // --- reviewer_1 Minor 5: erken baslangic penceresi sozlesme testleri ---

    private fun awaitDeadline(deadlineAt: Long, condition: () -> Boolean): Boolean {
        while (System.currentTimeMillis() < deadlineAt) {
            if (condition()) return true
            Thread.sleep(20L)
        }
        return condition()
    }

    @Test
    fun `erken pencere - yukleme tamamlanmadan unblacklist edilen sarki geri gelmez`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("feedback-early-window-song", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putStringSet("blacklisted_video_ids", setOf("staleSong", "keptSong"))
            .commit()

        val gate = AtomicBoolean(false)
        val asyncRepository = FeedbackRepository(
            prefs = prefs,
            syncPersistence = false,
            asyncPrefsProvider = {
                while (!gate.get()) {
                    Thread.sleep(10L)
                }
                prefs
            },
        )

        try {
            // Erken pencere: init'in yukleme coroutine'i provider icinde kapıyı bekliyor.
            assertFalse(asyncRepository.isSongBlacklisted("staleSong"))
            asyncRepository.unblacklistSong("staleSong")
            assertFalse(asyncRepository.blacklistedSongIdsFlow.value.contains("staleSong"))

            // blacklistSong akışı anında güncellemeli (senkron snapshot yayını).
            asyncRepository.blacklistSong("freshSong")
            assertTrue(asyncRepository.blacklistedSongIdsFlow.value.contains("freshSong"))

            // Yuklemeyi serbest bırak; keptSong'in görünmesi yüklemenin bittiğini kanıtlar.
            gate.set(true)
            assertTrue(
                awaitDeadline(System.currentTimeMillis() + 10_000L) {
                    asyncRepository.blacklistedSongIdsFlow.value.contains("keptSong")
                },
            )
            // Diskteki eski kayıt (staleSong) pending-removal semantiğiyle geri GELMEDİ.
            assertTrue(asyncRepository.isSongBlacklisted("keptSong"))
            assertFalse(asyncRepository.isSongBlacklisted("staleSong"))
            assertFalse(asyncRepository.blacklistedSongIdsFlow.value.contains("staleSong"))
            assertTrue(asyncRepository.isSongBlacklisted("freshSong"))

            // Yükleme sonrası persist kuyruğu diski yeni snapshot'a eşitlemeli.
            assertTrue(
                awaitDeadline(System.currentTimeMillis() + 10_000L) {
                    setOf("keptSong", "freshSong") ==
                        prefs.getStringSet("blacklisted_video_ids", null).orEmpty().toSet()
                },
            )
            assertEquals(
                setOf("keptSong", "freshSong"),
                prefs.getStringSet("blacklisted_video_ids", null).orEmpty().toSet(),
            )
        } finally {
            // Erken bir assert patlamasında bile takılı kalan yükleme coroutine'ini serbest bırak.
            gate.set(true)
        }
    }

    @Test
    fun `erken pencere - yukleme tamamlanmadan unblacklist edilen sanatci geri gelmez`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("feedback-early-window-artist", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putStringSet("blacklisted_artists", setOf("StaleArtist", "KeptArtist"))
            .commit()

        val gate = AtomicBoolean(false)
        val asyncRepository = FeedbackRepository(
            prefs = prefs,
            syncPersistence = false,
            asyncPrefsProvider = {
                while (!gate.get()) {
                    Thread.sleep(10L)
                }
                prefs
            },
        )

        try {
            assertFalse(asyncRepository.isArtistBlacklisted("StaleArtist"))
            asyncRepository.unblacklistArtist("StaleArtist")
            assertFalse(asyncRepository.blacklistedArtistsFlow.value.contains("StaleArtist"))

            asyncRepository.blacklistArtist("FreshArtist")
            assertTrue(asyncRepository.blacklistedArtistsFlow.value.contains("FreshArtist"))

            gate.set(true)
            assertTrue(
                awaitDeadline(System.currentTimeMillis() + 10_000L) {
                    asyncRepository.blacklistedArtistsFlow.value.contains("KeptArtist")
                },
            )
            assertTrue(asyncRepository.isArtistBlacklisted("KeptArtist"))
            assertFalse(asyncRepository.isArtistBlacklisted("StaleArtist"))
            assertFalse(asyncRepository.blacklistedArtistsFlow.value.contains("StaleArtist"))
            assertTrue(asyncRepository.isArtistBlacklisted("FreshArtist"))

            assertTrue(
                awaitDeadline(System.currentTimeMillis() + 10_000L) {
                    setOf("KeptArtist", "FreshArtist") ==
                        prefs.getStringSet("blacklisted_artists", null).orEmpty().toSet()
                },
            )
            assertEquals(
                setOf("KeptArtist", "FreshArtist"),
                prefs.getStringSet("blacklisted_artists", null).orEmpty().toSet(),
            )
        } finally {
            gate.set(true)
        }
    }

    @Test
    fun `blacklistSong ve blacklistArtist sonrasi akis degeri aninda guncellenir`() {
        repository.blacklistSong("v777")
        assertEquals(setOf("v777"), repository.blacklistedSongIdsFlow.value)
        repository.blacklistArtist("Tarkan")
        assertEquals(setOf("Tarkan"), repository.blacklistedArtistsFlow.value)
    }
}
