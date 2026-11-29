package com.ysiken.music.core.player.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

object EqGainCalculator {

    /**
     * Calculates the frequency response in dB for a single peaking biquad at [frequencyHz].
     */
    fun biquadResponseDb(
        frequencyHz: Float,
        sampleRate: Int,
        centerHz: Float,
        gainDb: Float,
        q: Float = EqBands.Q,
    ): Float {
        if (gainDb == 0f || sampleRate <= 0 || frequencyHz <= 0f) return 0f
        if (centerHz >= sampleRate * 0.45f) return 0f

        val coeffs = BiquadCoefficients.peaking(sampleRate, centerHz, gainDb, q)
        val w = 2.0 * PI * frequencyHz.toDouble() / sampleRate.toDouble()
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numReal = coeffs.b0.toDouble() + coeffs.b1.toDouble() * cosW + coeffs.b2.toDouble() * cos2W
        val numImag = -coeffs.b1.toDouble() * sinW - coeffs.b2.toDouble() * sin2W

        val denReal = 1.0 + coeffs.a1.toDouble() * cosW + coeffs.a2.toDouble() * cos2W
        val denImag = -coeffs.a1.toDouble() * sinW - coeffs.a2.toDouble() * sin2W

        val numMagSq = numReal * numReal + numImag * numImag
        val denMagSq = denReal * denReal + denImag * denImag
        if (denMagSq <= 0.0 || numMagSq <= 0.0) return 0f

        val response = 10.0 * log10(numMagSq / denMagSq)
        return if (response.isFinite()) response.toFloat() else 0f
    }

    /**
     * Calculates the total combined frequency response in dB of all 10 bands at [frequencyHz].
     */
    fun cascadeResponseDb(
        frequencyHz: Float,
        bandGainsDb: List<Float>,
        sampleRate: Int,
    ): Float {
        if (bandGainsDb.all { !it.isFinite() || it == 0f } || sampleRate <= 0) return 0f
        var totalDb = 0f
        val count = minOf(bandGainsDb.size, EqBands.COUNT)
        for (i in 0 until count) {
            val gain = bandGainsDb[i].takeIf(Float::isFinite) ?: 0f
            if (gain != 0f) {
                totalDb += biquadResponseDb(
                    frequencyHz = frequencyHz,
                    sampleRate = sampleRate,
                    centerHz = EqBands.CENTER_HZ[i].toFloat(),
                    gainDb = gain,
                )
            }
        }
        return totalDb
    }

    /**
     * Finds the maximum peak gain (in dB) across the audible spectrum (20 Hz - 20 kHz).
     */
    fun peakGainDb(
        bandGainsDb: List<Float>,
        sampleRate: Int,
        steps: Int = 128,
    ): Float {
        if (bandGainsDb.all { !it.isFinite() || it <= 0f } || sampleRate <= 0) return 0f

        val maxFreq = minOf(20_000f, sampleRate * 0.45f)
        val minFreq = 20f
        if (maxFreq <= minFreq) return 0f

        var maxDb = 0f
        val logRatio = log10(maxFreq / minFreq)
        val sampleCount = maxOf(steps, 2)

        for (step in 0 until sampleCount) {
            val fraction = step.toFloat() / (sampleCount - 1)
            val freq = minFreq * 10f.pow(fraction * logRatio)
            val db = cascadeResponseDb(freq, bandGainsDb, sampleRate)
            if (db > maxDb) {
                maxDb = db
            }
        }
        return maxDb
    }

    /**
     * Calculates the automatic headroom offset in dB to avoid clipping.
     * When any boost exists, headroom = -(peakGainDb + 0.5f).
     */
    fun autoHeadroomDb(bandGainsDb: List<Float>, sampleRate: Int): Float {
        val peak = peakGainDb(bandGainsDb, sampleRate)
        return if (peak > 0f) -peak - 0.5f else 0f
    }

    /**
     * Computes log-spaced frequency response curve points for Compose UI rendering.
     * Returns an array of Float pairs: (normalizedX [0f..1f], responseDb).
     */
    fun computeCurvePoints(
        bandGainsDb: List<Float>,
        sampleRate: Int = 48_000,
        pointCount: Int = 100,
    ): List<Pair<Float, Float>> {
        if (pointCount <= 0) return emptyList()
        val minFreq = 20f
        val maxFreq = 20_000f
        val logRatio = log10(maxFreq / minFreq)

        return (0 until pointCount).map { i ->
            val fraction = if (pointCount == 1) 0f else i.toFloat() / (pointCount - 1)
            val freq = minFreq * 10f.pow(fraction * logRatio)
            val responseDb = cascadeResponseDb(freq, bandGainsDb, sampleRate)
            fraction to responseDb
        }
    }
}
