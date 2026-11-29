package com.ysiken.music.data.repository

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M1-CHALLENGE-CORE — Alan 1 (Keşfet döngüsü) + Alan 6 (seri kaydırma çökmesi)
 * adversarial testleri: [ShelfAssembler] saf yüzeyi.
 *
 * Kırma hedefleri:
 *  - radyo girdisinde LİTERAL yinelenen videoId → raf anahtarları TEKİL kalmalı
 *    (LazyColumn duplicate-key çökmesi F18 regresyonu),
 *  - çapa şarkısı radyodaki aynı videoId'li adayla çakışırsa çakışan TUŞ YOK,
 *  - interleaveByArtist: boş sanatçı (videoId'ye düşer), tek sanatçılı kova
 *    (sonsuz döngü riski), dönüşümlü doğruluk,
 *  - hasUsableCover: device-audio / boş videoId sınırı,
 *  - süre eşiği sınırları: 0 (bilinmeyen) geçer, 29 elenir, 30/900 kalır, 901 elenir.
 */
class M1ChallengeShelfAssemblerAdversarialTest {

    private fun song(
        id: String,
        artist: String,
        durationSec: Long = 200,
        title: String = "T-$id",
        thumbnail: String = "",
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = thumbnail,
    )

    private fun slot(vararg ids: String) = SeedSlot("q", "Hızlı", ids.toList())

    // =========================================================================
    // 1. Radyo girdisinde literal yinelenen videoId → raf anahtarları tekil
    // =========================================================================

    @Test
    fun `radyo girdisindeki literal yinelenen videoId raf anahtarlarini bozmaz`() {
        val first = song("d1", "X", title = "Orijinal Kayıt")
        val duplicate = song("d1", "X2", title = "Kopya Kayıt")
        val radio = listOf(
            first,
            song("d2", "Y"),
            duplicate, // AYNI videoId, FARKLI alanlar — distinctBy zinciri zorlanır
            song("d3", "Z"),
            song("d4", "W"),
            song("d5", "V"),
        )

        val shelf = ShelfAssembler.assemble(
            slot = slot("d1", "d2", "d3", "d4", "d5"),
            radio = radio,
            seen = mutableSetOf(),
            artistCount = mutableMapOf(),
        )

        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertEquals("raf anahtarları (videoId) tekil olmalı", ids.size, ids.toSet().size)
        assertTrue("d1 yalnız bir kez görünmeli", ids.count { it == "d1" } == 1)
        // distinctBy first-wins: kalan d1 İLK geçen kayıttır.
        assertEquals("Orijinal Kayıt", shelf.songs.first { it.videoId == "d1" }.title)
        assertEquals(5, ids.size)
    }

    @Test
    fun `capa sarkisi radyodaki ayni videoIdli adayla cakisirsa tuş cakismasi olusmaz`() {
        // Çapa: kütüphaneden gelen d1 — ALANLARI radyodaki d1'den farklı.
        val anchor = song("r1", "AnchorArtist", title = "Kütüphane Sürümü")
        val radio = (1..6).map { song("r$it", "Radio$it") } // r1 radyoda da VAR

        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("q", "Hızlı", radio.map { it.videoId }, anchorVideoIds = listOf("r1")),
            radio = radio,
            seen = mutableSetOf(),
            artistCount = mutableMapOf(),
            allowAnchorCount = 1,
            anchors = listOf(anchor),
        )

        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertEquals("çakışan tuş YOK: r1 bir kez", 1, ids.count { it == "r1" })
        assertEquals(ids.size, ids.toSet().size)
        // 1. pozisyonda ÇAPA sürümü durur (radyo sürümü değil).
        assertEquals("r1", shelf.songs[0].videoId)
        assertEquals("AnchorArtist", shelf.songs[0].artist)
        assertEquals("Kütüphane Sürümü", shelf.songs[0].title)
    }

    // =========================================================================
    // 2. interleaveByArtist — boş sanatçı, tek kova, dönüşümlü doğruluk
    // =========================================================================

    @Test
    fun `interleaveByArtist bos sanatcida videoId anahtariyla duz sira korur`() {
        val songs = (1..5).map { song("b$it", "", title = "B$it") }
        val out = ShelfAssembler.interleaveByArtist(songs)
        assertEquals((1..5).map { "b$it" }, out.map { it.videoId })
    }

    @Test
    fun `interleaveByArtist tek sanatcili kova sonsuz donguye girmez ve sirayi korur`() {
        val songs = (1..4).map { song("x$it", "X") }
        val out = ShelfAssembler.interleaveByArtist(songs)
        // Tek kova: fallback (keys.first()) devrede — terminasyon + orijinal sıra.
        assertEquals((1..4).map { "x$it" }, out.map { it.videoId })
    }

    @Test
    fun `interleaveByArtist ayni sanatci ardismadan engeller ve tukene kadar dondurur`() {
        val songs = listOf(
            song("a1", "A"), song("a2", "A"), song("b1", "B"),
            song("a3", "A"), song("b2", "B"),
        )
        val out = ShelfAssembler.interleaveByArtist(songs)
        // Kova round-robin: A,B,A,B,A — hiçbir ardışık çift aynı sanatçı değil.
        assertEquals(listOf("a1", "b1", "a2", "b2", "a3"), out.map { it.videoId })
        val artists = out.map { it.artist }
        assertTrue(
            "ardışık aynı sanatçı olmamalı: $artists",
            artists.zipWithNext().none { (p, n) -> p == n },
        )
    }

    // =========================================================================
    // 3. hasUsableCover — device-audio ve boş videoId sınırları
    // =========================================================================

    @Test
    fun `hasUsableCover device-audio ve bos videoId hedefini eler`() {
        // Boş kapak + normal id → kapak URL'i sentezlenebilir: kullanılabilir.
        assertTrue(ShelfAssembler.hasUsableCover(song("v1", "A", thumbnail = "")))
        // Boş kapak + device-audio → öneri rafına GİRMEMELİ (kütüphane dışı kaynak).
        assertFalse(ShelfAssembler.hasUsableCover(song("device-audio:42", "A", thumbnail = "")))
        // Boş kapak + BOŞ videoId → sentezlenecek kapak yok: elenir.
        assertFalse(ShelfAssembler.hasUsableCover(song("", "A", thumbnail = "")))
        // Dolu kapak her koşulda kullanılabilir.
        assertTrue(ShelfAssembler.hasUsableCover(song("", "A", thumbnail = "https://x/y.jpg")))
    }

    // =========================================================================
    // 4. Süre eşiği sınırları (0 = bilinmien → geçer; 29/901 → elenir)
    // =========================================================================

    @Test
    fun `sure esigi sinirlarinda 0 gecer 29 ve 901 elenir 30 ve 900 kalir`() {
        val radio = listOf(
            song("d0", "A0", durationSec = 0L),     // bilinmeyen süre → GEÇER
            song("d29", "A29", durationSec = 29L),  // alt sınırın 1 altı → ELENİR
            song("d30", "A30", durationSec = 30L),  // alt sınır → KALIR
            song("d900", "A900", durationSec = 900L), // üst sınır → KALIR
            song("d901", "A901", durationSec = 901L), // üst sınırın 1 üstü → ELENİR
            song("d5", "A5", durationSec = 210L),
        )
        val shelf = ShelfAssembler.assemble(
            slot = slot(*radio.map { it.videoId }.toTypedArray()),
            radio = radio,
            seen = mutableSetOf(),
            artistCount = mutableMapOf(),
        )
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("durationSec=0 (bilinmeyen) aday kalmalı", "d0" in ids)
        assertTrue("30 sn alt sınır dahil", "d30" in ids)
        assertTrue("900 sn üst sınır dahil", "d900" in ids)
        assertTrue("d5 kalmalı", "d5" in ids)
        assertFalse("29 sn elenmeli", "d29" in ids)
        assertFalse("901 sn elenmeli", "d901" in ids)
    }

    // =========================================================================
    // 5. seen seti ile ikinci raf — Keşfet döngüsü (aynı şarkı tekrarı) yüzeyi
    // =========================================================================

    @Test
    fun `seen seti bir kez onerilen videoId ikinci raf kurulumunda elenir`() {
        val radio = (1..8).map { song("k$it", "K$it") }
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()

        val first = ShelfAssembler.assemble(slot(*radio.map { it.videoId }.toTypedArray()), radio, seen, artists)
        assertNotNull(first)
        val firstIds = first!!.songs.map { it.videoId }.toSet()
        assertTrue("seen güncellenmeli: ${seen.size}", seen.isNotEmpty())
        assertTrue(seen.containsAll(firstIds))

        // Aynı radyo ikinci kez kurulursa: yalnız seen dışı adaylar kalır.
        val second = ShelfAssembler.assemble(slot(*radio.map { it.videoId }.toTypedArray()), radio, seen, artists)
        assertNull("tamamen tükenmiş radyo ikinci rafı KURAMAMALI", second)
        assertTrue(firstIds.all { it in seen })
    }
}
