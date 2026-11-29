package com.ysiken.music.core.player

import com.ysiken.music.ui.player.shouldFetchViewCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV11 D — oynatıcı yüzeyi izlenme sayısı sözleşmesi ([viewCountForSurface]
 * + [com.ysiken.music.ui.player.shouldFetchViewCount]; kullanıcı şikayeti:
 * "izlenme sayısı, cihazda kaydedilmiş kullanıcının dinlenme sayısı olarak
 * gözüküyor — çoğunlukla indirilmiş/önbellekteki şarkılarda").
 *
 * Kök-cause zinciri (2026-10-02 mimari notunun güncel kodda doğrulanışı):
 *  1) Song.playCount çift anlamlıydı — arama satırında YTM parse'ı, kütüphane/
 *     indirilen satırında yerel dinleme sayısı.
 *  2) play() bu değeri ytPlayCount'a "YTM sayacı" gibi yüklüyordu.
 *  3) refreshAll() kuyruk otomatik geçişinde entity.playCount fallback'i
 *     yapıyordu → yerel sayı "izlenme sayısı" gibi yüzeye düşüyordu.
 * Sözleşme: yerel sayı fonksiyona parametre olarak HİÇ girmez (yapısal garanti),
 * uzak sayı yalnız aynı şarkı + indirilmemiş durumda yüzeye geçer.
 */
class PlayCountSurfaceContractTest {

    @Test
    fun `play count is recorded only after meaningful playback threshold`() {
        val threshold = meaningfulPlaybackThresholdMs(180_000L)
        assertFalse(isMeaningfulPlayback(threshold - 1L, 180_000L))
        assertTrue(isMeaningfulPlayback(threshold, 180_000L))
    }

    @Test
    fun `short tracks require completing the track before counting`() {
        assertFalse(isMeaningfulPlayback(9_999L, 10_000L))
        assertTrue(isMeaningfulPlayback(10_000L, 10_000L))
    }

    @Test
    fun `radio attribution is retained for queued radio and follows active playback source`() {
        val radioIds = setOf("radio-track")
        assertEquals("radio", playbackSourceFor("radio-track", "user-track", "user", radioIds))
        assertEquals("radio", playbackSourceFor("radio-track", "radio-track", "radio", emptySet()))
        assertEquals("user", playbackSourceFor("radio-track", "radio-track", "user", emptySet()))
    }

    // --- viewCountForSurface: yüzeydeki izlenme sayısı kararı ---

    @Test
    fun `1 aynı şarkıda uzak YTM sayısı yüzeye geçer`() {
        assertEquals(
            1_234_567L,
            viewCountForSurface(
                ytmCount = 1_234_567L,
                ytmCountVideoId = "abcDefGhiJK",
                currentVideoId = "abcDefGhiJK",
                downloaded = false,
            ),
        )
    }

    @Test
    fun `2 kuyruk otomatik geçişinde önceki şarkının uzak sayısı yeni şarkıya sızmaz`() {
        // ytPlayCountVideoId önceki şarkıyı işaret ederken currentMediaItem yeni
        // şarkıya geçti — eski davranış entity.playCount fallback'iyle yerel sayı
        // basıyordu; sözleşme: 0 (gösterme).
        assertEquals(
            0L,
            viewCountForSurface(
                ytmCount = 5_000_000L,
                ytmCountVideoId = "previousVid1",
                currentVideoId = "currentVid2",
                downloaded = false,
            ),
        )
    }

    @Test
    fun `3 indirilmiş şarkıda uzak sayı bastırılır - yüzeye 0 gider`() {
        // Kullanıcı kararı: indirilmiş şarkının oynatıcı yüzeyinde izlenme
        // sayısı GÖSTERİLMEYECEK (dalga-3 UI adımı isDownloaded hattını kullanır).
        assertEquals(
            0L,
            viewCountForSurface(
                ytmCount = 999_999L,
                ytmCountVideoId = "abcDefGhiJK",
                currentVideoId = "abcDefGhiJK",
                downloaded = true,
            ),
        )
    }

    @Test
    fun `4 uzak sayı bilinmiyorsa yüzey sayısı 0 kalır - yerel sayı ASLA döndürülmez`() {
        // Kök-cause fix'inin yapısal garantisi: fonksiyon yerel playCount'u hiç
        // parametreyle almaz; "uzak sayı yoksa yerel sayı göster" fallback'i
        // artık imkânsız. Yerel sayı yalnız recordPlay zincirinde yaşar (DB).
        assertEquals(
            0L,
            viewCountForSurface(
                ytmCount = 0L,
                ytmCountVideoId = "abcDefGhiJK",
                currentVideoId = "abcDefGhiJK",
                downloaded = false,
            ),
        )
    }

    @Test
    fun `5 negatif uzak sayı normalize edilir`() {
        assertEquals(
            0L,
            viewCountForSurface(
                ytmCount = -5L,
                ytmCountVideoId = "abcDefGhiJK",
                currentVideoId = "abcDefGhiJK",
                downloaded = false,
            ),
        )
    }

    // --- shouldFetchViewCount: istek kararı (network tasarrufu + bastırma) ---

    @Test
    fun `6 indirilmiş şarkı için viewCount isteği açılmaz`() {
        assertFalse(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = false,
                inFlight = false,
                downloaded = true,
                cachedCount = null,
            ),
        )
    }

    @Test
    fun `7 cache'te geçerli sayı varsa ağ isteği açılmaz`() {
        // A hattının (SearchViewModel) paylaşımlı ViewCountCache'i: arama satırı
        // sayıyı cache'lediyse oynatıcı ağa hiç çıkmaz (cache-hit hattı).
        assertFalse(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = false,
                inFlight = false,
                downloaded = false,
                cachedCount = 42_000L,
            ),
        )
    }

    @Test
    fun `8 temiz bilinmeyen şarkı için istek açılır`() {
        assertTrue(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = false,
                inFlight = false,
                downloaded = false,
                cachedCount = null,
            ),
        )
    }

    @Test
    fun `9 cache'teki 0 değeri geçerli sayılmaz - istek yeniden denenir`() {
        // ViewCountCache sözleşmesi: yalnız count>0 cache'lenir; 0 = bilinmiyor.
        assertTrue(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = false,
                inFlight = false,
                downloaded = false,
                cachedCount = 0L,
            ),
        )
    }

    @Test
    fun `10 aynı istek ikinci kez açılmaz - fetched veya in-flight guard`() {
        assertTrue(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = true,
                inFlight = false,
                downloaded = false,
                cachedCount = null,
            ) == false,
        )
        assertTrue(
            shouldFetchViewCount(
                videoId = "abcDefGhiJK",
                alreadyFetched = false,
                inFlight = true,
                downloaded = false,
                cachedCount = null,
            ) == false,
        )
    }

    @Test
    fun `11 boş videoId için istek açılmaz`() {
        assertFalse(
            shouldFetchViewCount(
                videoId = "",
                alreadyFetched = false,
                inFlight = false,
                downloaded = false,
                cachedCount = null,
            ),
        )
    }
}
