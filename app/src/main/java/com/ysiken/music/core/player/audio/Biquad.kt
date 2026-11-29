package com.ysiken.music.core.player.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

class BiquadCoefficients(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
) {
    companion object {
        private val IDENTITY = BiquadCoefficients(1f, 0f, 0f, 0f, 0f)

        fun identity(): BiquadCoefficients = IDENTITY

        /**
         * Computes peaking EQ biquad filter coefficients using the RBJ Audio EQ Cookbook.
         */
        fun peaking(
            sampleRate: Int,
            centerHz: Float,
            gainDb: Float,
            q: Float = EqBands.Q,
        ): BiquadCoefficients {
            if (gainDb == 0f || sampleRate <= 0 || centerHz <= 0f) return identity()

            val a = 10.0.pow(gainDb.toDouble() / 40.0)
            val w0 = 2.0 * PI * centerHz.toDouble() / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q.toDouble())
            val a0 = 1.0 + alpha / a

            return BiquadCoefficients(
                b0 = ((1.0 + alpha * a) / a0).toFloat(),
                b1 = ((-2.0 * cosW0) / a0).toFloat(),
                b2 = ((1.0 - alpha * a) / a0).toFloat(),
                a1 = ((-2.0 * cosW0) / a0).toFloat(),
                a2 = ((1.0 - alpha / a) / a0).toFloat(),
            )
        }
    }
}

/**
 * Direct Form II Transposed biquad filter state.
 * Direct Form II Transposed has superior numerical stability for 32-bit floating point audio processing.
 */
class BiquadState {
    var z1: Float = 0f
        internal set
    var z2: Float = 0f
        internal set

    fun process(x: Float, c: BiquadCoefficients): Float {
        val y = c.b0 * x + z1
        z1 = c.b1 * x - c.a1 * y + z2
        z2 = c.b2 * x - c.a2 * y
        return y
    }

    fun process(x: Float, b0: Float, b1: Float, b2: Float, a1: Float, a2: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun reset() {
        z1 = 0f
        z2 = 0f
    }
}
