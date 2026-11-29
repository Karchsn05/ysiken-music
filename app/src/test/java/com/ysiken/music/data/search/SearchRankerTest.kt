package com.ysiken.music.data.search

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRankerTest {

    private fun song(
        id: String,
        title: String,
        artist: String,
        durationSec: Long = 210,
        albumId: String? = "MPREb_test",
        albumName: String? = "Test Album",
        artistBrowseId: String? = "UC_test",
        kind: String = "Şarkı",
        playCount: Long = 1_000_000,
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

    @Test
    fun `resmi studyo kaydi ve topic kanali kapak ve amatoru ezer`() {
        val studio = song("v1", "Kuzu Kuzu Orijinal Versiyon", "Tarkan", durationSec = 234)
        val cover = song("v2", "Kuzu Kuzu (Gitar Cover)", "Ahmet Gitar", durationSec = 210, albumId = null, albumName = null, kind = "Video")
        val loop = song("v3", "Tarkan Kuzu Kuzu 1 Saatlik Loop", "Bilinmeyen", durationSec = 3600, albumId = null, albumName = null)

        val ranked = SearchRanker.rank("Tarkan Kuzu Kuzu", listOf(cover, loop, studio))
        assertEquals("v1", ranked.first().videoId)
    }

    @Test
    fun `topic kanali +100 puan alir ve en ustte cikar`() {
        val topicSong = song("v_topic", "Duman", "Duman - Topic", durationSec = 240)
        val amateurSong = song("v_amateur", "Duman", "Duman Fan Club", durationSec = 240, albumId = null, albumName = null, artistBrowseId = null)

        val ranked = SearchRanker.rank("Duman", listOf(amateurSong, topicSong))
        assertEquals("v_topic", ranked.first().videoId)
    }

    @Test
    fun `tam baslik eslesmesi en yuksek skoru alir`() {
        val exact = song("v_exact", "Kuzu Kuzu", "Tarkan", durationSec = 230)
        val partial = song("v_partial", "Kuzu Kuzu Remixleri ve Baska Sarkilar", "Tarkan", durationSec = 300)

        val ranked = SearchRanker.rank("Kuzu Kuzu", listOf(partial, exact))
        assertEquals("v_exact", ranked.first().videoId)
    }

    @Test
    fun `60 sn alti teaser ve 12 dk ustu kayitlar elenir veya alta itilir`() {
        val normal = song("v_normal", "Koyu Antoloji", "Duman", durationSec = 280)
        val teaser = song("v_teaser", "Koyu Antoloji Teaser", "Duman", durationSec = 35)
        val concert = song("v_concert", "Duman Koyu Antoloji Canli Konser Tamamı", "Duman", durationSec = 900)

        val ranked = SearchRanker.rank("Duman Koyu Antoloji", listOf(teaser, concert, normal))
        assertEquals("v_normal", ranked.first().videoId)
        assertTrue("Teaser ya elenmeli ya da normalin altinda olmali", ranked.indexOfFirst { it.videoId == "v_teaser" } != 0)
    }

    @Test
    fun `amator cover ve karaoke sorguda yoksa cezalandirilir`() {
        val official = song("v_official", "Yalnızlık Paylaşılmaz", "Duman", durationSec = 250)
        val karaoke = song("v_karaoke", "Yalnızlık Paylaşılmaz (Karaoke Versiyon)", "Karaoke Kanalı", durationSec = 250, albumId = null, albumName = null)
        val cover = song("v_cover", "Yalnızlık Paylaşılmaz Cover", "Genç Sanatçı", durationSec = 250, albumId = null, albumName = null)

        val ranked = SearchRanker.rank("Duman Yalnızlık Paylaşılmaz", listOf(karaoke, cover, official))
        assertEquals("v_official", ranked.first().videoId)
    }

    @Test
    fun `sanatci adi arandiginda sanatcinin parcalari adinda o kelime gecen baska sanatcilari ezer`() {
        val dumanSong = song("v_duman", "Yalnızlık Paylaşılmaz", "Duman", durationSec = 250)
        val otherArtist = song("v_other", "Duman Duman", "Hakan E.", durationSec = 250, albumId = null, albumName = null)

        val ranked = SearchRanker.rank("Duman", listOf(otherArtist, dumanSong))
        assertEquals("v_duman", ranked.first().videoId)
    }

    @Test
    fun `ciftlenen videoId'ler tekillestirilir`() {
        val s1 = song("v1", "Şarkı 1", "Sanatçı")
        val s2 = song("v1", "Şarkı 1 Kopya", "Sanatçı")
        val s3 = song("v2", "Şarkı 2", "Sanatçı")

        val ranked = SearchRanker.rank("Şarkı", listOf(s1, s2, s3))
        assertEquals(2, ranked.size)
        assertEquals(listOf("v1", "v2"), ranked.map { it.videoId })
        assertEquals("Şarkı 1", ranked.first().title)
    }

    @Test
    fun `bos sorgu veya bos liste guvenlidir`() {
        val s1 = song("v1", "Şarkı", "Sanatçı")
        assertEquals(emptyList<Song>(), SearchRanker.rank("", emptyList()))
        assertEquals(listOf(s1), SearchRanker.rank("", listOf(s1)))
        assertEquals(listOf(s1), SearchRanker.rank("   ", listOf(s1)))
    }

    @Test
    fun `normalizasyon latin disi alfabeleri korur ve supplementary code pointleri isler`() {
        assertEquals("ulasa agit", SearchRanker.normalize("Ulaş'a AĞIT"))
        assertEquals("привет 世界 안녕", SearchRanker.normalize("Привет 世界 안녕"))
        assertEquals("a b", SearchRanker.normalize("A 𝄞 B"))
        assertEquals("𐐨東京", SearchRanker.normalize("𐐀東京 𝄞"))
        assertEquals("a²", SearchRanker.normalize("A²"))
    }

    @Test
    fun `resmi kaydi olmayan ozel video kayitlari sorgu kelimeleriyle eslesiyorsa elenmez ve siralanir`() {
        val nicheVideo = song(
            id = "v_ulas",
            title = "Ulaş'a Ağıt (Canlı Konser)",
            artist = "Grup Yorum",
            durationSec = 280,
            albumId = null,
            albumName = null,
            artistBrowseId = null,
            kind = "Video",
            playCount = 5_000,
        )
        val unrelatedStudio = song(
            id = "v_unrelated",
            title = "Ölümden Öte Ne Var",
            artist = "Grup Yorum",
            durationSec = 240,
        )

        val ranked = SearchRanker.rank("Ulaşa Ağıt", listOf(unrelatedStudio, nicheVideo))
        assertEquals("v_ulas", ranked.first().videoId)
    }

    @Test
    fun `kaliteli sonuc varken alakasiz cok uzun remix native ile ayni sekilde elenir`() {
        val unrelatedNoise = song(
            id = "v_noise",
            title = "Remix",
            artist = "ab - Topic",
            durationSec = 900,
            playCount = 1_000_000_000,
        )
        val qualityMatch = song(
            id = "v_quality",
            title = "ab song",
            artist = "Artist",
            durationSec = 240,
        )

        val ranked = SearchRanker.rankFallback("ab", listOf(unrelatedNoise, qualityMatch))
        assertEquals(listOf("v_quality"), ranked.map { it.videoId })
    }

    @Test
    fun `anlamsiz ve sifir eslesmeli sorguda bos liste doner`() {
        val studio1 = song("v1", "Kuzu Kuzu", "Tarkan", durationSec = 234)
        val studio2 = song("v2", "Yalnızlık Paylaşılmaz", "Duman", durationSec = 250)

        val ranked = SearchRanker.rankFallback("zzzzxxxx1234", listOf(studio1, studio2))
        assertEquals(emptyList<Song>(), ranked)
    }
}
