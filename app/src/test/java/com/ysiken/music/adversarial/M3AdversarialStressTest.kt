package com.ysiken.music.adversarial

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.ysiken.music.core.player.audio.EqBands
import com.ysiken.music.core.player.audio.EqPresetIds
import com.ysiken.music.core.player.audio.EqPresets
import com.ysiken.music.core.player.audio.EqSettings
import com.ysiken.music.core.player.audio.EqualizerAudioProcessor
import com.ysiken.music.data.hifi.ArchiveOrgRepository
import com.ysiken.music.data.importer.ImportPlatform
import com.ysiken.music.data.importer.PlaylistLinkParser
import com.ysiken.music.data.importer.SpotifyPlaylistFetcher
import com.ysiken.music.data.importer.VALID_PLAYLIST_REGEX
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.navigation.BottomTab
import com.ysiken.music.ui.navigation.Routes
import com.ysiken.music.util.TurkishDiacriticNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/**
 * Empirical Adversarial Challenger & Stress Test Suite for Milestone 3:
 *
 * 1. Feature 22: Turkish Diacritics Normalization & Local Search Robustness:
 *    - Exhaustive permutation stress of dotted/dotless I (İ, ı, I, i).
 *    - Unicode combining diacritical marks (NFD decomposed forms) vs NFC precomposed forms.
 *    - Loanword circumflexes (â, î, û), accented letters, punctuation, control chars, emojis.
 *    - Non-Turkish and non-Latin alphabets (Greek, Cyrillic, CJK, Arabic, German).
 *    - High-volume track list filtering stress without crashes or performance bottlenecks.
 *
 * 2. Feature 26: Audio DSP Equalizer Continuity & 5ms Smoothing:
 *    - Verification that live coefficient updates preserve biquad delay registers (z1, z2).
 *    - Extreme gain step stress (+12dB to -12dB) across 16-bit PCM and 32-bit float PCM.
 *    - Max sample-to-sample difference verification (|y[n] - y[n-1]|) bounded by 5ms linear smoothing.
 *    - Rapid coefficient sweep stress harness (100 rapid multi-band random gain updates across varied buffer chunks).
 *    - Resistance to corrupted audio streams (NaN, Inf, Denormals).
 *    - Dynamic sample rate scaling (8kHz to 192kHz) and Nyquist guard verification.
 *
 * 3. Feature 28 & 29: Route Argument Slash Sanitization & Backstack Navigation:
 *    - Adversarial route parameters (multiple slashes `///`, encoded slashes, query strings, fragments, spaces, non-ASCII).
 *    - Invariant: Exact segment count in generated routes (no route structure breakdown).
 *    - Lossless round-trip fidelity between `Routes.*Browse` and `Uri.decode` / `SavedStateHandle`.
 *    - Tab isolation invariants for root route destinations.
 *
 * 4. Feature 25: Playlist Regex Expansion & Scraper Robustness:
 *    - Boundaries for all prefixes (PL, RD, OLAK5uy_, LM, MPREb_, VL) with min/max length IDs.
 *    - Rejection of invalid prefixes, malformed IDs, spaces, injection characters.
 *    - Platform URL and URI parsing for YouTube, Spotify, Apple Music, and Deezer.
 *    - Attribute-agnostic scraper regex matching (Spotify __NEXT_DATA__).
 *    - Archive.org path segment safe percent-encoding preserving directory slashes.
 */
@RunWith(RobolectricTestRunner::class)
class M3AdversarialStressTest {

    // =========================================================================
    // 1. Feature 22: Turkish Diacritics Normalization & Search Stress Tests
    // =========================================================================

    @Test
    fun `feature 22 - exhaustive dotted and dotless I case permutations fold symmetrically`() {
        val trLocale = Locale("tr", "TR")
        val pairs = listOf(
            "IŞIK" to "isik",
            "ışık" to "isik",
            "İSİK" to "isik",
            "isik" to "isik",
            "ISIK" to "isik",
            "iŞık" to "isik",
            "Işİk" to "isik",
            "İSMAİL" to "ismail",
            "ismail" to "ismail",
            "ISMAIL" to "ismail",
            "ısmaıl" to "ismail",
            "İÇİMDEKİ" to "icimdeki",
            "içimdeki" to "icimdeki",
            "ICIMDEKI" to "icimdeki",
            "ıçımdekı" to "icimdeki",
            "KIRMIZI" to "kirmizi",
            "kırmızı" to "kirmizi",
            "kirmizi" to "kirmizi",
            "KİRMİZİ" to "kirmizi",
        )

        for ((input, expected) in pairs) {
            val normalized = TurkishDiacriticNormalizer.normalize(input, trLocale)
            assertEquals("Failed to fold '$input'", expected, normalized)
        }

        // Symmetric bidirectional matching
        val variants = listOf("IŞIK", "ışık", "İSİK", "isik", "ISIK", "iŞık", "Işİk")
        for (v1 in variants) {
            for (v2 in variants) {
                assertTrue("Variant '$v1' must match '$v2'", TurkishDiacriticNormalizer.matches(v1, v2))
                assertTrue("Variant '$v2' must match '$v1' (symmetric)", TurkishDiacriticNormalizer.matches(v2, v1))
            }
        }
    }

