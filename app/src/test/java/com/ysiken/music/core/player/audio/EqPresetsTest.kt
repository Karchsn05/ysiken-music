package com.ysiken.music.core.player.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqPresetsTest {

    @Test
    fun `all presets have exactly 10 bands within valid gain limits`() {
        for (preset in EqPresets.ALL_PRESETS) {
            assertEquals("Preset ${preset.id} must have 10 bands", 10, preset.gainsDb.size)
            for (gain in preset.gainsDb) {
                assertTrue("Gain $gain must be in [-12, 12] dB", gain in EqBands.MIN_DB..EqBands.MAX_DB)
            }
        }
    }

    @Test
    fun `preset ids are unique`() {
        val ids = EqPresets.ALL_PRESETS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `flat preset has all zero gains`() {
        assertTrue(EqPresets.FLAT.gainsDb.all { it == 0f })
    }

    @Test
    fun `byId resolves known presets`() {
        assertEquals(EqPresets.ROCK, EqPresets.byId(EqPresetIds.ROCK))
        assertEquals(EqPresets.BASS, EqPresets.byId(EqPresetIds.BASS))
        assertEquals(null, EqPresets.byId("unknown"))
    }
}
