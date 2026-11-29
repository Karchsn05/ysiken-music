package com.ysiken.music.core.player.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class BiquadTest {

    @Test
    fun `identity coefficients return input unchanged`() {
        val c = BiquadCoefficients.identity()
        val state = BiquadState()
        assertEquals(0.5f, state.process(0.5f, c), 1e-6f)
        assertEquals(-0.25f, state.process(-0.25f, c), 1e-6f)
    }

    @Test
    fun `peaking with zero gain returns identity`() {
        val c = BiquadCoefficients.peaking(48_000, 1_000f, 0f)
        assertEquals(1f, c.b0, 1e-6f)
        assertEquals(0f, c.b1, 1e-6f)
        assertEquals(0f, c.b2, 1e-6f)
        assertEquals(0f, c.a1, 1e-6f)
        assertEquals(0f, c.a2, 1e-6f)
    }

    @Test
    fun `peaking filter amplifies sinusoidal signal at center frequency`() {
        val sampleRate = 48_000
        val centerHz = 1_000f
        val boostDb = 6f
        val expectedGainLinear = 10f.pow(boostDb / 20f) // ~1.995 (roughly 2x)

        val c = BiquadCoefficients.peaking(sampleRate, centerHz, boostDb)
        val state = BiquadState()

        // Feed several cycles of 1kHz sine wave to reach steady state
        var maxOutput = 0f
        val totalSamples = 2_000
        for (i in 0 until totalSamples) {
            val t = i.toFloat() / sampleRate
            val input = kotlin.math.sin(2.0 * Math.PI * centerHz * t).toFloat()
            val output = state.process(input, c)
            if (i > 1_500) { // steady state
                maxOutput = maxOf(maxOutput, abs(output))
            }
        }

        // Steady state amplitude should be very close to expected gain
        assertEquals(expectedGainLinear, maxOutput, 0.08f)
    }

    @Test
    fun `state reset zeroes memory`() {
        val c = BiquadCoefficients.peaking(48_000, 1_000f, 6f)
        val state = BiquadState()
        state.process(1.0f, c)
        state.process(0.5f, c)

        state.reset()
        // With zero input and reset state, output must be zero
        val out = state.process(0f, c)
        assertEquals(0f, out, 1e-6f)
    }

    @Test
    fun `cascade of 10 bands remains stable with impulse input`() {
        val sampleRate = 48_000
        val states = Array(EqBands.COUNT) { BiquadState() }
        val coeffs = Array(EqBands.COUNT) { i ->
            BiquadCoefficients.peaking(sampleRate, EqBands.CENTER_HZ[i].toFloat(), 6f)
        }

        // Apply impulse
        var x = 1.0f
        for (i in 0 until 500) {
            var sample = x
            for (b in 0 until EqBands.COUNT) {
                sample = states[b].process(sample, coeffs[b])
            }
            assertFalse("Sample should be finite", sample.isNaN() || sample.isInfinite())
            x = 0f // impulse only at t=0
        }
    }
}
