package com.ysiken.music.ui

import com.ysiken.music.core.database.SongEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * REV10 D5 — [hasHiFiNeighborOnDisk] saf çekirdek testleri: aynı müziğin
 * Hi-Fi (şemalı-id) kopyası DİSKTEYSE YTM oto-indirmesi atlanmalı; dosya
 * yoksa / farklı şarkıysa / süre ±3 sn dışındaysa atlanmamalı.
 */
class HiFiNeighborGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun entity(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
        filePath: String? = null,
    ) = SongEntity(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = "",
        filePath = filePath,
        downloaded = true,
    )

    private fun realFile(): String = tmp.newFile("neighbor.m4a").apply { writeBytes(ByteArray(16)) }.path

    @Test
    fun `hi-fi kopya diskteyken ytm kopyasi skip edilir`() {
        val candidates = listOf(entity("legacy:100:200:300", "Unholy", "Sam Smith", 158, realFile()))
        assertTrue(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 160))
    }

    @Test
    fun `hi-fi dosyasi diskte yoksa skip edilmez`() {
        val candidates = listOf(entity("legacy:100:200:300", "Unholy", "Sam Smith", 158, "/yok/boyle/dosya.m4a"))
        assertFalse(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 158))
    }

    @Test
    fun `filePath bosa skip edilmez`() {
        val candidates = listOf(entity("legacy:100:200:300", "Unholy", "Sam Smith", 158, null))
        assertFalse(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 158))
    }

    @Test
    fun `farkli sarki skip etmez`() {
        val candidates = listOf(entity("legacy:100:200:300", "Different Song", "Another Artist", 160, realFile()))
        assertFalse(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 160))
    }

    @Test
    fun `sure farki 3 saniyeyi asarsa skip etmez`() {
        val candidates = listOf(entity("vk:audio:1_2", "Unholy", "Sam Smith", 200, realFile()))
        assertFalse(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 160))
    }

    @Test
    fun `ytm-ytm kopyasi kapsam disidir - skip etmez`() {
        // Kullanıcı kararı (REV8 K): YTM içi yeniden-indirmeye normalize yatırımı
        // YOK — guard yalnız şemalı kaynak kimliklerini kapsar.
        val candidates = listOf(entity("aBcD1234EfG", "Unholy", "Sam Smith", 158, realFile()))
        assertFalse(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam Smith", 160))
    }

    @Test
    fun `archive kopyasi da yakalanir`() {
        val candidates = listOf(entity("archive:SomeIdentifier/Track07.flac", "unholy!", "sam smith", 159, realFile()))
        assertTrue(hasHiFiNeighborOnDisk(candidates, "Unholy", "Sam  Smith", 159))
    }
}
