package com.ysiken.music.ui.theme

import androidx.compose.ui.graphics.Color
import com.ysiken.music.domain.model.ThemeModeId
import org.junit.Assert.assertEquals
import org.junit.Test

class AppThemeModeFromIdTest {

    @Test
    fun `canonical ids resolve to matching modes`() {
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId("RED"))
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("FUCHSIA"))
        assertEquals(AppThemeMode.AMBER, AppThemeMode.fromId("AMBER"))
        assertEquals(AppThemeMode.TURQUOISE, AppThemeMode.fromId("TURQUOISE"))
        assertEquals(AppThemeMode.CORAL, AppThemeMode.fromId("CORAL"))
        assertEquals(AppThemeMode.PURPLE, AppThemeMode.fromId("PURPLE"))
    }

    @Test
    fun `alias and legacy ids resolve to canonical modes`() {
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId("KIRMIZI"))
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId("PASTEL_PIXEL"))

        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("FUSYA"))
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("RETRO_SYNTHWAVE"))
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("PEMBE"))
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("PINK"))

        assertEquals(AppThemeMode.AMBER, AppThemeMode.fromId("AMBER_TERMINAL"))

        assertEquals(AppThemeMode.TURQUOISE, AppThemeMode.fromId("TURKUAZ"))
        assertEquals(AppThemeMode.TURQUOISE, AppThemeMode.fromId("ARCTIC_MINT"))

        assertEquals(AppThemeMode.CORAL, AppThemeMode.fromId("MERCAN"))
        assertEquals(AppThemeMode.CORAL, AppThemeMode.fromId("SUNSET_JAM"))

        assertEquals(AppThemeMode.PURPLE, AppThemeMode.fromId("MOR"))
        assertEquals(AppThemeMode.PURPLE, AppThemeMode.fromId("VIOLET"))
        assertEquals(AppThemeMode.PURPLE, AppThemeMode.fromId("VIOLET_HAZE"))
    }

    @Test
    fun `unknown empty and null ids fall back to RED`() {
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId("UNKNOWN"))
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId(""))
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId("   "))
        assertEquals(AppThemeMode.RED, AppThemeMode.fromId(null))
    }

    @Test
    fun `fromId is case insensitive`() {
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("fuchsia"))
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.fromId("retro_synthwave"))
        assertEquals(AppThemeMode.PURPLE, AppThemeMode.fromId("Violet_Haze"))
    }

    @Test
    fun `fromId stays consistent with ThemeModeId canonicalId`() {
        val ids = listOf(
            null,
            "",
            "RED",
            "KIRMIZI",
            "PASTEL_PIXEL",
            "FUCHSIA",
            "FUSYA",
            "RETRO_SYNTHWAVE",
            "PEMBE",
            "PINK",
            "AMBER",
            "AMBER_TERMINAL",
            "TURQUOISE",
            "TURKUAZ",
            "ARCTIC_MINT",
            "CORAL",
            "MERCAN",
            "SUNSET_JAM",
            "PURPLE",
            "MOR",
            "VIOLET",
            "VIOLET_HAZE",
            "UNKNOWN",
        )
        ids.forEach { id ->
            assertEquals(
                "id=$id",
                ThemeModeId.canonicalId(id),
                AppThemeMode.fromId(id).id,
            )
        }
    }

    @Test
    fun `companion alias properties still point to canonical modes`() {
        assertEquals(AppThemeMode.RED, AppThemeMode.PASTEL_PIXEL)
        assertEquals(AppThemeMode.FUCHSIA, AppThemeMode.RETRO_SYNTHWAVE)
        assertEquals(AppThemeMode.AMBER, AppThemeMode.AMBER_TERMINAL)
        assertEquals(AppThemeMode.TURQUOISE, AppThemeMode.ARCTIC_MINT)
        assertEquals(AppThemeMode.CORAL, AppThemeMode.SUNSET_JAM)
        assertEquals(AppThemeMode.PURPLE, AppThemeMode.VIOLET_HAZE)
    }

    @Test
    fun `swatchPrimary matches ThemeModeId accentArgb for every mode`() {
        ThemeModeId.entries.forEach { mode ->
            val appMode = AppThemeMode.fromId(mode.id)
            assertEquals(mode.id, appMode.id)
            assertEquals("id=${mode.id}", Color(mode.accentArgb), appMode.swatchPrimary)
        }
    }
}
