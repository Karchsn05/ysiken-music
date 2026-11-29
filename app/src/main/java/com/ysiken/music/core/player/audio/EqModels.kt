package com.ysiken.music.core.player.audio

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

object EqBands {
    val CENTER_HZ = intArrayOf(31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)
    val LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    const val COUNT = 10
    const val MIN_DB = -12f
    const val MAX_DB = 12f
    const val MIN_PREAMP_DB = -12f
    const val Q = 1.4142135f // 1 octave bandwidth
}

object EqPresetIds {
    const val FLAT = "flat"
    const val ROCK = "rock"
    const val POP = "pop"
    const val JAZZ = "jazz"
    const val CLASSICAL = "classical"
    const val BASS = "bass"
    const val VOCAL = "vocal"
    const val ELECTRONIC = "electronic"
    const val CUSTOM = "custom"
}

@Immutable
@Serializable
data class EqSettings(
    val enabled: Boolean = false,
    val presetId: String = EqPresetIds.FLAT,
    val preampDb: Float = 0f,
    val bandGainsDb: List<Float> = List(EqBands.COUNT) { 0f },
    val schemaVersion: Int = CURRENT_SCHEMA,
) {
    fun sanitized(): EqSettings = copy(
        presetId = presetId.ifBlank { EqPresetIds.FLAT },
        preampDb = preampDb.finiteIn(EqBands.MIN_PREAMP_DB, 0f),
        bandGainsDb = List(EqBands.COUNT) { i ->
            bandGainsDb.getOrNull(i).finiteIn(EqBands.MIN_DB, EqBands.MAX_DB)
        },
        schemaVersion = CURRENT_SCHEMA,
    )

    companion object {
        const val CURRENT_SCHEMA = 1
    }
}

private fun Float?.finiteIn(min: Float, max: Float): Float =
    if (this != null && isFinite()) coerceIn(min, max) else 0f
