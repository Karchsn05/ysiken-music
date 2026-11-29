package com.ysiken.music.data.search

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M1-CHALLENGE-CORE — Alan 4 (arama) adversarial sinir testleri.
 *
 * Mevcut [SearchRankerTest] mutlu-yolu kapsar; bu dosya puanlama/eleme
 * motorunun SINIR kararlarını kırmaya çalışır:
 *  - Damerau-Levenshtein mesafe sınırı: 6 karakterde 1, 7 karakterde 2 izin;
 *    sınırın bir ötesi (6 kr/2 edit, 7 kr/3 edit) SIFIR eşleşmeyle elenmeli.
 *  - Transpozisyonun (Damerau) düz Levenshtein'den farkı gerçek üretim kodunda.
 *  - Kompakt subsequence ("ylnzlk" → "yalnizlik") hem eşleşen hem SIRA BOZUK
 *    varyantla (negatif) doğrulanır.
 *  - Yinelenen videoId'de İLK kaydın kazandığı (distinctBy first-wins) ve
 *    boş başlık/sanatçı girdisinin elendiği.
 *  - 10.000 karakterlik sorgu / 2.000 karakterlik başlık: deterministik, hızlı.
 *
 * rankFallback doğrudan kullanılır (native lib JVM'de yüklenmez; rank()
 * zaten bu yola düşer) — gerçek üretim mantığı, mock yok.
 */
class M1ChallengeSearchRankerAdversarialTest {

    private fun song(
        id: String,
        title: String,
        artist: String,
        durationSec: Long = 210,
        albumId: String? = null,
        albumName: String? = null,
        artistBrowseId: String? = null,
        kind: String = "",
        playCount: Long = 0,
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        durationSec = durationSec,
        albumId = albumId,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
        kind = kind,
        playCount = playCount,
    )

    // =========================================================================
    // 1. Edit-distance sınır matrisi (len>=7 → 2 izin, aksi halde 1)
    // =========================================================================

    @Test
    fun `7 karakterlik token 2 editlik yazim hatasini tolere eder`() {
        val candidate = song("v1", "qrstuvw", "zzz")
        val ranked = SearchRanker.rankFallback("qrstuxy", listOf(candidate))
        assertEquals("distance=2, len=7 → eşleşmeli", listOf("v1"), ranked.map { it.videoId })
    }

    @Test
    fun `7 karakterlik token 3 editlik hata elenir - sifir eslesme bos liste`() {
        val candidate = song("v1", "qrstuvw", "zzz")
        val ranked = SearchRanker.rankFallback("qrstxyz", listOf(candidate))
        assertTrue("distance=3, len=7 → sıfır eşleşme filtresi boş liste döndürmeli", ranked.isEmpty())
    }

    @Test
    fun `6 karakterlik token 2 editlik hata elenir - kisa token daha katidir`() {
        val candidate = song("v1", "abcdeu", "zzz")
        // "abcxyu" ↔ "abcdeu": tam 2 ikame (x→d, y→e). len=6 → maxDistance=1.
        val ranked = SearchRanker.rankFallback("abcxyu", listOf(candidate))
        assertTrue("distance=2, len=6 → fuzzy sınırı aşar, elenmeli", ranked.isEmpty())
    }

    @Test
    fun `6 karakterlik token 1 editlik hata tolere edilir`() {
        val candidate = song("v1", "abcdeu", "zzz")
        // "abcdex" ↔ "abcdeu": 1 ikame. len=6 → maxDistance=1 → eşleşir.
        val ranked = SearchRanker.rankFallback("abcdex", listOf(candidate))
        assertEquals(listOf("v1"), ranked.map { it.videoId })
    }

    // =========================================================================
    // 2. Damerau transpozisyonu ve kompakt subsequence
    // =========================================================================

    @Test
    fun `transpozisyon 1 edit sayilir - damerau levenshtein gercekten kullanilir`() {
        // "tarkna" ↔ "tarkan": a/n yer değişimi. Damerau=1, düz Levenshtein=2.
        // Düz Levenshtein kullanan bir impl bu testi ELEMEZ; bizimki tolere etmeli.
        val candidate = song("v1", "tarkan", "zzz")
        val ranked = SearchRanker.rankFallback("tarkna", listOf(candidate))
        assertEquals(listOf("v1"), ranked.map { it.videoId })
    }

