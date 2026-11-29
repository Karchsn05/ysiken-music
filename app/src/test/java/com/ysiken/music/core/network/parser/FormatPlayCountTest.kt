package com.ysiken.music.core.network.parser

import org.junit.Assert.assertEquals
import org.junit.Test

/** formatPlayCount kontratı: Türkçe ondalık virgül, ",0" yok, yuvarlama taşması yok. */
class FormatPlayCountTest {

    @Test
    fun `zero and negative are blank`() {
        assertEquals("", formatPlayCount(0))
        assertEquals("", formatPlayCount(-5))
    }

    @Test
    fun `small counts are plain numbers`() {
        assertEquals("12", formatPlayCount(12))
        assertEquals("999", formatPlayCount(999))
    }

    @Test
    fun `thousands use B suffix with turkish comma`() {
        assertEquals("1,2 B", formatPlayCount(1_200))
        assertEquals("12,5 B", formatPlayCount(12_500))
        assertEquals("872 B", formatPlayCount(872_000))
    }

    @Test
    fun `millions use Mn and whole numbers drop decimal`() {
        assertEquals("12 Mn", formatPlayCount(12_000_000))
        assertEquals("175 Mn", formatPlayCount(175_000_000))
        assertEquals("1,2 Mn", formatPlayCount(1_234_567))
    }

    @Test
    fun `billions use Mr with turkish comma`() {
        assertEquals("1,9 Mr", formatPlayCount(1_900_000_000L))
        assertEquals("1,2 Mr", formatPlayCount(1_230_000_000L))
    }

    @Test
    fun `rounding overflow never prints 100-0 of lower tier`() {
        // 99_960_000 → 99,96 Mn → yuvarla 100,0 → tam sayı "100 Mn" (99,96→"100,0" taşması yok)
        assertEquals("100 Mn", formatPlayCount(99_960_000))
    }
}