    @Test
    fun `feature 22 - unicode combining diacritics match precomposed and ASCII equivalents`() {
        // Decomposed (NFD) characters using combining marks:
        val nfdSWithCedilla = "s\u0327" // s + combining cedilla
        val nfdGWithBreve = "g\u0306"   // g + combining breve
        val nfdCWithCedilla = "c\u0327" // c + combining cedilla
        val nfdOWithDiaeresis = "o\u0308" // o + combining diaeresis
        val nfdUWithDiaeresis = "u\u0308" // u + combining diaeresis
        val nfdAWithCircumflex = "a\u0302" // a + combining circumflex
        val nfdIWithCircumflex = "i\u0302" // i + combining circumflex
        val nfdUWithCircumflex = "u\u0302" // u + combining circumflex
        val nfdIDotAbove = "i\u0307" // i + combining dot above

        assertEquals("s", TurkishDiacriticNormalizer.normalize(nfdSWithCedilla))
        assertEquals("g", TurkishDiacriticNormalizer.normalize(nfdGWithBreve))
        assertEquals("c", TurkishDiacriticNormalizer.normalize(nfdCWithCedilla))
        assertEquals("o", TurkishDiacriticNormalizer.normalize(nfdOWithDiaeresis))
        assertEquals("u", TurkishDiacriticNormalizer.normalize(nfdUWithDiaeresis))
        assertEquals("a", TurkishDiacriticNormalizer.normalize(nfdAWithCircumflex))
        assertEquals("i", TurkishDiacriticNormalizer.normalize(nfdIWithCircumflex))
        assertEquals("u", TurkishDiacriticNormalizer.normalize(nfdUWithCircumflex))
        assertEquals("i", TurkishDiacriticNormalizer.normalize(nfdIDotAbove))

        // Precomposed vs decomposed match
        assertTrue(TurkishDiacriticNormalizer.matches("şarkı", nfdSWithCedilla))
        assertTrue(TurkishDiacriticNormalizer.matches("güneş", nfdGWithBreve))
        assertTrue(TurkishDiacriticNormalizer.matches("çiçek", nfdCWithCedilla))
        assertTrue(TurkishDiacriticNormalizer.matches("özgür", nfdOWithDiaeresis))
        assertTrue(TurkishDiacriticNormalizer.matches("rüzgar", nfdUWithDiaeresis))
        assertTrue(TurkishDiacriticNormalizer.matches("rüzgâr", nfdAWithCircumflex))

        // Multi-combining marks on single base
        val multiCombining = "e\u0300\u0301\u0302"
        assertEquals("e", TurkishDiacriticNormalizer.normalize(multiCombining))

        // Standalone orphan combining marks must not crash
        val orphanMarks = "\u0300\u0301\u0302\u0327"
        assertEquals("", TurkishDiacriticNormalizer.normalize(orphanMarks))
    }

    @Test
    fun `feature 22 - loanword circumflex vowels fold to plain vowels`() {
        val loanwords = listOf(
            "Rüzgâr" to "ruzgar",
            "RÜZGÂR" to "ruzgar",
            "Hâlük" to "haluk",
            "HÂLÜK" to "haluk",
            "Millî" to "milli",
            "MİLLÎ" to "milli",
            "Sükût" to "sukut",
            "SÜKÛT" to "sukut",
            "Tarihî" to "tarihi",
            "TARİHÎ" to "tarihi",
            "Kâzım" to "kazim",
            "KÂZIM" to "kazim",
        )

        for ((input, expected) in loanwords) {
            assertEquals("Failed to fold loanword '$input'", expected, TurkishDiacriticNormalizer.normalize(input))
            assertTrue(TurkishDiacriticNormalizer.matches(input, expected))
            assertTrue(TurkishDiacriticNormalizer.matches(expected, input))
        }
    }

