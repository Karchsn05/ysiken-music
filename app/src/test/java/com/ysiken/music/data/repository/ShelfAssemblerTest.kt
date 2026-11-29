package com.ysiken.music.data.repository

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfAssemblerTest {

    private fun song(id: String, artist: String, durationSec: Long = 200) =
        Song(videoId = id, title = "T-$id", artist = artist, durationSec = durationSec)

    private fun radio(vararg ids: String) = ids.map { song(it, "A-$it") }

    @Test
    fun `dedup - kütüphanede görülenler önerilmez`() {
        val seen = mutableSetOf("s1", "s2")
        val ids = listOf("s1", "s2", "s3", "s4", "s5", "s6", "s7")
        val shelf = ShelfAssembler.assemble(SeedSlot("q", "Hızlı", ids), radio(*ids.toTypedArray()), seen, mutableMapOf())
        assertNotNull(shelf)
        assertEquals(listOf("s3", "s4", "s5", "s6", "s7"), shelf!!.songs.map { it.videoId })
    }

    @Test
    fun `sanatçı limiti - aynı sanatçıdan en fazla 2 parça`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(
            song("a1", "X"), song("a2", "X"), song("a3", "X"), song("a4", "X"),
            song("b1", "Y"), song("b2", "Y"), song("b3", "Y"),
        )
        val shelf = ShelfAssembler.assemble(SeedSlot("q", "Hızlı", radio.map { it.videoId }), radio, seen, artists)
        assertNotNull(shelf)
        val xCount = shelf!!.songs.count { it.artist == "X" }
        assertTrue("X sanatçısı limonu aşmalı değil: $xCount", xCount <= 2)
    }

    @Test
    fun `keşif kotası - son %20 uzak uçtan gelir`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = (1..50).map { song("v$it", "Ar-$it") }   // hepsi farklı sanatçı
        val shelf = ShelfAssembler.assemble(SeedSlot("q", "Hızlı", radio.map { it.videoId }), radio, seen, artists)
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertEquals(10, ids.size)
        // İlk 8 tanıdık (radyonun başı), son 2 keşif (radyonun ucu)
        assertEquals(listOf("v1", "v2", "v3", "v4", "v5", "v6", "v7", "v8"), ids.take(8))
        // Keşif: radyonun uzak ucundan (v50, v49)
        assertEquals(listOf("v50", "v49"), ids.takeLast(2))
    }

    @Test
    fun `minimum raf eşiği - 4ten az ise raf kurulmaz`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(song("a", "X"), song("b", "Y"), song("c", "Z"))
        assertNull(ShelfAssembler.assemble(SeedSlot("q", "Hızlı", radio.map { it.videoId }), radio, seen, artists))
    }

    @Test
    fun `süre filtresi - 30 sn altı ve 15 dk üstü ele`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(
            song("jingle", "A", 20),      // kısa → ele
            song("set", "B", 1200),       // uzun → ele
            song("ok1", "C", 200),
            song("ok2", "D", 100),
            song("ok3", "E", 300),
            song("ok4", "F", 250),
        )
        val shelf = ShelfAssembler.assemble(SeedSlot("q", "Hızlı", radio.map { it.videoId }), radio, seen, artists)
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("jingle" !in ids && "set" !in ids)
    }

    @Test
    fun `seen güncellenir - sonraki raf aynı şarkıyı almaz`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(song("s1", "A"), song("s2", "B"), song("s3", "C"), song("s4", "D"), song("s5", "E"))
        val first = ShelfAssembler.assemble(SeedSlot("r1", "R1", radio.map { it.videoId }), radio, seen, artists)
        val second = ShelfAssembler.assemble(SeedSlot("r2", "R2", radio.map { it.videoId }), radio, seen, artists)
        assertNotNull(first)
        assertNull(second)   // hepsi seen'de → raf kurulmaz
    }

    @Test
    fun `çapa şarkı - allowAnchorCount 1 olduğunda kütüphane şarkısı 1 pozisyona yerleşir`() {
        val seen = mutableSetOf("anchor1") // Normalde seen kütüphaneyi eler
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(song("r1", "A1"), song("r2", "A2"), song("r3", "A3"), song("r4", "A4"))
        val anchor = song("anchor1", "AnchorArtist")

        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("q", "Hızlı", listOf("r1")),
            radio = radio,
            seen = seen,
            artistCount = artists,
            allowAnchorCount = 1,
            anchors = listOf(anchor),
        )
        assertNotNull(shelf)
        assertEquals("anchor1", shelf!!.songs[0].videoId)
        assertTrue(shelf.songs.size >= 4)
    }

    @Test
    fun `çapa şarkı - allowAnchorCount 2 olduğunda 1 ve 3 pozisyonlara yerleşir`() {
        val seen = mutableSetOf("anc1", "anc2")
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(song("r1", "A1"), song("r2", "A2"), song("r3", "A3"), song("r4", "A4"), song("r5", "A5"))
        val anchors = listOf(song("anc1", "AncArtist1"), song("anc2", "AncArtist2"))

        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("q", "Hızlı", listOf("r1")),
            radio = radio,
            seen = seen,
            artistCount = artists,
            allowAnchorCount = 2,
            anchors = anchors,
        )
        assertNotNull(shelf)
        assertEquals("anc1", shelf!!.songs[0].videoId)
        assertEquals("anc2", shelf.songs[2].videoId)
    }

    @Test
    fun `negatif sinyal - kara listedeki veya yüksek atlama oranlı şarkılar elenir`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(
            song("bad1", "BadArtist"),
            song("ok1", "Good1"),
            song("ok2", "Good2"),
            song("ok3", "Good3"),
            song("ok4", "Good4"),
        )
        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("q", "Hızlı", listOf("ok1")),
            radio = radio,
            seen = seen,
            artistCount = artists,
            isExcluded = { it.videoId == "bad1" || it.artist == "BadArtist" },
        )
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("bad1 elenmeliydi", "bad1" !in ids)
    }

    @Test
    fun `bireysel raf yenileme - mevcut raftaki şarkılar seen kümesine eklenerek tekrarlanmaz`() {
        val currentShelfSongIds = setOf("old1", "old2", "old3", "old4", "old5")
        val seen = mutableSetOf("lib1", "lib2")
        // Yenileme mekanizması: o anda raftaki şarkıları seen kümesine ekler
        seen.addAll(currentShelfSongIds)

        val radio = listOf(
            song("old1", "A1"), song("old2", "A2"), // eski şarkılar radyo havuzunda olsa bile
            song("new1", "B1"), song("new2", "B2"),
            song("new3", "B3"), song("new4", "B4"),
            song("new5", "B5"),
        )
        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("quick_picks", "Hızlı Seçimler", listOf("new1")),
            radio = radio,
            seen = seen,
            artistCount = mutableMapOf(),
        )
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("Eski şarkılardan hiçbiri yeni montajda yer almamalı", ids.none { it in currentShelfSongIds })
        assertEquals(listOf("new1", "new2", "new3", "new4", "new5"), ids)
    }

    @Test
    fun `bireysel raf yenileme - diğer aktif raflardaki şarkılar da elenir`() {
        val otherActiveShelvesSongIds = setOf("other1", "other2")
        val currentShelfSongIds = setOf("curr1", "curr2")
        val seen = mutableSetOf<String>()
        seen.addAll(currentShelfSongIds)
        seen.addAll(otherActiveShelvesSongIds)

        val radio = listOf(
            song("other1", "O1"), song("curr1", "C1"),
            song("fresh1", "F1"), song("fresh2", "F2"),
            song("fresh3", "F3"), song("fresh4", "F4"),
        )
        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("artist_mix", "Mix", listOf("fresh1")),
            radio = radio,
            seen = seen,
            artistCount = mutableMapOf(),
        )
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("other1 elenmeliydi", "other1" !in ids)
        assertTrue("curr1 elenmeliydi", "curr1" !in ids)
        assertEquals(listOf("fresh1", "fresh2", "fresh3", "fresh4"), ids)
    }

    @Test
    fun `hasUsableCover - kapaksız ve fallback üretilemeyen şarkılar elenir, geçerli videoId için hqdefault üretilir`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        val radio = listOf(
            Song(videoId = "device-audio:99", title = "No Cover Device", artist = "Local", thumbnail = ""), // Elenmeli
            Song(videoId = "", title = "No Id No Cover", artist = "Unknown", thumbnail = ""), // Elenmeli
            Song(videoId = "yt_coverless", title = "Coverless YT", artist = "Art1", thumbnail = ""), // hqdefault fallback üretilmeli
            Song(videoId = "yt_with_cover", title = "With Cover", artist = "Art2", thumbnail = "https://custom.png"),
            Song(videoId = "yt_3", title = "Song 3", artist = "Art3", thumbnail = ""),
            Song(videoId = "yt_4", title = "Song 4", artist = "Art4", thumbnail = ""),
        )
        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("cover_test", "Cover Test", listOf("yt_coverless")),
            radio = radio,
            seen = seen,
            artistCount = artists,
        )
        assertNotNull(shelf)
        val ids = shelf!!.songs.map { it.videoId }
        assertTrue("device-audio:99 elenmeli", "device-audio:99" !in ids)
        assertTrue("Boş videoId elenmeli", "" !in ids)
        assertTrue("yt_coverless dahil edilmeli", "yt_coverless" in ids)
        val coverlessSong = shelf.songs.first { it.videoId == "yt_coverless" }
        assertEquals("https://i.ytimg.com/vi/yt_coverless/hqdefault.jpg", coverlessSong.thumbnail)
    }

    @Test
    fun `artist interleaving - aynı sanatçı parçaları art arda gelmez round-robin dağıtılır`() {
        val seen = mutableSetOf<String>()
        val artists = mutableMapOf<String, Int>()
        // A ve B sanatçılarının parçaları kümelenmiş halde gelsin
        val radio = listOf(
            song("a1", "ArtistA"), song("a2", "ArtistA"),
            song("b1", "ArtistB"), song("b2", "ArtistB"),
            song("c1", "ArtistC"), song("d1", "ArtistD"),
        )
        val shelf = ShelfAssembler.assemble(
            slot = SeedSlot("interleave_test", "Interleave", listOf("a1")),
            radio = radio,
            seen = seen,
            artistCount = artists,
        )
        assertNotNull(shelf)
        val assembledArtists = shelf!!.songs.map { it.artist }
        // Asla aynı sanatçı art arda gelmemeli
        for (i in 0 until assembledArtists.size - 1) {
            assertTrue(
                "Aynı sanatçı art arda geldi: ${assembledArtists[i]} at $i and ${i + 1}",
                assembledArtists[i] != assembledArtists[i + 1],
            )
        }
    }

    @Test
    fun `seeded diversity shuffle - deterministik ve karıştırılmış liste üretir`() {
        val seen1 = mutableSetOf<String>()
        val seen2 = mutableSetOf<String>()
        val radio = (1..20).map { song("t$it", "Art$it") }

        val shelf1 = ShelfAssembler.assemble(
            slot = SeedSlot("slot1", "Title", listOf("t1")),
            radio = radio,
            seen = seen1,
            artistCount = mutableMapOf(),
            seed = 12345L,
        )
        val shelf2 = ShelfAssembler.assemble(
            slot = SeedSlot("slot1", "Title", listOf("t1")),
            radio = radio,
            seen = seen2,
            artistCount = mutableMapOf(),
            seed = 12345L,
        )
        assertNotNull(shelf1)
        assertNotNull(shelf2)
        assertEquals("Aynı seed deterministik olarak aynı şarkı sırasını vermeli",
            shelf1!!.songs.map { it.videoId },
            shelf2!!.songs.map { it.videoId }
        )
    }
}


private fun Int.removePrefix(prefix: String) = toString().removePrefix(prefix)
