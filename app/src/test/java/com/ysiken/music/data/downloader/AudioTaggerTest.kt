package com.ysiken.music.data.downloader

import android.content.Context
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.downloader.AudioTagger.AudioContainerFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * reviewer_1 Major 2 sözleşme testleri: AudioTagger sihirli bayt tespiti
 * (MP4 ftyp / WebM EBML / OGG / FLAC / WAV / MP3 ID3+sync), [AudioTagger.validateAudioFile]
 * uzunluk ve bütünlük kapıları, [AudioTagger.targetFile] uzantı yönlendirmesi ve
 * [resolveCacheTargetFromStaging] hedef çözümü. Gerçek üretim kodu üzerinde çalışır
 * (Robolectric Context + gerçek InnertubeClient örneği); mock/skip yoktur.
 */
@RunWith(RobolectricTestRunner::class)
class AudioTaggerTest {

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

    // --- yardımcılar ---

    private fun ascii(value: String): ByteArray = value.toByteArray(Charsets.US_ASCII)

    /** 16 baytlık başlık: ilk baytlar verilen değerler, kalanı sıfır dolgu. */
    private fun headerBytes(vararg head: Int): ByteArray {
        val out = ByteArray(16)
        head.forEachIndexed { i, b -> out[i] = b.toByte() }
        return out
    }

    private fun mp4Header(): ByteArray {
        val out = ByteArray(16)
        ascii("ftyp").copyInto(out, 4)
        ascii("M4A ").copyInto(out, 8)
        return out
    }

    private fun webmHeader(): ByteArray = headerBytes(
        0x1A, 0x45, 0xDF, 0xA3, // EBML sihirli baytı
        0x42, 0x86, 0x81, 0x01, // EBMLVersion / ReadVersion
        0x42, 0xF7, 0x81, 0x01,
        0x42, 0xF2, 0x81, 0x04,
    )

    private fun tempFile(name: String, payload: ByteArray): File {
        val dir = File(RuntimeEnvironment.getApplication().cacheDir, "audiotagger-test")
            .apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(payload)
        tempFiles.add(file)
        return file
    }

    // --- sihirli bayt tespiti (ByteArray sözleşmesi) ---

    @Test
    fun `sihirli bayt tespiti - MP4 ftyp atomu`() {
        assertEquals(AudioContainerFormat.MP4, tagger.detectContainerFormat(mp4Header()))
    }

    @Test
    fun `sihirli bayt tespiti - WebM EBML basligi`() {
        assertEquals(AudioContainerFormat.WEBM, tagger.detectContainerFormat(webmHeader()))
    }

    @Test
    fun `sihirli bayt tespiti - OGG sayfasi`() {
        val ogg = ByteArray(16)
        ascii("OggS").copyInto(ogg)
        assertEquals(AudioContainerFormat.OGG, tagger.detectContainerFormat(ogg))
    }

    @Test
    fun `sihirli bayt tespiti - FLAC akisi`() {
        val flac = ByteArray(16)
        ascii("fLaC").copyInto(flac)
        assertEquals(AudioContainerFormat.FLAC, tagger.detectContainerFormat(flac))
    }

    @Test
    fun `sihirli bayt tespiti - WAV RIFF basligi`() {
        val wav = ByteArray(16)
        ascii("RIFF").copyInto(wav)
        ascii("WAVE").copyInto(wav, 8)
        assertEquals(AudioContainerFormat.WAV, tagger.detectContainerFormat(wav))
    }

    @Test
    fun `sihirli bayt tespiti - MP3 ID3 etiketi ve sync kelimesi`() {
        val id3 = ByteArray(16)
        ascii("ID3").copyInto(id3)
        assertEquals(AudioContainerFormat.MP3, tagger.detectContainerFormat(id3))

        val sync = headerBytes(0xFF, 0xFB)
        assertEquals(AudioContainerFormat.MP3, tagger.detectContainerFormat(sync))
    }

    @Test
    fun `sihirli bayt tespiti - bilinmeyen baslik ve kisa dizi null doner`() {
        // 12 baytlık HTML sayfası: geçerli uzunluk ama hiçbir sihirli baytla eşleşmez.
        assertNull(tagger.detectContainerFormat(ascii("<html></html>")))
        // 8 bayt: MIN_VALID_HEADER_BYTES altında sözleşme gereği null.
        assertNull(tagger.detectContainerFormat(ByteArray(8)))
    }

    // --- validateAudioFile kapıları ---