    @Test
    fun `feature 22 - adversarial strings nulls whitespace punctuation non-Latin and emojis`() {
        // Null and empty strings
        assertEquals("", TurkishDiacriticNormalizer.normalize(null))
        assertEquals("", TurkishDiacriticNormalizer.normalize(""))
        assertFalse(TurkishDiacriticNormalizer.matches(null, null))
        assertFalse(TurkishDiacriticNormalizer.matches(null, "query"))
        assertFalse(TurkishDiacriticNormalizer.matches("source", null))
        assertFalse(TurkishDiacriticNormalizer.matches("", ""))

        // Whitespace & control characters
        assertEquals("   ", TurkishDiacriticNormalizer.normalize("   "))
        assertEquals("\t\n\r", TurkishDiacriticNormalizer.normalize("\t\n\r"))
        assertEquals("\u0000", TurkishDiacriticNormalizer.normalize("\u0000"))

        // Punctuation and special ASCII symbols preserved as lowercase
        assertEquals("ac/dc - back in black!", TurkishDiacriticNormalizer.normalize("AC/DC - Back In Black!"))
        assertEquals("test@example.com #1 (live)", TurkishDiacriticNormalizer.normalize("Test@Example.Com #1 (Live)"))

        // Emojis
        val emojiString = "🎵 Şarkı 🔥 Duman 🎸"
        val normalizedEmoji = TurkishDiacriticNormalizer.normalize(emojiString)
        assertEquals("🎵 sarki 🔥 duman 🎸", normalizedEmoji)
        assertTrue(TurkishDiacriticNormalizer.matches(emojiString, "sarki"))
        assertTrue(TurkishDiacriticNormalizer.matches(emojiString, "DUMAN"))

        // Non-Latin alphabets: Cyrillic, Greek, CJK, Arabic
        val cyrillic = "Кино - Группа Крови"
        assertEquals("кино - группа крови", TurkishDiacriticNormalizer.normalize(cyrillic))

        val cjk = "坂本龍一 - Merry Christmas Mr. Lawrence"
        assertEquals("坂本龍一 - merry christmas mr. lawrence", TurkishDiacriticNormalizer.normalize(cjk))

        val arabic = "فيروز - كيفك انت"
        assertEquals("فيروز - كيفك انت", TurkishDiacriticNormalizer.normalize(arabic))

        // German sharp S preserves lowercase sharp S
        val german = "Straße"
        assertEquals("straße", TurkishDiacriticNormalizer.normalize(german))
        assertTrue(TurkishDiacriticNormalizer.matches("Straße", "straße"))

        // Massive stress string (100,000 chars)
        val sb = java.lang.StringBuilder()
        repeat(5000) { sb.append("Şarkı İçin Güneşli Günler; ") }
        val largeString = sb.toString()
        val normalizedLarge = TurkishDiacriticNormalizer.normalize(largeString)
        assertTrue("Large string must fold properly", normalizedLarge.startsWith("sarki icin gunesli gunler;"))
        assertTrue("Length preserved or stripped appropriately", normalizedLarge.length <= largeString.length)
    }

    @Test
    fun `feature 22 - high volume track filtering stress across title artist and album`() {
        val rnd = Random(42)
        val titles = listOf("Işık", "Güneş", "Barış", "Çiçek", "Şebnem", "Dönence", "Yağmur", "Özgürlük", "Rüzgâr")
        val artists = listOf("İsmail YK", "Barış Manço", "Gülşen", "Sezen Aksu", "Şebnem Ferah", "Çetin Tekindor")
        val albums = listOf("Işık Doğudan Yükselir", "Bangır Bangır", "Sözüm Meclisten Dışarı", "Kadın", "Gülpembe")

        val catalog = (1..500).map { i ->
            Song(
                videoId = "vid_$i",
                title = "${titles[rnd.nextInt(titles.size)]} #$i",
                artist = artists[rnd.nextInt(artists.size)],
                albumName = albums[rnd.nextInt(albums.size)],
            )
        }

        // Test filtering across diacritic variants
        val queries = listOf("isik", "IŞIK", "baris", "BARIŞ", "gulsen", "GÜLŞEN", "sebnem", "ŞEBNEM", "ozgurluk", "ruzgar")
        for (q in queries) {
            val matched = catalog.filter { s ->
                TurkishDiacriticNormalizer.matches(s.title, q) ||
                    TurkishDiacriticNormalizer.matches(s.artist, q) ||
                    TurkishDiacriticNormalizer.matches(s.albumName, q)
            }
            assertTrue("Query '$q' should match relevant catalog entries", matched.isNotEmpty())
            for (m in matched) {
                val matchesAny = TurkishDiacriticNormalizer.matches(m.title, q) ||
                    TurkishDiacriticNormalizer.matches(m.artist, q) ||
                    TurkishDiacriticNormalizer.matches(m.albumName, q)
                assertTrue("Matched item must actually contain query '$q'", matchesAny)
            }
        }
    }

