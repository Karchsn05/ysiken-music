package com.ysiken.music.core.player

import androidx.media3.common.Player
import com.ysiken.music.data.player.PlaybackPersistence
import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * RR-AUDIO-FIX1 (release-readiness) — saf ses kontratları:
 *  1. P1-a: offline kuyruk filtresi olay bilgisi ([offlineQueueFilteredInfoOf])
 *     — filtre kuyruğu küçülttüğünde elenen/toplam/kalan sayıları üretir.
 *  2. P1-b: TAM kuyruk persist ([computePersistWindow] + [restoredStartIndex])
 *     ve 1000 parçalık JSON snapshot/restore roundtrip — eski
 *     MAX_PERSISTED_ITEMS=200 (±100 pencere) davranışının kaldırıldığının
 *     kanıtı; PlaybackService.persistSnapshot / onPlaybackResumption aynı
 *     yardımcıları kullanır.
 *  3. P3: http403RetryCount yeni oynatma oturumunda sıfırlanır
 *     ([apply403RetryCounterTransition]).
 */
class ReleaseAudioContractsTest {

    // --- P1-a: offline kuyruk filtresi olay bilgisi ---

    @Test
    fun `offline filtre parca elediginde elenen ve toplam sayiyi bildirir`() {
        val songs = listOf(
            Song(videoId = "p0", title = "Song 0", artist = "A"),
            Song(videoId = "u1", title = "Song 1", artist = "A"),
            Song(videoId = "p2", title = "Song 2", artist = "A"),
            Song(videoId = "u3", title = "Song 3", artist = "A"),
        )
        val playable = setOf("p0", "p2")
        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 0,
            isPlayableOffline = { it in playable },
        )

        val info = offlineQueueFilteredInfoOf(filtered)
        assertTrue(info != null)
        assertEquals(2, info?.removedCount)
        assertEquals(4, info?.totalOriginalCount)
        assertEquals(2, info?.playableCount)
    }

    @Test
    fun `offline filtre hic eleme yapmadiginda olay yok`() {
        val songs = listOf(
            Song(videoId = "p0", title = "Song 0", artist = "A"),
            Song(videoId = "p1", title = "Song 1", artist = "A"),
        )
        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 1,
            isPlayableOffline = { true },
        )
        assertNull(offlineQueueFilteredInfoOf(filtered))
    }

    // --- P1-b: TAM kuyruk persist penceresi ---

    @Test
    fun `persist penceresi 1000 parcalik kuyrugun tamamini kapsar`() {
        val plan = computePersistWindow(itemCount = 1000, currentIndex = 750)
        assertEquals(0, plan.from)
        assertEquals(1000, plan.to)
        // Göreli index = mutlak current index: restore aynı şarkıya döner.
        assertEquals(750, plan.relativeIndex)
    }

    @Test
    fun `persist penceresi sinir disi current indexde clamp yapar`() {
        assertEquals(0, computePersistWindow(1000, -1).relativeIndex)
        assertEquals(999, computePersistWindow(1000, Int.MAX_VALUE).relativeIndex)
        val empty = computePersistWindow(0, 0)
        assertEquals(0, empty.from)
        assertEquals(0, empty.to)
        assertEquals(0, empty.relativeIndex)
    }

    @Test
    fun `restore index clamp guvenli - bos listede sifir`() {
        assertEquals(750, restoredStartIndex(750, 1000))
        assertEquals(999, restoredStartIndex(1200, 1000))
        assertEquals(0, restoredStartIndex(-3, 1000))
        assertEquals(0, restoredStartIndex(5, 0))
    }

    @Test
    fun `1000 parcalik snapshot JSON roundtrip tam kuyrugu ve baslangic indexini korur`() {
        val json = Json { ignoreUnknownKeys = true }
        val tracks = (0 until 1000).map {
            PlaybackPersistence.PersistedTrack(
                videoId = "vid_$it",
                title = "Title $it",
                artist = "Artist $it",
                durationSec = (it % 300 + 30).toLong(),
                thumbnail = "https://example.example/thumb_$it.jpg",
                source = if (it % 7 == 0) "radio" else "user",
            )
        }
        val window = computePersistWindow(tracks.size, 750)
        val snapshot = PlaybackPersistence.PersistedPlayback(
            tracks = tracks,
            index = window.relativeIndex,
            positionMs = 42_000L,
            savedAt = 1_700_000_000_000L,
        )

        val encoded = json.encodeToString(PlaybackPersistence.PersistedPlayback.serializer(), snapshot)
        val decoded = json.decodeFromString(PlaybackPersistence.PersistedPlayback.serializer(), encoded)

        // TAM kuyruk: 1000/1000 parça hayatta kalır (eski pencere ≤200 idi).
        assertEquals(1000, decoded.tracks.size)
        assertEquals(tracks, decoded.tracks)
        // Başlangıç index'i kayıp yok: restore aynı şarkıya döner.
        assertEquals(750, decoded.index)
        assertEquals("vid_750", decoded.tracks[decoded.index].videoId)
        assertEquals(42_000L, decoded.positionMs)
    }

    // --- P3: http403RetryCount oturum sıfırlama ---

    @Test
    fun `403 retry sayaci yeni oynatma oturumunda sifirlanir`() {
        val counters = ConcurrentHashMap<String, Int>()
        counters["failed_a"] = 2
        counters["failed_b"] = 1
        counters["current"] = 0

        apply403RetryCounterTransition(
            counters,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            "yeni_oturum_ilk_parca",
        )

        assertTrue(counters.isEmpty())
    }

    @Test
    fun `auto veya seek gecisinde yalniz girilen parcanin sayaci temizlenir`() {
        val counters = ConcurrentHashMap<String, Int>()
        counters["failed_a"] = 2
        counters["failed_b"] = 1

        apply403RetryCounterTransition(counters, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, "failed_b")
        assertFalse(counters.containsKey("failed_b"))
        assertEquals(2, counters["failed_a"])

        apply403RetryCounterTransition(counters, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, "failed_a")
        assertTrue(counters.isEmpty())
    }
}
