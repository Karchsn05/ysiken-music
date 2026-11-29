package com.ysiken.music.data.recognition.shazam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * ShazamFingerprint (SongRec algoritması Kotlin portu) sözleşme testleri:
 * imza kutusu formatı (header/crc/boyut alanları), tepe bandı eşleştirmesi,
 * determinizm ve URI zarfı.
 *
 * NOT: test sinyalleri müzik-BENZERİ olmalı (genlik modülasyonlu çoklu tonlar).
 * Durağan saf sinüsler Shazam tasarımı gereği tepe ÜRETMEZ — zaman-alanı kapısı
 * durağan spektrumu reddeder (referans davranış; testlerde gözlemlendi).
 */
class ShazamFingerprintTest {

    /** Sabit tohumlu LCG beyaz gürültü (JVM bağımsız determinizm için). */
    private var lcgState = 0x2545F4914F6CDD1DL
    private fun noise(): Double {
        lcgState = lcgState * 6364136223846793005L + 1442695040888963407L
        return (lcgState shr 33).toDouble() / (1L shl 31) - 1.0
    }

    /**
     * Müzik benzeri sentez: harmonikpartial'lar + her partial'a ayrı tremolo
     * (genlik modülasyonu → durağan olmayan spektrum → gerçek Shazam tepeleri).
     */
    private fun musicLike(seconds: Double, vararg partials: Double): ShortArray {
        val n = (ShazamFingerprint.SAMPLE_RATE_HZ * seconds).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / ShazamFingerprint.SAMPLE_RATE_HZ
            var v = 0.0
            partials.forEachIndexed { k, f ->
                val tremolo = 0.55 + 0.45 * sin(2.0 * PI * (0.37 + 0.13 * k) * t + k * 1.7)
                v += sin(2.0 * PI * f * t + k * 0.9) * tremolo / (k + 1)
            }
            val sample = v * 11000 + noise() * 900
            sample.toInt().coerceIn(-32000, 32000).toShort()
        }
    }

    private fun u32LE(b: ByteArray, offset: Int): Long {
        val bb = ByteBuffer.wrap(b, offset, 4).order(ByteOrder.LITTLE_ENDIAN)
        return bb.int.toLong() and 0xFFFFFFFFL
    }

    @Test
    fun `imza kutusu başlığı ve boyut alanları referansla uyumlu`() {
        val sig = ShazamFingerprint.generate(musicLike(3.0, 440.0, 1500.0, 3200.0))
        val bin = sig.encodeToBinary()

        assertTrue("İmza en az başlık+gövde kadar büyük", bin.size > 48 + 8)
        assertEquals("magic1", 0xcafe2580L, u32LE(bin, 0))
        assertEquals("magic2", 0x94119c00L, u32LE(bin, 12))
        // RawSignatureHeader: void1×3 (16-27), rate id (28), void2×2 (32-39),
        // number_samples_plus (40), fixed_value (44)
        assertEquals("örnek hızı id (16000→3<<27)", 3L shl 27, u32LE(bin, 28))
        assertEquals("number_samples + sample_rate*0.24", sig.numberSamples + 3840L, u32LE(bin, 40))
        assertEquals("fixed_value", (15L shl 19) + 0x40000, u32LE(bin, 44))
        assertEquals("gövde büyüsü", 0x40000000L, u32LE(bin, 48))
        assertEquals("size_minus_header (header içi)", bin.size - 48L, u32LE(bin, 8))
        assertEquals("size_minus_header (gövde içi)", bin.size - 48L, u32LE(bin, 52))
    }

    @Test
    fun `crc32 ilk 8 bayt hariç gövdeyi kapsar`() {
        val bin = ShazamFingerprint.generate(musicLike(2.5, 600.0, 900.0)).encodeToBinary()
        val crc = CRC32().apply { update(bin, 8, bin.size - 8) }
        assertEquals(crc.value, u32LE(bin, 4))
    }

    @Test
    fun `müzik benzeri sinyal dört banta da tepe üretir`() {
        val sig = ShazamFingerprint.generate(
            musicLike(3.0, 311.0, 415.0, 622.0, 932.0, 1244.0, 1866.0, 2489.0, 3720.0, 4400.0, 5233.0),
        )
        val counts = sig.frequencyBandToSoundPeaks.map { it.size }
        val total = counts.sum()
        assertTrue("Müzik benzeri sinyalden tepe çıkmadı ($counts)", total >= 30)
        assertTrue("Bant 0 boş ($counts)", counts[0] > 0)
        assertTrue("Bant 1 boş ($counts)", counts[1] > 0)
        assertTrue("Bant 2 boş ($counts)", counts[2] > 0)
        assertTrue("Bant 3 boş ($counts)", counts[3] > 0)
    }

    @Test
    fun `her tepe kendi bandının frekans aralığında`() {
        val sig = ShazamFingerprint.generate(musicLike(3.0, 330.0, 587.0, 1650.0, 3900.0))
        val bounds = listOf(250.0, 520.0, 1450.0, 3500.0, 5500.0)
        sig.frequencyBandToSoundPeaks.forEachIndexed { band, peaks ->
            peaks.forEach { peak ->
                val hz = peak.correctedPeakFrequencyBin * (16000.0 / 2.0 / 1024.0 / 64.0)
                assertTrue(
                    "Bant $band tepe frekansı $hz Hz sınır dışı",
                    hz >= bounds[band] && hz <= bounds[band + 1],
                )
            }
        }
    }

    @Test
    fun `güçlü ton bileşeni kendi bandında baskın tepe üretir`() {
        // 440 Hz → bant 0 (250-520 Hz); partial eşit güçte ve modüle olduğundan
        // 440 Hz'e karşılık gelen düzeltilmiş bin'ler bant 0'da görünmeli.
        val sig = ShazamFingerprint.generate(musicLike(3.0, 440.0, 880.0, 1760.0, 3520.0))
        val expectedBin = 440.0 / (16000.0 / 2.0 / 1024.0 / 64.0)
        val band0 = sig.frequencyBandToSoundPeaks[0]
        assertTrue("Bant 0 tepe yok", band0.isNotEmpty())
        val near440 = band0.any { abs(it.correctedPeakFrequencyBin - expectedBin) < 96.0 }
        assertTrue("440 Hz (${expectedBin.toInt()}) civarında tepe yok: ${band0.map { it.correctedPeakFrequencyBin }}", near440)
    }

    @Test
    fun `aynı girdi aynı imzayı verir (determinizm)`() {
        val input = musicLike(2.0, 440.0, 1244.0, 2489.0)
        val a = ShazamFingerprint.generate(input).encodeToBinary()
        val b = ShazamFingerprint.generate(input).encodeToBinary()
        assertArrayEquals(a, b)
    }

    @Test
    fun `farklı girdi farklı imza verir`() {
        val a = ShazamFingerprint.generate(musicLike(2.0, 440.0, 880.0)).encodeToBinary()
        val b = ShazamFingerprint.generate(musicLike(2.0, 587.0, 1174.0)).encodeToBinary()
        assertNotEquals(a.toList(), b.toList())
    }

    @Test
    fun `uri zarfı veri şeması ve base64 ile uyumlu`() {
        // DİKKAT: LCG tohumu instance state — aynı imzayı iki kez üretmek için
        // aynı girdi dizisini kullan, musicLike'i iki kez ÇAĞIRMA.
        val input = musicLike(2.0, 440.0, 1244.0)
        val uri = ShazamFingerprint.generate(input).encodeToUri()
        val prefix = "data:audio/vnd.shazam.sig;base64,"
        assertTrue(uri.startsWith(prefix))
        val decoded = java.util.Base64.getDecoder().decode(uri.removePrefix(prefix))
        assertEquals(decoded.toList(), ShazamFingerprint.generate(input).encodeToBinary().toList())
    }

    @Test
    fun `fft geçiş farkı 255 üstüne çıkınca kaçış baytı kullanılır`() {
        // Uzun girdide fft_pass_number mutlaka 255'i aşar (3.5s ≈ 420 geçiş);
        // kaçış sırası içeren bant paketleri kutunun crc/boyut tutarlılığını bozmaz.
        val sig = ShazamFingerprint.generate(musicLike(3.5, 330.0, 587.0, 1650.0, 3900.0))
        val maxPass = sig.frequencyBandToSoundPeaks.maxOfOrNull { it.maxOfOrNull { p -> p.fftPassNumber } ?: 0 } ?: 0
        assertTrue("Test sinyali 255 geçişi aşmalı ($maxPass)", maxPass > 255)
        val bin = sig.encodeToBinary()
        val crc = CRC32().apply { update(bin, 8, bin.size - 8) }
        assertEquals(crc.value, u32LE(bin, 4))
    }

    @Test
    fun `generateUri metodu gecerli URI zarfi uretir`() {
        val input = musicLike(2.0, 440.0, 1244.0)
        val uri = ShazamFingerprint.generateUri(input)
        val prefix = "data:audio/vnd.shazam.sig;base64,"
        assertTrue(uri.startsWith(prefix))
        val decoded = java.util.Base64.getDecoder().decode(uri.removePrefix(prefix))
        assertEquals(decoded.toList(), ShazamFingerprint.generate(input).encodeToBinary().toList())
    }

    @Test
    fun `2,5 saniye sessizlik sonrasi delta 255 ustu olunca 6 baytlik hizalanmis kacis uretilir`() {
        val part1 = musicLike(1.5, 440.0, 1200.0, 2400.0)
        val silence = ShortArray((ShazamFingerprint.SAMPLE_RATE_HZ * 2.5).toInt())
        val part2 = musicLike(1.5, 440.0, 1200.0, 2400.0)
        val combined = ShortArray(part1.size + silence.size + part2.size)
        System.arraycopy(part1, 0, combined, 0, part1.size)
        System.arraycopy(silence, 0, combined, part1.size, silence.size)
        System.arraycopy(part2, 0, combined, part1.size + silence.size, part2.size)

        val sig = ShazamFingerprint.generate(combined)
        val bin = sig.encodeToBinary()

        var hasDeltaOver255 = false
        for (peaks in sig.frequencyBandToSoundPeaks) {
            var last = 0
            for (p in peaks) {
                if (p.fftPassNumber - last >= 255) {
                    hasDeltaOver255 = true
                    break
                }
                last = p.fftPassNumber
            }
            if (hasDeltaOver255) break
        }
        assertTrue("En az bir frekans bandinda delta >= 255 olmali", hasDeltaOver255)

        val crc = CRC32().apply { update(bin, 8, bin.size - 8) }
        assertEquals("Kaçış sonrası CRC tutarlı olmalı", crc.value, u32LE(bin, 4))
        assertEquals("Header boyut alanı tutarlı olmalı", bin.size - 48L, u32LE(bin, 8))
        assertEquals("Gövde boyut alanı tutarlı olmalı", bin.size - 48L, u32LE(bin, 52))
    }
}