    // =========================================================================
    // 2. Feature 26: Audio DSP Equalizer Continuity & 5ms Smoothing Stress Tests
    // =========================================================================

    @Test
    fun `feature 26 - live coefficient changes preserve delay registers without abrupt clearing`() {
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val processor = EqualizerAudioProcessor()
        processor.configure(format)
        processor.flush()

        // Configure bass boost (+12dB)
        val boostGains = List(EqBands.COUNT) { if (it < 3) 12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = boostGains))

        // Feed steady 16-bit sinusoidal signal (480 frames = 10ms)
        val input = ByteBuffer.allocateDirect(480 * 2 * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until 480) {
            val sample = (kotlin.math.sin(2.0 * kotlin.math.PI * 100.0 * i / 48000.0) * 20000.0).toInt().toShort()
            input.putShort(sample)
            input.putShort(sample)
        }
        input.flip()
        processor.queueInput(input)
        processor.output // drain

        // Verify delay registers (z1, z2) are energized
        var energizedStates = 0
        for (ch in processor.states) {
            for (st in ch) {
                if (abs(st.z1) > 1e-6f || abs(st.z2) > 1e-6f) {
                    energizedStates++
                }
            }
        }
        assertTrue("Filter states must be non-zero after audio input: energized=$energizedStates", energizedStates > 0)

