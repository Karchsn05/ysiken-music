package com.ysiken.music.data.recognition.shazam

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/**
 * Shazam parmak izi üretimi — SongRec (marin-m/SongRec, GPL-3.0) algoritmasının
 * ve Audile'nin Rust native portunun (AudileTeam/Audile, GPL-3.0) SAF KOTLIN
 * çevirisi; JNI/ek bağımlılık yok. Kişisel kullanım amaçlı.
 *
 * GİRİŞ: mono 16-bit 16 kHz PCM örnekleri (≥ ~2 sn, tipik kayıt 6-12 sn).
 * ÇIKIŞ: "data:audio/vnd.shazam.sig;base64,..." URI'si — discovery/v5 isteğinin
 * signature.uri alanına yazılır. Sunucuya YALNIZCA bu imza gider (sesin kendisi değil).
 *
 * Hattın özeti (referans: SongRec python-version/src/songrec/fingerprinting/algorithm.py):
 * 2048 örneklik ring buffer her 128 örnekte Hanning penceresiyle FFT'ye girer;
 * frekans+zaman alanında yayılan (spreading) tepelerden 250-5500 Hz arası dört
 * banda ayrılmış peak listeleri üretilir; encode aşamasında 48 baytlık başlık +
 * bant paketleri CRC-32 ile kutulanır.
 */
object ShazamFingerprint {

    const val SAMPLE_RATE_HZ = 16_000
    private const val WINDOW = 2048
    private const val HOP = 128
    private const val FFT_BINS = 1025 // 2048/2 + 1
    private const val RING_MASK = WINDOW - 1
    private const val SPREAD_RING = 256
    private const val SPREAD_RING_MASK = SPREAD_RING - 1
    private val FORMER_SPREAD_OFFSETS = intArrayOf(1, 3, 6)
    private val FREQUENCY_NEIGHBOR_OFFSETS = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
    private val TEMPORAL_NEIGHBOR_OFFSETS = intArrayOf(
        -53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249,
    )

    /**
     * numpy.hanning(2050)[1:-1] analitik karşılığı:
     * HANNING[k] = 0.5 * (1 - cos(2π·(k+1)/2049)), k = 0..2047.
     * (SongRec "leading/trailing zeroes omitted" notunun çözümü — 2052 satırlık
     * tabloyu kopyalamak yerine formülden üretilir; referans değerlerle doğrulandı.)
     */
    private val HANNING = FloatArray(WINDOW) { k ->
        (0.5 * (1.0 - cos(2.0 * PI * (k + 1) / 2049.0))).toFloat()
    }

