package com.ysiken.music.data.repository

import com.ysiken.music.core.database.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * REV11 D — yerel dinleme kaydı sözleşmesi ([recordPlayEntity]; kullanıcı
 * kararı: "İKİ SAYIYI AYIR ... Yerel dinleme kaydı SÜRER (favori/veri olarak)
 * — silme YASAK").
 *
 * Oynatıcı yüzeyindeki uzak-sayaç ayırımı (viewCountForSurface) yerel
 * playCount verisini SİLMEZ — yalnız yüzeye göndermez. recordPlay zinciri
 * (PlaybackService → LibraryRepositoryImpl.recordPlay) her çalmada
 * kullanıcının dinleme sayısını +1 kaydetmeye devam eder.
 */
class RecordPlayMergeContractTest {

    private fun entity(
        playCount: Long = 0,
        liked: Boolean = false,
        downloaded: Boolean = false,
        playSource: String? = null,
    ) = SongEntity(
        videoId = "abcDefGhiJK",
        title = "Şarkı",
        artist = "Sanatçı",
        durationSec = 180,
        thumbnail = "",
        playCount = playCount,
        liked = liked,
        downloaded = downloaded,
        playSource = playSource,
    )

    @Test
    fun `1 mevcut satırda yerel dinleme sayısı +1 sürer`() {
        val merged = recordPlayEntity(
            existing = entity(playCount = 37),
            fresh = entity(playCount = 0), // Song.toEntity() — playCount taşımaz
            source = "user",
            nowMs = 1_000L,
        )
        assertEquals(38L, merged.playCount)
        assertEquals(1_000L, merged.lastPlayedAt)
    }

    @Test
    fun `2 mevcut satırın liked ve downloaded durumu korunur`() {
        val merged = recordPlayEntity(
            existing = entity(playCount = 5, liked = true, downloaded = true),
            fresh = entity(liked = false, downloaded = false),
            source = null,
            nowMs = 2_000L,
        )
        assertEquals(true, merged.liked)
        assertEquals(true, merged.downloaded)
        assertEquals(6L, merged.playCount)
    }

    @Test
    fun `3 yeni satırda sayı 1 ile başlar`() {
        val merged = recordPlayEntity(
            existing = null,
            fresh = entity(playCount = 0),
            source = "radio",
            nowMs = 3_000L,
        )
        assertEquals(1L, merged.playCount)
        assertEquals("radio", merged.playSource)
    }

    @Test
    fun `4 source verilmezse mevcut playSource ezilmez`() {
        val merged = recordPlayEntity(
            existing = entity(playCount = 9, playSource = "radio"),
            fresh = entity(playSource = null),
            source = null,
            nowMs = 4_000L,
        )
        assertEquals("radio", merged.playSource)
    }

    @Test
    fun `5 yeni source mevcut playSource yerine geçer`() {
        val merged = recordPlayEntity(
            existing = entity(playCount = 9, playSource = "radio"),
            fresh = entity(playSource = null),
            source = "user",
            nowMs = 5_000L,
        )
        assertEquals("user", merged.playSource)
    }
}
