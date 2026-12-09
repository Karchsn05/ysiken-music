package com.ysiken.music.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * WP-07 kontratı: kalıcı tema kimliği eşlemesi tek kaynaktır; alias'lar
 * kanonik moda çözülür ve bilinmeyen kimlik varsayılana düşer.
 */
class ThemeModeIdTest {

    @Test
    fun `legacy aliases resolve to canonical modes`() {
        assertEquals(ThemeModeId.RED, ThemeModeId.fromId("RED"))
        assertEquals(ThemeModeId.RED, ThemeModeId.fromId("KIRMIZI"))
        assertEquals(ThemeModeId.RED, ThemeModeId.fromId("PASTEL_PIXEL"))
        assertEquals(ThemeModeId.FUCHSIA, ThemeModeId.fromId("RETRO_SYNTHWAVE"))
        assertEquals(ThemeModeId.FUCHSIA, ThemeModeId.fromId("PINK"))
        assertEquals(ThemeModeId.AMBER, ThemeModeId.fromId("AMBER_TERMINAL"))
        assertEquals(ThemeModeId.TURQUOISE, ThemeModeId.fromId("ARCTIC_MINT"))
        assertEquals(ThemeModeId.CORAL, ThemeModeId.fromId("SUNSET_JAM"))
        assertEquals(ThemeModeId.PURPLE, ThemeModeId.fromId("VIOLET_HAZE"))
    }

    @Test
    fun `unknown or blank ids fall back to default`() {
        assertEquals(ThemeModeId.DEFAULT, ThemeModeId.fromId(null))
        assertEquals(ThemeModeId.DEFAULT, ThemeModeId.fromId(""))
        assertEquals(ThemeModeId.DEFAULT, ThemeModeId.fromId("bilinmeyen"))
    }

    @Test
    fun `id matching is case and whitespace tolerant`() {
        assertEquals(ThemeModeId.FUCHSIA, ThemeModeId.fromId("  fuchsia  "))
        assertEquals(ThemeModeId.AMBER, ThemeModeId.fromId("amber"))
    }

    @Test
    fun `canonicalId collapses aliases to the stored id`() {
        assertEquals("RED", ThemeModeId.canonicalId("PASTEL_PIXEL"))
        assertEquals("FUCHSIA", ThemeModeId.canonicalId("RETRO_SYNTHWAVE"))
        assertEquals("PURPLE", ThemeModeId.canonicalId("VIOLET_HAZE"))
        assertEquals("RED", ThemeModeId.canonicalId("bilinmeyen"))
        // Kanonik kimlik idempotenttir.
        ThemeModeId.entries.forEach { mode ->
            assertEquals(mode.id, ThemeModeId.canonicalId(mode.id))
            assertEquals(mode, ThemeModeId.fromId(mode.id))
        }
    }

    @Test
    fun `accent colors are the documented palette values`() {
        assertEquals(0xFF991616, ThemeModeId.RED.accentArgb)
        assertEquals(0xFFFF007F, ThemeModeId.FUCHSIA.accentArgb)
        assertEquals(0xFFFFB020, ThemeModeId.AMBER.accentArgb)
        assertEquals(0xFF7CF0D8, ThemeModeId.TURQUOISE.accentArgb)
        assertEquals(0xFFFF7A5C, ThemeModeId.CORAL.accentArgb)
        assertEquals(0xFFB388FF, ThemeModeId.PURPLE.accentArgb)
    }
}
