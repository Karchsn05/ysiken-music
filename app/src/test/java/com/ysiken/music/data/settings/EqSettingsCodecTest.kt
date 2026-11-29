package com.ysiken.music.data.settings

import com.ysiken.music.core.player.audio.EqBands
import com.ysiken.music.core.player.audio.EqPresetIds
import com.ysiken.music.core.player.audio.EqSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqSettingsCodecTest {

    @Test
    fun `encode and decode roundtrip maintains settings`() {
        val original = EqSettings(
            enabled = true,
            presetId = EqPresetIds.ROCK,
            preampDb = -3.5f,
            bandGainsDb = listOf(5f, 4f, 2f, -1f, -2f, -1f, 1f, 3f, 4f, 4f),
        )
        val json = EqSettingsCodec.encode(original)
        val decoded = EqSettingsCodec.decode(json)

        assertEquals(original.enabled, decoded.enabled)
        assertEquals(original.presetId, decoded.presetId)
        assertEquals(original.preampDb, decoded.preampDb, 1e-4f)
        assertEquals(original.bandGainsDb, decoded.bandGainsDb)
    }

    @Test
    fun `decode corrupt json returns default EqSettings`() {
        val decoded = EqSettingsCodec.decode("{ this is not json }")
        assertFalse(decoded.enabled)
        assertEquals(EqPresetIds.FLAT, decoded.presetId)
        assertEquals(0f, decoded.preampDb, 1e-4f)
        assertEquals(10, decoded.bandGainsDb.size)
    }

    @Test
    fun `decode null or blank string returns default EqSettings`() {
        assertEquals(EqSettings(), EqSettingsCodec.decode(null))
        assertEquals(EqSettings(), EqSettingsCodec.decode(""))
        assertEquals(EqSettings(), EqSettingsCodec.decode("   "))
    }

    @Test
    fun `sanitization clamps out of bounds gains`() {
        val bad = EqSettings(
            enabled = true,
            preampDb = 10f, // preamp max is 0
            bandGainsDb = listOf(999f, -999f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        )
        val json = EqSettingsCodec.encode(bad)
        val decoded = EqSettingsCodec.decode(json)

        assertEquals(0f, decoded.preampDb, 1e-4f)
        assertEquals(EqBands.MAX_DB, decoded.bandGainsDb[0], 1e-4f)
        assertEquals(EqBands.MIN_DB, decoded.bandGainsDb[1], 1e-4f)
    }

    @Test
    fun `missing bands are padded to 10 bands`() {
        val json = """{"enabled":true,"presetId":"custom","preampDb":0.0,"bandGainsDb":[2.0,3.0]}"""
        val decoded = EqSettingsCodec.decode(json)
        assertEquals(10, decoded.bandGainsDb.size)
        assertEquals(2f, decoded.bandGainsDb[0], 1e-4f)
        assertEquals(3f, decoded.bandGainsDb[1], 1e-4f)
        assertEquals(0f, decoded.bandGainsDb[2], 1e-4f)
    }

    @Test
    fun `unknown keys in json do not break decoding`() {
        val json = """{"enabled":true,"extraField":"future_feature","presetId":"bass","preampDb":-1.0,"bandGainsDb":[0,0,0,0,0,0,0,0,0,0]}"""
        val decoded = EqSettingsCodec.decode(json)
        assertTrue(decoded.enabled)
        assertEquals(EqPresetIds.BASS, decoded.presetId)
    }
}
