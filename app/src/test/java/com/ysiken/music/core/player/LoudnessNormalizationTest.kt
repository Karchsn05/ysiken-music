package com.ysiken.music.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FIX-4/2: Loudness normalizasyonu sözleşme testleri.
 *
 * Kurallar:
 * 1. cache'te dB varsa beklenen gain uygulanır: gain = 10^(-loudnessDb / 20.0), [0.1f, 1.0f] aralığına kelepçelenir.
 * 2. dB yoksa (null) gain = 1.0f.
 * 3. Ayar kapalıysa gain = 1.0f.
 */
class LoudnessNormalizationTest {

    @Test
    fun `1 cache'te 0 dB varsa beklenen gain 1 nokta 0`() {
        val gain = calculateLoudnessGain(loudnessDb = 0.0, enabled = true)
        assertEquals(1.0f, gain, 0.001f)
    }

    @Test
    fun `2 cache'te pozitif dB varsa ses kisilir`() {
        // +6.0206 dB -> 10^(-6.0206/20) ≈ 0.5f
        val gain = calculateLoudnessGain(loudnessDb = 6.0206, enabled = true)
        assertEquals(0.5f, gain, 0.01f)
    }

    @Test
    fun `3 cache'te asiri yuksek dB varsa 0 nokta 1'e kelepcelenir`() {
        // +40 dB -> 10^(-2) = 0.01f, ama alt sinir 0.1f
        val gain = calculateLoudnessGain(loudnessDb = 40.0, enabled = true)
        assertEquals(0.1f, gain, 0.001f)
    }

    @Test
    fun `4 cache'te negatif dB varsa ses acilmaz 1 nokta 0 ile sinirlanir`() {
        // -6 dB -> 10^(6/20) ≈ 2.0f, ama ust sinir 1.0f (kirpilma onleme)
        val gain = calculateLoudnessGain(loudnessDb = -6.0, enabled = true)
        assertEquals(1.0f, gain, 0.001f)
    }

    @Test
    fun `5 loudnessDb null ise gain 1 nokta 0 doner`() {
        val gain = calculateLoudnessGain(loudnessDb = null, enabled = true)
        assertEquals(1.0f, gain, 0.001f)
    }

    @Test
    fun `6 ayar kapaliysa gain daima 1 nokta 0 doner`() {
        val gain = calculateLoudnessGain(loudnessDb = 10.0, enabled = false)
        assertEquals(1.0f, gain, 0.001f)
    }
}
