package com.ysiken.music.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV11 D — tam-cache kararı sözleşmesi ([isFullyCachedDecision]).
 *
 * "İndirilecek şarkı önbellekte varsa direkt önbellekten çekilsin" kararı,
 * CacheDataSource'un (downloadFromCache hattı) eksik baytları AĞDAN
 * tamamlamaması için TAM cache şartına bağlanır: content length metadata'sı
 * (exo_len — CacheDataSource akışı EOF'a kadar okuduğunda yazar) bilinmeli ve
 * cache'teki bayt sayısı onu geçmeli. Bilinmeyen uzunluk / kısmi cache →
 * normal ağ indirmesi (güvenli taraf; sahte "ağ yok" iddiası yok).
 */
class FullyCachedDecisionTest {

    @Test
    fun `1 tam cache - uzunluk biliniyor ve tüm baytlar cache'te`() {
        assertTrue(isFullyCachedDecision(contentLength = 4_200_000L, cachedBytes = 4_200_000L))
    }

    @Test
    fun `2 cache'te fazladan bayt da tam sayılır`() {
        assertTrue(isFullyCachedDecision(contentLength = 4_200_000L, cachedBytes = 4_299_999L))
    }

    @Test
    fun `3 kısmi cache tam SAYILMAZ - ağ indirmesine düşer`() {
        // Kullanıcı şarkının yarısını dinledi → yarısı cache'te; eksik baytlar
        // ağ isterdi → "ağ indirmesi başlamasın" sözü verilemez.
        assertFalse(isFullyCachedDecision(contentLength = 4_200_000L, cachedBytes = 1_500_000L))
    }

    @Test
    fun `4 içerik uzunluğu bilinmiyorsa tam SAYILMAZ - LENGTH_UNSET`() {
        // EOF'a kadar hiç okunmamış ( ContentMetadata.getContentLength → LENGTH_UNSET ):
        // uzunluk doğrulanamıyorsa tam-cache garantisi yok.
        assertFalse(isFullyCachedDecision(contentLength = -1L, cachedBytes = 9_999_999L))
    }

    @Test
    fun `5 uzunluk 0 veya negatifse tam SAYILMAZ`() {
        assertFalse(isFullyCachedDecision(contentLength = 0L, cachedBytes = 0L))
        assertFalse(isFullyCachedDecision(contentLength = 0L, cachedBytes = 100L))
    }

    @Test
    fun `6 hiç cache yoksa tam SAYILMAZ`() {
        assertFalse(isFullyCachedDecision(contentLength = 4_200_000L, cachedBytes = 0L))
    }
}
