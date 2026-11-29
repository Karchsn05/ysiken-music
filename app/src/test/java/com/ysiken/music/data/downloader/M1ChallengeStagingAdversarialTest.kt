package com.ysiken.music.data.downloader

import android.content.Context
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.downloader.AudioTagger.AudioContainerFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException

/**
 * M1-CHALLENGE-CORE — Alan 3 (yarım önbellek/indirme) adversarial staging
 * testleri: `resolveCacheTargetFromStaging` + `AudioTagger.validateAudioFile`
 * gerçek dosya sistemi üzerinde (Robolectric), mock YOK.
 *
 * Kırma hedefleri:
 *  - MEVCUT 0 BAYTLI hedef dosya (yarıda kalmış kayıt) YENİDEN KULLANILIR —
 *    "(n)" kopya zinciri birikmez (half-cache birikme saldırısı),
 *  - dolu "(2)" + boş "(3)" karışık çakışma zinciri,
 *  - 12 baytlık KESİK (magic-only) WebM dosyası: validateAudioFile katmanı
 *    magic-bayt eşiğinde Kabul eder (belgelenmiş katman sınırı; bayt-tutarı
 *    denetimi DownloadEngine'de MIN_VALID_AUDIO_BYTES ile üst katmandadır),
 *  - 13 baytlık HTML/plain metin → IOException.
 */
@RunWith(RobolectricTestRunner::class)
class M1ChallengeStagingAdversarialTest {

    private lateinit var tagger: AudioTagger
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setup() {
        val context = RuntimeEnvironment.getApplication() as Context
        tagger = AudioTagger(context, InnertubeClient())
    }

    @After
    fun cleanup() {
        tempFiles.forEach { runCatching { it.delete() } }
    }

    private fun ascii(value: String): ByteArray = value.toByteArray(Charsets.US_ASCII)

    private fun webmHeader(): ByteArray {
        val out = ByteArray(16)
        val head = intArrayOf(
            0x1A, 0x45, 0xDF, 0xA3,
            0x42, 0x86, 0x81, 0x01,
            0x42, 0xF7, 0x81, 0x01,
            0x42, 0xF2, 0x81, 0x04,
        )
        head.forEachIndexed { i, b -> out[i] = b.toByte() }
        return out
    }

    private fun tempFile(name: String, payload: ByteArray): File {
        val dir = File(tagger.musicDir, "m1-challenge-staging").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(payload)
        tempFiles.add(file)
        return file
    }

    // =========================================================================
    // 1. 0 bayt hedef (yarım kayıt) yeniden kullanılır, kopya zinciri büyümez
    // =========================================================================

    @Test
    fun `mevcut sifir baytli hedef dosya yeniden kullanilir - (n) kopyasi uretmez`() {
        // Yarıda kalmış önceki kayıt: hedef var ama 0 bayt.
        val halfWritten = tagger.targetFile("HArtist", "HTitle", "webm")
        tempFiles.add(halfWritten)
        halfWritten.writeBytes(ByteArray(0))
        assertTrue(halfWritten.exists() && halfWritten.length() == 0L)

        val staging = tempFile("half-cache.webm.part", webmHeader())
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = staging,
            artist = "HArtist",
            title = "HTitle",
        )

        // 0 baytlı dosya ÜZERİNE yazılır: aynı yol, sonek YOK.
        assertEquals("HArtist - HTitle.webm", target.name)
        assertEquals(halfWritten.absolutePath, target.absolutePath)
    }

    @Test
    fun `dolu (2) ve bos (3) karisik cakisma zinciri ilk bos slotu secer`() {
        val base = tagger.targetFile("KArtist", "KTitle", "webm")
        val copy2 = File(base.parentFile, "KArtist - KTitle (2).webm")
        val copy3 = File(base.parentFile, "KArtist - KTitle (3).webm")
        tempFiles.add(base)
        tempFiles.add(copy2)
        tempFiles.add(copy3)
        base.writeBytes(webmHeader())      // dolu → atlanır
        copy2.writeBytes(webmHeader())     // dolu → atlanır
        copy3.writeBytes(ByteArray(0))     // 0 bayt → YENİDEN KULLANILIR

        val staging = tempFile("chain-mix.webm.part", webmHeader())
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = staging,
            artist = "KArtist",
            title = "KTitle",
        )

        assertEquals("KArtist - KTitle (3).webm", target.name)
        assertEquals(copy3.absolutePath, target.absolutePath)
    }

    // =========================================================================
    // 2. Kesik (magic-only) dosya — katman sınırı belgesi
    // =========================================================================

    @Test
    fun `12 baytlik kesik webm magic esiginde gecer sayilir - ust katman bayt denetimi belgelenir`() {
        // Adversarial bulgu: validateAudioFile yalnız magic + MIN uzunluk (12)
        // denetler; 12 baytlık kesik bir WebM bu katmandan GEÇER. Tam-indirme
        // güvencesi üst katmandadır (DownloadEngine: writtenBytes == expectedBytes
        // + MIN_VALID_AUDIO_BYTES = 16 KB reconcile eşiği). Sınır belgelenir.
        val truncated = tempFile("truncated-12.webm.part", webmHeader().copyOf(12))
        assertEquals(12L, truncated.length())
        val format = tagger.validateAudioFile(truncated)
        assertEquals(AudioContainerFormat.WEBM, format)

        // Aynı dosya için hedef çözümü de kurulur (katman sözleşmesi).
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = truncated,
            artist = "TArtist",
            title = "TTitle",
        )
        assertEquals("TArtist - TTitle.webm", target.name)
    }

    @Test
    fun `13 baytlik plain metin dosyasi kesin reddedilir`() {
        // 12 bayt eşiğinin üstünde ama magic eşleşmesi YOK → IOException.
        val html = tempFile("html-13.part", ascii("<html></html>"))
        assertEquals(13L, html.length())
        assertThrows(IOException::class.java) { tagger.validateAudioFile(html) }
    }

    @Test
    fun `uzantisi ses olan ama icerigi html olan staging hedefe tasinmaz`() {
        // ".m4a.part" uzantılı HTML gövdesi: uzantıya GÜVENİLMEZ, magic'e bakılır.
        val htmlM4a = tempFile("fake.m4a.part", ByteArray(64).also { ascii("<html><body>").copyInto(it) })
        assertThrows(IOException::class.java) {
            resolveCacheTargetFromStaging(
                tagger = tagger,
                stagingFile = htmlM4a,
                artist = "FArtist",
                title = "FTitle",
            )
        }
    }
}