        // Live coefficient adjustment to heavy cut (-12dB)
        val cutGains = List(EqBands.COUNT) { if (it < 3) -12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = cutGains))

        // Feed silence (0s)
        val silence = ByteBuffer.allocateDirect(480 * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(480 * 2) { silence.putShort(0) }
        silence.flip()
        processor.queueInput(silence)

        // Registers must NOT have been wiped to 0; filter must decay naturally
        val output = processor.output
        var nonZeroCount = 0
        while (output.hasRemaining()) {
            if (output.short != 0.toShort()) {
                nonZeroCount++
            }
        }
        assertTrue("Filter must decay naturally due to preserved delay registers (no pop/clicks)", nonZeroCount > 0)

        // Delay registers must still have residual energy
        var residualStates = 0
        for (ch in processor.states) {
            for (st in ch) {
                if (abs(st.z1) > 1e-6f || abs(st.z2) > 1e-6f) {
                    residualStates++
                }
            }
        }
        assertTrue("Filter states must retain residual energy (not zeroed)", residualStates > 0)
    }

    @Test
    fun `feature 26 - extreme gain step plus12dB to minus12dB continuity in 16bit PCM`() {
        val sampleRate = 48000
        val format = AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT)
        val processor = EqualizerAudioProcessor()
        processor.configure(format)
        processor.flush()

        // Start with +12dB on 1kHz band
        val gainsPlus12 = List(EqBands.COUNT) { if (it == 4) 12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = gainsPlus12))

        // Prime the processor with steady 1kHz sine wave
        val chunkSize = 48 // 1ms chunks
        val chunkBytes = chunkSize * 2 * 2
        for (c in 0 until 10) {
            val buf = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            for (i in 0 until chunkSize) {
                val frameIdx = c * chunkSize + i
                val sample = (kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * frameIdx / sampleRate) * 15000.0).toInt().toShort()
                buf.putShort(sample)
                buf.putShort(sample)
            }
            buf.flip()
            processor.queueInput(buf)
            processor.output // drain
        }

        // Live extreme step: +12dB to -12dB (24dB total delta on 1kHz peaking band)
        val gainsMinus12 = List(EqBands.COUNT) { if (it == 4) -12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = gainsMinus12))

        // Process 10ms of audio across the 5ms smoothing ramp
        var maxDelta = 0
        var previousL = 0
        var totalFramesProcessed = 0

        for (c in 10 until 20) {
            val buf = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            for (i in 0 until chunkSize) {
                val frameIdx = c * chunkSize + i
                val sample = (kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * frameIdx / sampleRate) * 15000.0).toInt().toShort()
                buf.putShort(sample)
                buf.putShort(sample)
            }
            buf.flip()
            processor.queueInput(buf)
            val out = processor.output
            while (out.hasRemaining()) {
                val sL = out.short.toInt()
                val sR = out.short.toInt()
                if (totalFramesProcessed > 0) {
                    val delta = abs(sL - previousL)
                    if (delta > maxDelta) maxDelta = delta
                }
                previousL = sL
                totalFramesProcessed++
            }
        }

        assertEquals(480, totalFramesProcessed)
        // With 5ms linear smoothing (240 frames), max sample-to-sample delta remains smooth (< 3500)
        assertTrue("Max sample-to-sample delta ($maxDelta) must not exhibit step discontinuities (< 3500)", maxDelta < 3500)
    }

    @Test
    fun `feature 26 - extreme gain step plus12dB to minus12dB continuity in 32bit float PCM`() {
        val sampleRate = 48000
        val formatFloat = AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT)
        val processor = EqualizerAudioProcessor()
        processor.configure(formatFloat)
        processor.flush()

        // Start with +12dB on 1kHz band
        val gainsPlus12 = List(EqBands.COUNT) { if (it == 4) 12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = gainsPlus12))

        val chunkSize = 48
        val chunkBytes = chunkSize * 2 * 4

        // Prime the processor with 0.5f constant signal
        for (c in 0 until 5) {
            val buf = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            repeat(chunkSize * 2) { buf.putFloat(0.5f) }
            buf.flip()
            processor.queueInput(buf)
            processor.output // drain
        }

        // Live extreme step: +12dB to -12dB
        val gainsMinus12 = List(EqBands.COUNT) { if (it == 4) -12f else 0f }
        processor.update(EqSettings(enabled = true, bandGainsDb = gainsMinus12))

        var maxFloatDelta = 0f
        var previousL = 0.5f
        var totalFramesProcessed = 0

        for (c in 5 until 15) {
            val buf = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            repeat(chunkSize * 2) { buf.putFloat(0.5f) }
            buf.flip()
            processor.queueInput(buf)
            val out = processor.output
            while (out.hasRemaining()) {
                val sL = out.float
                val sR = out.float
                assertTrue("Output sample must be finite", sL.isFinite() && sR.isFinite())
                assertTrue("Output sample must be within [-1, 1]", sL in -1f..1f && sR in -1f..1f)

                if (totalFramesProcessed > 0) {
                    val delta = abs(sL - previousL)
                    if (delta > maxFloatDelta) maxFloatDelta = delta
                }
                previousL = sL
                totalFramesProcessed++
            }
        }

        assertEquals(480, totalFramesProcessed)
        // With 5ms linear smoothing across 240 frames, sample-to-sample float delta is smooth (< 0.10f)
        assertTrue("Max float delta ($maxFloatDelta) must be smooth (< 0.10f)", maxFloatDelta < 0.10f)
    }

    @Test
    fun `feature 26 - rapid multi-band random gain sweep stress harness`() {
        val sampleRate = 48000
        val formatFloat = AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT)
        val processor = EqualizerAudioProcessor()
        processor.configure(formatFloat)
        processor.flush()

        val rnd = Random(1337)
        val bufferSizes = listOf(16, 32, 64, 128, 256, 384, 512)

        // 100 rapid multi-band gain updates simulating manic slider interactions
        for (step in 0 until 100) {
            val randomGains = List(EqBands.COUNT) { (rnd.nextFloat() * 24f) - 12f }
            val randomPreamp = (rnd.nextFloat() * 6f) - 6f
            processor.update(EqSettings(enabled = true, bandGainsDb = randomGains, preampDb = randomPreamp))

            val frames = bufferSizes[rnd.nextInt(bufferSizes.size)]
            val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
            for (f in 0 until frames) {
                val signal = (rnd.nextFloat() * 1.6f) - 0.8f
                buf.putFloat(signal)
                buf.putFloat(signal)
            }
            buf.flip()

            processor.queueInput(buf)
            val out = processor.output

            while (out.hasRemaining()) {
                val fL = out.float
                val fR = out.float
                assertFalse("Sample L must not be NaN at step $step", fL.isNaN())
                assertFalse("Sample L must not be Infinite at step $step", fL.isInfinite())
                assertFalse("Sample R must not be NaN at step $step", fR.isNaN())
                assertFalse("Sample R must not be Infinite at step $step", fR.isInfinite())
                assertTrue("Sample L must be clamped in [-1.0, 1.0]", fL in -1.0f..1.0f)
                assertTrue("Sample R must be clamped in [-1.0, 1.0]", fR in -1.0f..1.0f)
            }
        }
    }

    @Test
    fun `feature 26 - corrupted audio input resistance nan inf denormals and spikes`() {
        val formatFloat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        val processor = EqualizerAudioProcessor()
        processor.configure(formatFloat)
        processor.flush()
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.BASS))

        val maliciousSamples = floatArrayOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            1e30f,
            -1e30f,
            1e-38f, // denormal
            -0.0f,
            2.0f,
            -2.0f
        )

        val buf = ByteBuffer.allocateDirect(maliciousSamples.size * 2 * 4).order(ByteOrder.nativeOrder())
        for (s in maliciousSamples) {
            buf.putFloat(s)
            buf.putFloat(s)
        }
        buf.flip()

        // Must not crash or propagate NaNs
        processor.queueInput(buf)
        val out = processor.output
        while (out.hasRemaining()) {
            val fL = out.float
            val fR = out.float
            assertFalse("Sanitization must eliminate NaN", fL.isNaN() || fR.isNaN())
            assertFalse("Sanitization must eliminate Infinity", fL.isInfinite() || fR.isInfinite())
            assertTrue("Output must stay bounded in [-1.0, 1.0]", fL in -1.0f..1.0f && fR in -1.0f..1.0f)
        }
    }

    @Test
    fun `feature 26 - dynamic sample rate adaptations from 8kHz to 192kHz`() {
        val rates = listOf(8000, 11025, 22050, 44100, 48000, 88200, 96000, 192000)
        for (sr in rates) {
            val processor = EqualizerAudioProcessor()
            val format = AudioFormat(sr, 2, C.ENCODING_PCM_FLOAT)
            processor.configure(format)
            processor.flush()

            // Update with heavy gains
            val gains = List(EqBands.COUNT) { 6f }
            processor.update(EqSettings(enabled = true, bandGainsDb = gains))

            val frames = (sr * 0.005f).toInt().coerceAtLeast(1)
            val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
            repeat(frames * 2) { buf.putFloat(0.25f) }
            buf.flip()

            processor.queueInput(buf)
            val out = processor.output
            assertEquals(frames * 2 * 4, out.remaining())
            while (out.hasRemaining()) {
                val s = out.float
                assertTrue("Sample at sr=$sr must be finite and bounded", s.isFinite() && s in -1.0f..1.0f)
            }
        }
    }

    // =========================================================================
    // 3. Feature 28 & 29: Route Argument Slash Sanitization & Backstack Tests
    // =========================================================================

    @Test
    fun `feature 28 - arbitrary slash counts and hostile route parameters encode without breaking route segment structure`() {
        val adversarialInputs = listOf(
            "AC/DC",
            "A/B/C",
            "///",
            "//",
            "/",
            "/leading/slash",
            "trailing/slash/",
            "/both/ends/",
            "//multiple//double//slashes//",
            "artist/with%20encoded/slash",
            "Artist?name=Foo&bar=1#fragment",
            "Artist + Band = Awesome",
            "100% Metal: Heavy & Raw; 1980",
            "50% Off / Half Price",
            "Line1\nLine2\tTab",
            "Null\u0000Byte",
            "Barış Manço / Kurtalan Ekspres",
            "Gülşen / Bangır Bangır",
            "🎵 / 🎸 / ⚡",
            "",
            "   ",
            "SingleWord",
            "a".repeat(256), // long parameter
        )

        for (input in adversarialInputs) {
            val homeRoute = Routes.homeBrowse(input)
            val searchRoute = Routes.searchBrowse(input)
            val libraryRoute = Routes.libraryBrowse(input)
            val graphRoute = Routes.browseIn(Routes.HOME_GRAPH, input)

            // Invariant 1: Routes MUST have exactly 3 slash-delimited segments:
            // ["home", "browse", "{encodedParam}"]
            val homeSegments = homeRoute.split('/')
            assertEquals("Route '$homeRoute' for input '$input' must have exactly 3 segments", 3, homeSegments.size)
            assertEquals("home", homeSegments[0])
            assertEquals("browse", homeSegments[1])

            val searchSegments = searchRoute.split('/')
            assertEquals("Route '$searchRoute' for input '$input' must have exactly 3 segments", 3, searchSegments.size)
            assertEquals("search", searchSegments[0])
            assertEquals("browse", searchSegments[1])

            val libSegments = libraryRoute.split('/')
            assertEquals("Route '$libraryRoute' for input '$input' must have exactly 3 segments", 3, libSegments.size)
            assertEquals("library", libSegments[0])
            assertEquals("browse", libSegments[1])

            assertEquals(homeRoute, graphRoute)

            // Invariant 2: Parameter portion must not contain raw forward slashes
            val rawParam = homeRoute.substringAfter("home/browse/")
            assertFalse("Parameter segment '$rawParam' must not contain raw '/'", rawParam.contains('/'))

            // Invariant 3: Lossless decode round-trip via Uri.decode
            val decoded = Uri.decode(rawParam)
            assertEquals("Lossless roundtrip failed for '$input'", input, decoded)

            // Invariant 4: SavedStateHandle unescaping simulation in ViewModel
            val handle = SavedStateHandle(mapOf("browseId" to rawParam))
            val vmDecoded = Uri.decode(handle.get<String>("browseId").orEmpty())
            assertEquals("ViewModel SavedStateHandle decode failed for '$input'", input, vmDecoded)
        }
    }

    @Test
    fun `feature 29 - tab isolation invariants mapping and subroute root protection`() {
        // Tab root route constants
        assertEquals("home", BottomTab.Discover.route)
        assertEquals("search", BottomTab.Search.route)
        assertEquals("library", BottomTab.Library.route)

        // Subroutes for each tab must retain the respective owning tab
        val discoverSubroutes = listOf(
            Routes.HOME_SETTINGS,
            Routes.HOME_CACHE,
            Routes.HOME_HIFI,
            Routes.HOME_EQ,
            Routes.homeBrowse("AC/DC"),
            Routes.homeBrowse("///"),
        )
        for (r in discoverSubroutes) {
            assertEquals("Subroute '$r' must resolve to Discover", BottomTab.Discover, com.ysiken.music.ui.navigation.selectedBottomTab(r))
        }

        val searchSubroutes = listOf(
            Routes.SEARCH_SETTINGS,
            Routes.SEARCH_CACHE,
            Routes.SEARCH_HIFI,
            Routes.SEARCH_EQ,
            Routes.searchBrowse("AC/DC"),
        )
        for (r in searchSubroutes) {
            assertEquals("Subroute '$r' must resolve to Search", BottomTab.Search, com.ysiken.music.ui.navigation.selectedBottomTab(r))
        }

        val librarySubroutes = listOf(
            Routes.LIBRARY_SETTINGS,
            Routes.LIBRARY_CACHE,
            Routes.LIBRARY_HIFI,
            Routes.LIBRARY_EQ,
            Routes.libraryBrowse("AC/DC"),
            Routes.libraryPlaylist(123),
        )
        for (r in librarySubroutes) {
            assertEquals("Subroute '$r' must resolve to Library", BottomTab.Library, com.ysiken.music.ui.navigation.selectedBottomTab(r))
        }
    }

    // =========================================================================
    // 4. Feature 25: Playlist Regex Expansion & Scraper Robustness Stress Tests
    // =========================================================================

    @Test
    fun `feature 25 - valid playlist prefixes boundary and stress testing`() {
        val validIds = listOf(
            // PL prefix
            "PL1",
            "PL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc",
            "PL-123_abc",
            "PL" + "a".repeat(200),
            // RD prefix (mix & radio)
            "RD",
            "RDMM",
            "RDAMVMk12345",
            "RDCLAK5uy_kZ8YV9_12345",
            "RD-1234_xyz",
            // OLAK5uy_ prefix (auto-generated album playlist)
            "OLAK5uy",
            "OLAK5uy_",
            "OLAK5uy_kZ8YV9_xYzA1234567890",
            // LM prefix (Liked Music)
            "LM",
            // MPREb_ prefix (single/album browse ID)
            "MPREb_1",
            "MPREb_abcdef123",
            "MPREb_" + "x".repeat(100),
            // VL prefix
            "VL1",
            "VLPL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc",
            "VLRDMM",
            "VLOLAK5uy_kZ8YV9_12345",
            "VLLM",
            "VLMPREb_abcdef123",
        )

        for (id in validIds) {
            assertTrue("ID '$id' must match VALID_PLAYLIST_REGEX", VALID_PLAYLIST_REGEX.matches(id))
            assertTrue("ID '$id' must be accepted by PlaylistLinkParser.isValidPlaylistId", PlaylistLinkParser.isValidPlaylistId(id))
        }

        // Invalid / Malformed IDs
        val invalidIds = listOf(
            "",
            "   ",
            "PL", // Bare PL without suffix is not allowed by PL[\w-]+
            "MPREb_", // Bare MPREb_ without suffix is not allowed by MPREb_[\w-]+
            "VL", // Bare VL without suffix is not allowed by (?:VL)?(PL...|VL[\w-]+)
            "INVALID_123",
            "XX12345",
            "SPOTIFY_123",
            "PL 123", // Space not allowed
            "PL/123", // Slash not allowed
            "PL?123", // Question mark not allowed
            "PL#123", // Hash not allowed
            "PL!123", // Exclamation not allowed
            "javascript:alert(1)",
            "12345678", // Numeric only without prefix
        )

        for (id in invalidIds) {
            assertFalse("Invalid ID '$id' must NOT match VALID_PLAYLIST_REGEX", VALID_PLAYLIST_REGEX.matches(id))
            assertFalse("Invalid ID '$id' must NOT be accepted by PlaylistLinkParser.isValidPlaylistId", PlaylistLinkParser.isValidPlaylistId(id))
        }
    }

    @Test
    fun `feature 25 - playlist link parser URL and URI scheme handling`() {
        // YouTube URLs
        val ytParsed = PlaylistLinkParser.parse("https://music.youtube.com/playlist?list=PL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc")
        assertTrue(ytParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.YOUTUBE, (ytParsed as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("PL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc", ytParsed.id)

        // YouTube RD radio mix
        val rdParsed = PlaylistLinkParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDMM")
        assertTrue(rdParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("RDMM", (rdParsed as PlaylistLinkParser.Parsed.Playlist).id)

        // YouTube VL prefixed URL
        val vlParsed = PlaylistLinkParser.parse("https://music.youtube.com/playlist?list=VLPL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc")
        assertTrue(vlParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("PL4fGSI1pDJn6O1LS0XSdF3RyAr0VOAbc", (vlParsed as PlaylistLinkParser.Parsed.Playlist).id)

        // Spotify HTTPS
        val spParsed = PlaylistLinkParser.parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abcd1234")
        assertTrue(spParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.SPOTIFY, (spParsed as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", spParsed.id)

        // Spotify URI
        val spUri = PlaylistLinkParser.parse("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")
        assertTrue(spUri is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", (spUri as PlaylistLinkParser.Parsed.Playlist).id)

        // Apple Music
        val appleParsed = PlaylistLinkParser.parse("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb")
        assertTrue(appleParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.APPLE_MUSIC, (appleParsed as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("pl.f4d106fed2bd41149aaacabb233eb5eb", appleParsed.id)

        // Deezer
        val deezerParsed = PlaylistLinkParser.parse("https://www.deezer.com/playlist/123456789")
        assertTrue(deezerParsed is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.DEEZER, (deezerParsed as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("123456789", deezerParsed.id)

        // Malformed / unsupported URLs
        assertEquals(PlaylistLinkParser.Parsed.Unsupported, PlaylistLinkParser.parse("https://evil.com/playlist?list=PL12345"))
        assertEquals(PlaylistLinkParser.Parsed.Unsupported, PlaylistLinkParser.parse("not_a_valid_link"))
        assertEquals(PlaylistLinkParser.Parsed.Unsupported, PlaylistLinkParser.parse(""))
    }

    @Test
    fun `feature 25 - attribute-order-agnostic spotify regex matching`() {
        val payloads = listOf(
            """<script id="__NEXT_DATA__" type="application/json">{"props":{"sample":1}}</script>""",
            """<script type="application/json" id="__NEXT_DATA__">{"props":{"sample":2}}</script>""",
            """<script data-n-head="ssr" id='__NEXT_DATA__' async>{"props":{"sample":3}}</script>""",
            """<script class="header-data" id  =  "__NEXT_DATA__" type='text/json'>{"props":{"sample":4}}</script>""",
            """<script id="__NEXT_DATA__">
                {
                    "props": {
                        "nested": true
                    }
                }
            </script>""",
        )

        for (html in payloads) {
            val match = SpotifyPlaylistFetcher.SPOTIFY_DATA_REGEX.find(html)
            assertTrue("Regex must match: $html", match != null)
            val extractedJson = match!!.groupValues[1].trim()
            assertTrue("Extracted payload must contain props", extractedJson.contains("props"))
        }
    }

    @Test
    fun `feature 25 - archive org path segment safe encoding preserves slashes`() {
        val testPaths = listOf(
            "CD 1/01. Track (2024) [FLAC].flac" to "CD%201/01.%20Track%20(2024)%20%5BFLAC%5D.flac",
            "/nested/dir/song with spaces.mp3" to "nested/dir/song%20with%20spaces.mp3",
            "SingleFile.wav" to "SingleFile.wav",
            "Disk 1/Live! at Wembley (1986)/01. Intro~.flac" to "Disk%201/Live!%20at%20Wembley%20(1986)/01.%20Intro~.flac",
        )

        for ((input, expected) in testPaths) {
            val encoded = ArchiveOrgRepository.encodePathSegments(input)
            assertEquals("Failed encoding for '$input'", expected, encoded)
            // Critical check: Slashes must NOT be encoded as %2F
            assertFalse("Path separators must not be converted to %2F in '$encoded'", encoded.contains("%2F"))
        }
    }
}
