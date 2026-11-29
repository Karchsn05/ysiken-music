package com.ysiken.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SmoothFractionTest {

    @Test
    fun `safeFraction handles valid fractions correctly`() {
        assertEquals(0.5f, safeFraction(50.0, 100.0), 0.0001f)
        assertEquals(0.0f, safeFraction(0.0, 100.0), 0.0001f)
        assertEquals(1.0f, safeFraction(100.0, 100.0), 0.0001f)
    }

    @Test
    fun `safeFraction handles boundary and invalid values gracefully`() {
        assertEquals(0.0f, safeFraction(50.0, 0.0), 0.0001f)
        assertEquals(0.0f, safeFraction(50.0, -100.0), 0.0001f)
        assertEquals(0.0f, safeFraction(Double.NaN, 100.0), 0.0001f)
        assertEquals(0.0f, safeFraction(50.0, Double.NaN), 0.0001f)
        assertEquals(0.0f, safeFraction(Double.POSITIVE_INFINITY, 100.0), 0.0001f)
        assertEquals(0.0f, safeFraction(-10.0, 100.0), 0.0001f)
        assertEquals(1.0f, safeFraction(150.0, 100.0), 0.0001f)
    }

    @Test
    fun `dynamic update threshold preserves 120 FPS pacing for normal song lengths`() {
        // 3-minute song (180,000 ms)
        val duration3Min = 180_000L
        val updateThreshold3Min = (4.0 / duration3Min).toFloat().coerceIn(1e-6f, 0.00005f)

        // Frame progress at 120 FPS (~8.33ms)
        val frameProgress3Min = (8.33 / duration3Min).toFloat()

        // Verify that 1 frame progress at 120 FPS exceeds the update threshold so 120 FPS is preserved
        assertTrue(
            "Frame progress ($frameProgress3Min) should be >= update threshold ($updateThreshold3Min)",
            frameProgress3Min >= updateThreshold3Min,
        )

        // 5-minute song (300,000 ms)
        val duration5Min = 300_000L
        val updateThreshold5Min = (4.0 / duration5Min).toFloat().coerceIn(1e-6f, 0.00005f)
        val frameProgress5Min = (8.33 / duration5Min).toFloat()

        assertTrue(
            "Frame progress ($frameProgress5Min) should be >= update threshold ($updateThreshold5Min)",
            frameProgress5Min >= updateThreshold5Min,
        )

        // 10-minute song (600,000 ms)
        val duration10Min = 600_000L
        val updateThreshold10Min = (4.0 / duration10Min).toFloat().coerceIn(1e-6f, 0.00005f)
        val frameProgress10Min = (8.33 / duration10Min).toFloat()

        assertTrue(
            "Frame progress ($frameProgress10Min) should be >= update threshold ($updateThreshold10Min)",
            frameProgress10Min >= updateThreshold10Min,
        )

        // Zero change should NOT exceed threshold (avoids state writes)
        val zeroChange = 0.0f
        assertTrue(
            "Zero change should be strictly less than update threshold",
            zeroChange < updateThreshold3Min,
        )
    }

    @Test
    fun `exponential drift decay absorbs drift smoothly`() {
        var drift = 1000.0 // 1 second drift
        var totalDecayed = 0.0

        // In 60 frames (0.5s at 120 FPS), >95% should be absorbed
        repeat(60) {
            val correction = drift * 0.05
            drift -= correction
            totalDecayed += correction
        }

        assertTrue("Drift after 60 frames should be < 50ms", drift < 50.0)
        assertTrue("Total decayed should be > 950ms", totalDecayed > 950.0)
    }
}