    @Test
    fun `validateAudioFile - gecerli WebM dosyasi WEBM formatini dondurur`() {
        val file = tempFile("valid.webm", webmHeader())
        assertEquals(AudioContainerFormat.WEBM, tagger.detectContainerFormat(file))
        assertEquals(AudioContainerFormat.WEBM, tagger.validateAudioFile(file))
    }

    @Test
    fun `validateAudioFile - sifir bayt dosyada IOException`() {
        val file = tempFile("empty.bin", ByteArray(0))
        assertThrows(IOException::class.java) { tagger.validateAudioFile(file) }
    }

    @Test
    fun `validateAudioFile - 12 bayttan kisa dosyada IOException`() {
        // 10 baytlık (ID3 sihirli baytlı ama çok kısa) dosya: format tespitinden ÖNCE
        // uzunluk kapısı devreye girmeli.
        val file = tempFile("short.bin", ascii("ID3xxshort"))
        assertEquals(10L, file.length())
        assertThrows(IOException::class.java) { tagger.validateAudioFile(file) }
    }

    @Test
    fun `validateAudioFile - olmayan dosyada IOException`() {
        val missing = File(tagger.musicDir, "olmayan-dosya.bin")
        assertThrows(IOException::class.java) { tagger.validateAudioFile(missing) }
    }

    @Test
    fun `validateAudioFile - bilinmeyen konteyner basliginda IOException`() {
        val garbage = ByteArray(64).also { ascii("<html>").copyInto(it) }
        val file = tempFile("garbage.bin", garbage)
        assertThrows(IOException::class.java) { tagger.validateAudioFile(file) }
    }

    // --- targetFile uzantı yönlendirmesi ---

    @Test
    fun `targetFile webm uzantisini dosya adina uygular`() {
        val file = tagger.targetFile("Artist", "Title", "webm")
        assertEquals("Artist - Title.webm", file.name)
        assertEquals("webm", file.extension)
        assertEquals(tagger.musicDir, file.parentFile)
    }

    @Test
    fun `targetFile varsayilan uzanti m4a olarak korunur`() {
        assertEquals("Artist - Title.m4a", tagger.targetFile("Artist", "Title").name)
    }

    // --- resolveCacheTargetFromStaging sözleşmesi ---

    @Test
    fun `resolveCacheTargetFromStaging - webm staging dosyasi webm hedefe cozulur`() {
        val staging = tempFile("webm-cache.part", webmHeader())
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = staging,
            artist = "WArtist",
            title = "WTitle",
        )
        assertEquals("WArtist - WTitle.webm", target.name)
        assertEquals("webm", target.extension)
        assertEquals(tagger.musicDir, target.parentFile)
    }

    @Test
    fun `resolveCacheTargetFromStaging - mp4 staging dosyasi m4a hedefe cozulur`() {
        val staging = tempFile("m4a-cache.part", mp4Header())
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = staging,
            artist = "MArtist",
            title = "MTitle",
        )
        assertEquals("MArtist - MTitle.m4a", target.name)
    }

    @Test
    fun `resolveCacheTargetFromStaging - cakisan hedefte 2 soneki uretilir`() {
        // Var olan hedef DOLU (0 bayttan büyük) → yeni kopya " (2)" soneğiyle çözümlenir.
        val existing = tagger.targetFile("CArtist", "CTitle", "webm")
        tempFiles.add(existing)
        existing.writeBytes(webmHeader())

        val staging = tempFile("webm-cache-collision.part", webmHeader())
        val target = resolveCacheTargetFromStaging(
            tagger = tagger,
            stagingFile = staging,
            artist = "CArtist",
            title = "CTitle",
        )
        assertEquals("CArtist - CTitle (2).webm", target.name)
        assertEquals("webm", target.extension)
        assertTrue(target != existing)
    }

    @Test
    fun `resolveCacheTargetFromStaging - bozuk staging dosyasinda IOException`() {
        val staging = tempFile("html-cache.part", ByteArray(64).also { ascii("<html>").copyInto(it) })
        assertThrows(IOException::class.java) {
            resolveCacheTargetFromStaging(
                tagger = tagger,
                stagingFile = staging,
                artist = "BArtist",
                title = "BTitle",
            )
        }
    }

    @Test
    fun `resolveCacheTargetFromStaging - 12 bayttan kisa staging dosyasinda IOException`() {
        val staging = tempFile("short-cache.part", ByteArray(8))
        assertThrows(IOException::class.java) {
            resolveCacheTargetFromStaging(
                tagger = tagger,
                stagingFile = staging,
                artist = "SArtist",
                title = "STitle",
            )
        }
    }
}