    // FFT twiddle tabloları (radix-2, n=2048) — bir kez kurulur.
    private val BIT_REVERSAL = IntArray(WINDOW).also { rev ->
        var bits = 0
        while (1 shl bits < WINDOW) bits++
        for (i in 0 until WINDOW) {
            var x = i
            var r = 0
            repeat(bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            rev[i] = r
        }
    }
    private val COS_TABLE = FloatArray(WINDOW / 2) { i -> cos(2.0 * PI * i / WINDOW).toFloat() }
    private val SIN_TABLE = FloatArray(WINDOW / 2) { i -> sin(2.0 * PI * i / WINDOW).toFloat() }

    /**
     * Mono 16-bit 16 kHz örneklerden Shazam URI ("data:audio/vnd.shazam.sig;base64,...") üretir.
     * Native köprü (Rust SIMD) mevcutsa sıfır kopyalı yerel çekirdeği (<15 ms, sıfır GC) kullanır;
     * kütüphane yoksa veya hata oluşursa şeffafça saf Kotlin hattına döner.
     */
    fun generateUri(samples: ShortArray): String {
        if (com.ysiken.music.core.native.NativeBridge.isNativeAvailable) {
            val nativeUri = com.ysiken.music.core.native.NativeBridge.generateShazamSignature(samples)
            if (!nativeUri.isNullOrEmpty()) {
                return nativeUri
            }
        }
        return generate(samples).encodeToUri()
    }

    /**
     * Mono 16-bit 16 kHz örneklerden Shazam imzası üretir.
     * Girdi kısalığı sorun değil (kısa klipte daha az tepe çıkar); ~2 sn altı
     * tanıma şansını düşürür, çağıran taraf en az 5-6 sn toplamalı.
     */
    fun generate(samples: ShortArray): ShazamSignature {
        val ring = ShortArray(WINDOW)
        var ringIndex = 0
        val fftOutputs = Array(SPREAD_RING) { FloatArray(FFT_BINS) }
        val spreadOutputs = Array(SPREAD_RING) { FloatArray(FFT_BINS) }
        var fftIndex = 0
        var spreadIndex = 0
        var numSpreadFftsDone = 0

        val bands = Array(4) { mutableListOf<FrequencyPeak>() }
        val reordered = FloatArray(WINDOW)
        val fftReal = FloatArray(WINDOW)
        val fftImag = FloatArray(WINDOW)
        val spreadCopy = FloatArray(FFT_BINS)

        var position = 0
        while (position + HOP <= samples.size) {
            // 1) 128 örneği ring buffer'a yaz
            for (i in 0 until HOP) ring[(ringIndex + i) and RING_MASK] = samples[position + i]
            ringIndex = (ringIndex + HOP) and RING_MASK

            // 2) Yeniden sırala (en yeni veri sonda) + Hanning penceresi
            for (i in 0 until WINDOW) {
                reordered[i] = ring[(i + ringIndex) and RING_MASK] * HANNING[i]
            }

            // 3) FFT → güç spektrumu (1<<17 normalize, min clamp 1e-10)
            fftRealMagnitude(reordered, fftReal, fftImag, fftOutputs[fftIndex])
            fftIndex = (fftIndex + 1) and SPREAD_RING_MASK

            // 4) Tepe yayma: frekans alanı (pos..pos+2) + zaman alanı (1/3/6 geriye)
            val currentFft = fftOutputs[(fftIndex - 1) and SPREAD_RING_MASK]
            val currentSpread = spreadOutputs[spreadIndex]
            System.arraycopy(currentFft, 0, currentSpread, 0, FFT_BINS)
            for (p in 0..1022) {
                if (currentSpread[p + 1] > currentSpread[p]) currentSpread[p] = currentSpread[p + 1]
                if (currentSpread[p + 2] > currentSpread[p]) currentSpread[p] = currentSpread[p + 2]
            }
            System.arraycopy(currentSpread, 0, spreadCopy, 0, FFT_BINS)
            for (former in FORMER_SPREAD_OFFSETS) {
                val formerSpread = spreadOutputs[(spreadIndex - former) and SPREAD_RING_MASK]
                for (p in 0 until FFT_BINS) {
                    if (spreadCopy[p] > formerSpread[p]) formerSpread[p] = spreadCopy[p]
                }
            }
            spreadIndex = (spreadIndex + 1) and SPREAD_RING_MASK
            numSpreadFftsDone++

            // 5) Tepe tanıma (46. yaymadan itibaren)
            if (numSpreadFftsDone >= 46) {
                recognizePeaks(
                    fftOutputs[(fftIndex - 46) and SPREAD_RING_MASK],
                    spreadOutputs[(spreadIndex - 49) and SPREAD_RING_MASK],
                    spreadOutputs,
                    spreadIndex,
                    numSpreadFftsDone - 46,
                    bands,
                )
            }
            position += HOP
        }
        return ShazamSignature(
            sampleRateHz = SAMPLE_RATE_HZ,
            numberSamples = samples.size,
            frequencyBandToSoundPeaks = bands.asList(),
        )
    }

    private fun recognizePeaks(
        fftMinus46: FloatArray,
        fftMinus49: FloatArray,
        spread: Array<FloatArray>,
        spreadIndex: Int,
        fftPassNumber: Int,
        bands: Array<MutableList<FrequencyPeak>>,
    ) {
        for (bin in 10..1014) {
            val magnitude = fftMinus46[bin]
            if (magnitude < 1f / 64f || magnitude < fftMinus49[bin - 1]) continue

            // Frekans alanında yerel tepe (komşu offset'ler SongRec sözleşmesi)
            var maxNeighbor = 0f
            for (offset in FREQUENCY_NEIGHBOR_OFFSETS) {
                val v = fftMinus49[bin + offset]
                if (v > maxNeighbor) maxNeighbor = v
            }
            if (magnitude <= maxNeighbor) continue

            // Zaman alanında yerel tepe (diğer yayma tamponları)
            for (offset in TEMPORAL_NEIGHBOR_OFFSETS) {
                val v = spread[(spreadIndex + offset) and SPREAD_RING_MASK][bin - 1]
                if (v > maxNeighbor) maxNeighbor = v
            }
            if (magnitude <= maxNeighbor) continue

            val peakMagnitude = ln(max(magnitude, 1f / 64f)) * 1477.3f + 6144f
            val peakBefore = ln(max(fftMinus46[bin - 1], 1f / 64f)) * 1477.3f + 6144f
            val peakAfter = ln(max(fftMinus46[bin + 1], 1f / 64f)) * 1477.3f + 6144f

            val variation1 = peakMagnitude * 2f - peakBefore - peakAfter
            // Tepe eğriliği pozitif olmalı; 0/negatif bozuklukta çöp peak yazma
            // (referans assert ediyor, biz güvenli biçimde atlıyoruz).
            if (variation1 <= 0f) continue
            val variation2 = (peakAfter - peakBefore) * 32f / variation1

            val correctedBin = (bin * 64 + variation2.toInt()) and 0xFFFF
            val frequencyHz = correctedBin * (SAMPLE_RATE_HZ / 2.0 / 1024.0 / 64.0)

            val band = when (frequencyHz.toInt()) {
                in 250..519 -> 0
                in 520..1449 -> 1
                in 1450..3499 -> 2
                in 3500..5500 -> 3
                else -> continue
            }
            bands[band].add(
                FrequencyPeak(
                    fftPassNumber = fftPassNumber,
                    peakMagnitude = peakMagnitude.toInt(),
                    correctedPeakFrequencyBin = correctedBin,
                ),
            )
        }
    }

    /** Gerçek girişli radix-2 FFT (n=2048); güç spektrumu out[0..1024]'e yazılır. */
    private fun fftRealMagnitude(input: FloatArray, re: FloatArray, im: FloatArray, out: FloatArray) {
        val n = input.size
        for (i in 0 until n) {
            val j = BIT_REVERSAL[i]
            re[j] = input[i]
            im[j] = 0f
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = WINDOW / size
            for (start in 0 until n step size) {
                var tw = 0
                for (k in start until start + half) {
                    val c = COS_TABLE[tw]
                    val s = SIN_TABLE[tw]
                    tw += step
                    val tre = re[k + half] * c + im[k + half] * s
                    val tim = im[k + half] * c - re[k + half] * s
                    re[k + half] = re[k] - tre
                    im[k + half] = im[k] - tim
                    re[k] += tre
                    im[k] += tim
                }
            }
            size = size shl 1
        }
        for (k in 0 until FFT_BINS) {
            val p = (re[k] * re[k] + im[k] * im[k]) / (1 shl 17)
            out[k] = if (p < 1e-10f) 1e-10f else p
        }
    }
}

/** Bir Shazam tepe noktası (fft geçişi, log-büyüklük, düzeltilmiş frekans bin'i). */
data class FrequencyPeak(
    val fftPassNumber: Int,
    val peakMagnitude: Int,
    val correctedPeakFrequencyBin: Int,
)

/** Encode edilmemiş imza: örnek bilgisi + 4 frekans bandının tepe listeleri. */
class ShazamSignature(
    val sampleRateHz: Int,
    val numberSamples: Int,
    val frequencyBandToSoundPeaks: List<List<FrequencyPeak>>, // index = frekans bandı sırası
) {

    /**
     * RawSignatureHeader (48 bayt) + bant paketleri; crc32 (IEEE, [8..)) offset 4'e,
     * boyut alanları offset 8 ve 52'ye sonradan yazılır. Referans:
     * SongRec / Audile signature_format.rs ile birebir.
     */
    fun encodeToBinary(): ByteArray {
        val out = ByteArrayOutputStream(WINDOW * 4)
        fun u32(v: Long) {
            out.write((v and 0xFF).toInt())
            out.write((v shr 8 and 0xFF).toInt())
            out.write((v shr 16 and 0xFF).toInt())
            out.write((v shr 24 and 0xFF).toInt())
        }

        u32(0xcafe2580) // magic1
        u32(0)          // crc32 — sonda yazılır
        u32(0)          // size_minus_header — sonda yazılır
        u32(0x94119c00) // magic2
        u32(0); u32(0); u32(0) // void1
        val rateId = when (sampleRateHz) {
            8000 -> 1L
            11025 -> 2L
            16000 -> 3L
            32000 -> 4L
            44100 -> 5L
            48000 -> 6L
            else -> throw IllegalArgumentException("Desteklenmeyen örnek hızı: $sampleRateHz")
        }
        u32(rateId shl 27)
        u32(0); u32(0) // void2
        u32(numberSamples.toLong() + (sampleRateHz * 0.24f).toInt())
        u32((15L shl 19) + 0x40000)

        u32(0x40000000)
        u32(0) // size_minus_header — sonda yazılır

        frequencyBandToSoundPeaks.forEachIndexed { band, peaks ->
            if (peaks.isEmpty()) return@forEachIndexed
            val packet = ByteArrayOutputStream()
            var lastFftPass = 0
            for (peak in peaks) {
                require(peak.fftPassNumber >= lastFftPass) { "FFT geçiş sırası bozuldu" }
                val delta = peak.fftPassNumber - lastFftPass
                if (delta >= 255) {
                    packet.write(0xff)
                    val full = peak.fftPassNumber
                    packet.write(full and 0xFF)
                    packet.write(full shr 8 and 0xFF)
                    packet.write(full shr 16 and 0xFF)
                    packet.write(full shr 24 and 0xFF)
                    packet.write(0x00)
                } else {
                    packet.write(delta)
                }
                lastFftPass = peak.fftPassNumber
                packet.write(peak.peakMagnitude and 0xFF)
                packet.write(peak.peakMagnitude shr 8 and 0xFF)
                packet.write(peak.correctedPeakFrequencyBin and 0xFF)
                packet.write(peak.correctedPeakFrequencyBin shr 8 and 0xFF)
            }
            val bytes = packet.toByteArray()
            u32(0x60030040L + band)
            u32(bytes.size.toLong())
            out.write(bytes)
            repeat((4 - bytes.size % 4) % 4) { out.write(0) }
        }

        val bufferSize = out.size()
        val buffer = out.toByteArray()
        // Boyut alanlarını doldur (header içi offset 8; gövde içi offset 48+4)
        patchU32(buffer, 8, (bufferSize - 48).toLong())
        patchU32(buffer, 52, (bufferSize - 48).toLong())
        // crc32: ilk 8 bayt hariç her şey
        val crc = CRC32()
        crc.update(buffer, 8, buffer.size - 8)
        patchU32(buffer, 4, crc.value)
        return buffer
    }

    /** discovery/v5 isteğindeki signature.uri değeri. */
    fun encodeToUri(): String =
        DATA_URI_PREFIX + java.util.Base64.getEncoder().encodeToString(encodeToBinary())

    private fun patchU32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = (value shr 8 and 0xFF).toByte()
        buffer[offset + 2] = (value shr 16 and 0xFF).toByte()
        buffer[offset + 3] = (value shr 24 and 0xFF).toByte()
    }

    private companion object {
        const val DATA_URI_PREFIX = "data:audio/vnd.shazam.sig;base64,"
        const val WINDOW = 2048
    }
}
