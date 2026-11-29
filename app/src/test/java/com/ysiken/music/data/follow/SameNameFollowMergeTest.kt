package com.ysiken.music.data.follow

import com.ysiken.music.core.database.FollowedArtistEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görev F2 — aynı-isim takip BİRLEŞTİRME kuralının SAF testi (JUnit, Android'siz).
 *
 * Kuralın tek kaynağı [filterSameName]'dir (FollowRepository.kt); OptionsSheet
 * 3-nokta satırı, büyük oynatıcı tuşu ve çakışma diyaloğu aynı fonksiyonu
 * paylaşır. Buradaki senaryolar kullanıcının isteğini kilitler:
 * "aynı sanatçı isimleriyle farklı kayıtlar varsa hangisi seçimi yapıp
 * sanatçılar birleştirilir" — birleştirme, eşleşen TÜM kayıtları tek yeni
 * kayıtta toplar.
 *
 * 135 taban test setine DOKUNULMADI — yalnız yeni dosya eklendi.
 */
class SameNameFollowMergeTest {

    private fun entity(id: String, name: String) = FollowedArtistEntity(
        artistId = id,
        name = name,
        thumbnail = null,
        followedAt = 0L,
    )

    @Test
    fun `ayni isim buyuk-kucuk harf farkini yok sayar`() {
        val records = listOf(entity("UC1", "Sezen Aksu"))
        val result = filterSameName(records, "sezen aksu")
        assertEquals(listOf("UC1"), result.map { it.artistId })
    }

    @Test
    fun `bas ve son bosluklar eslestirmeyi bozmaz`() {
        val records = listOf(entity("UC1", "  Sezen Aksu "))
        val result = filterSameName(records, "Sezen Aksu")
        assertEquals(1, result.size)
    }

    @Test
    fun `farkli isimler eslesmez - onek veya ek olsa bile`() {
        val records = listOf(
            entity("UC1", "Sezen Aksu"),
            entity("UC2", "Sezen Aksu Trio"),
        )
        val result = filterSameName(records, "Sezen Aksu")
        assertEquals(listOf("UC1"), result.map { it.artistId })
    }

    @Test
    fun `excludeId yeni takip edilecek kimligi harictir`() {
        // Kullanıcı aynı browseId'yi yeniden takip etmeye çalışıyorsa bu kayıt
        // "çakışma" sayılmaz (zaten takipte → unfollow yolu çalışır).
        val records = listOf(
            entity("UC1", "Sezen Aksu"),
            entity("UC-NEW", "Sezen Aksu"),
        )
        val result = filterSameName(records, "Sezen Aksu", excludeId = "UC-NEW")
        assertEquals(listOf("UC1"), result.map { it.artistId })
    }

    @Test
    fun `coklu ayni isim kaydinin HEPSI doner - birlestirme hepsini tek kayitta toplar`() {
        val records = listOf(
            entity("UC1", "Sezen Aksu"),
            entity("UC2", "sezen aksu"),
            entity("UC3", "Baris Manco"),
        )
        val result = filterSameName(records, "SEZEN AKSU")
        assertEquals(setOf("UC1", "UC2"), result.map { it.artistId }.toSet())
    }

    @Test
    fun `bos isim hicbir kayit dondurmez`() {
        val records = listOf(entity("UC1", ""), entity("UC2", "   "))
        assertTrue(filterSameName(records, "").isEmpty())
        assertTrue(filterSameName(records, "  ", excludeId = "UC1").isEmpty())
    }

    @Test
    fun `bos liste guvenli`() {
        assertTrue(filterSameName(emptyList(), "Sezen Aksu").isEmpty())
    }
}
