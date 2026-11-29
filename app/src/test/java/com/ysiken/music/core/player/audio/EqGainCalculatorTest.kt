package com.ysiken.music.core.player.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EqGainCalculatorTest {

    @Test
    fun `flat gains produce 0 dB response across spectrum`() {
        val flat = List(10) { 0f }
        val testFreqs = listOf(31f, 100f, 1_000f, 5_000f, 16_000f)
        for (f in testFreqs) {
            val db = EqGainCalculator.cascadeResponseDb(f, flat, 48_000)
            assertEquals(0f, db, 1e-4f)
        }
    }

    @Test
    fun `single 1kHz band at +6dB produces ~6dB response at 1kHz`() {
        val gains = List(10) { if (it == 5) 6f else 0f } // band 5 is 1kHz (31, 62, 125, 250, 500, 1000)
        val dbAt1k = EqGainCalculator.cascadeResponseDb(1_000f, gains, 48_000)
        assertEquals(6f, dbAt1k, 0.2f)
    }

    @Test
    fun `peak gain calculation detects maximum gain`() {
        val gains = listOf(0f, 0f, 0f, 0f, 0f, 10f, 0f, 0f, 0f, 0f)
        val peak = EqGainCalculator.peakGainDb(gains, 48_000)
        assertEquals(10f, peak, 0.5f)
    }

    @Test
    fun `auto headroom prevents clipping when boosted`() {
        val gains = listOf(12f, 8f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        val headroom = EqGainCalculator.autoHeadroomDb(gains, 48_000)
        assertTrue("Headroom should be negative when boost is present", headroom < -12f)
    }

    @Test
    fun `auto headroom is 0 for flat or attenuated gains`() {
        val flat = List(10) { 0f }
        assertEquals(0f, EqGainCalculator.autoHeadroomDb(flat, 48_000), 1e-4f)

        val cuts = List(10) { -3f }
        assertEquals(0f, EqGainCalculator.autoHeadroomDb(cuts, 48_000), 1e-4f)
    }

    @Test
    fun `computeCurvePoints returns 100 valid coordinates`() {
        val gains = EqPresets.ROCK.gainsDb
        val points = EqGainCalculator.computeCurvePoints(gains, 48_000, 100)
        assertEquals(100, points.size)
        assertTrue(points.first().first == 0f)
        assertTrue(points.last().first == 1f)
        points.forEach { (x, y) ->
            assertTrue(x in 0f..1f)
            assertTrue(y.isFinite())
        }
    }

    @Test
    fun `invalid peak sample counts still produce a finite result`() {
        val gains = listOf(0f, 0f, 0f, 0f, 0f, 10f, 0f, 0f, 0f, 0f)

        for (steps in listOf(-1, 0, 1)) {
            assertTrue(EqGainCalculator.peakGainDb(gains, 48_000, steps).isFinite())
        }
    }

    @Test
    fun `invalid curve point counts never produce non-finite coordinates`() {
        val gains = EqPresets.ROCK.gainsDb

        assertTrue(EqGainCalculator.computeCurvePoints(gains, pointCount = 0).isEmpty())
        assertTrue(EqGainCalculator.computeCurvePoints(gains, pointCount = -1).isEmpty())

        val singlePoint = EqGainCalculator.computeCurvePoints(gains, pointCount = 1)
        assertEquals(1, singlePoint.size)
        assertEquals(0f, singlePoint.single().first, 0f)
        assertTrue(singlePoint.single().second.isFinite())
    }
}