    @Test
    fun `kompakt subsequence yazim hatasini yakalar - ylnzlk yalnizliga ulasir`() {
        val candidate = song("v1", "Yalnızlık", "zzz")
        val ranked = SearchRanker.rankFallback("ylnzlk", listOf(candidate))
        assertEquals(listOf("v1"), ranked.map { it.videoId })
    }

    @Test
    fun `kompakt subsequence siraya duyarlidir - ters harf dizilimi elenir`() {
        // "ylkznk": harfler aynı ama z, k'den ÖNCE → subsequence başarısız.
        val candidate = song("v1", "Yalnızlık", "zzz")
        val ranked = SearchRanker.rankFallback("ylkznk", listOf(candidate))
        assertTrue("sıra bozuk subsequence eşleşmemeli", ranked.isEmpty())
    }

    // =========================================================================
    // 3. Yinelenen videoId (first-wins) + boş başlık/sanatçı
    // =========================================================================

    @Test
    fun `yinelenen videoId listedeki ilk kaydi korur ve bos alanli sarki elenir`() {
        val canonical = song("v1", "Kuzu Kuzu", "Tarkan", durationSec = 234)
        val duplicate = song("v1", "Kuzu Kuzu Cover", "Başka Sanatçı", durationSec = 234)
        val unrelated = song("v2", "Yalnızlık Paylaşılmaz", "Duman", durationSec = 250)
        val blankFields = song("v3", "", "", durationSec = 210)

        // Duplicate listede ÖNDE: distinctBy first-wins → hayatta kalan COVER
        // kopyasıdır, sonraki orijinal ONA yol vermez (belgelenmiş first-wins).
        val ranked = SearchRanker.rankFallback(
            "Kuzu Kuzu",
            listOf(duplicate, canonical, unrelated, blankFields),
        )

        assertEquals(1, ranked.size)
        assertEquals("v1", ranked.first().videoId)
        assertEquals("Kuzu Kuzu Cover", ranked.first().title)
        assertEquals("Başka Sanatçı", ranked.first().artist)
    }

    // =========================================================================
    // 4. Aşırı uzun girdi — deterministik ve patlamasız
    // =========================================================================

    @Test
    fun `10 bin karakterlik sorgu ve 2 bin karakterlik baslik deterministik calisir`() {
        val giantQuery = "q".repeat(10_000)
        val longTitle = "başlık ".repeat(280).trim() // ~1.7k karakter
        val longSong = song("long1", longTitle, "Uzun Sanatçı", durationSec = 210)

        // Eşleşme yok → sıfır eşleşme filtresi boş liste (hızlı red, n>64 guard).
        val noMatch = SearchRanker.rankFallback(giantQuery, listOf(longSong))
        assertTrue(noMatch.isEmpty())

        // Tam eşleşme: dev sorgu == dev başlık normalize sonrası birebir.
        val matched = SearchRanker.rankFallback(longTitle, listOf(longSong))
        assertEquals(listOf("long1"), matched.map { it.videoId })
    }

    @Test
    fun `tek karakterli ve iki karakterli tokenlar fuzzyye girmez ve guvenli elenir`() {
        // Tek harf "x": token filtresi (len>1) sonrası eşleşme yolu kalmaz;
        // başlıkta "x" geçmediği için sıfır eşleşme → boş liste; krash yok.
        val candidate = song("v1", "Tarkan", "Duman")
        assertTrue(SearchRanker.rankFallback("x", listOf(candidate)).isEmpty())

        // İki karakterli token "tz": kısa-token yasağı — fuzzy yola GİREMEZ.
        // Başlık "tarkan" "tz" İÇERMEDİĞİ için elenir (kısa token >2 filtresi).
        assertTrue(SearchRanker.rankFallback("tz", listOf(candidate)).isEmpty())

        // Aynı kısa token başlıkta GEÇİYORSA sonuç döner (tam contains yolu açık).
        val containsShort = song("v2", "tz beat", "Duman")
        assertEquals(listOf("v2"), SearchRanker.rankFallback("tz", listOf(containsShort)).map { it.videoId })
    }
}
