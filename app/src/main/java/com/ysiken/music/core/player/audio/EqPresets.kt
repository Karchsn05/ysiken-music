package com.ysiken.music.core.player.audio

import androidx.compose.runtime.Immutable

@Immutable
data class EqPreset(
    val id: String,
    val label: String,
    val gainsDb: List<Float>,
)

object EqPresets {
    val FLAT = EqPreset(
        id = EqPresetIds.FLAT,
        label = "Flat",
        gainsDb = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    )

    val ROCK = EqPreset(
        id = EqPresetIds.ROCK,
        label = "Rock",
        gainsDb = listOf(5f, 4f, 2f, -1f, -2f, -1f, 1f, 3f, 4f, 4f),
    )

    val POP = EqPreset(
        id = EqPresetIds.POP,
        label = "Pop",
        gainsDb = listOf(-1f, 0f, 1f, 2f, 3f, 2f, 0f, -1f, -1f, -1f),
    )

    val JAZZ = EqPreset(
        id = EqPresetIds.JAZZ,
        label = "Jazz",
        gainsDb = listOf(4f, 3f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f),
    )

    val CLASSICAL = EqPreset(
        id = EqPresetIds.CLASSICAL,
        label = "Klasik",
        gainsDb = listOf(4f, 3f, 2f, 1f, -1f, -1f, 0f, 2f, 3f, 4f),
    )

    val BASS = EqPreset(
        id = EqPresetIds.BASS,
        label = "Bass Boost",
        gainsDb = listOf(7f, 6f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
    )

    val VOCAL = EqPreset(
        id = EqPresetIds.VOCAL,
        label = "Vokal",
        gainsDb = listOf(-3f, -2f, -1f, 1f, 3f, 4f, 4f, 2f, 0f, -1f),
    )

    val ELECTRONIC = EqPreset(
        id = EqPresetIds.ELECTRONIC,
        label = "Elektronik",
        gainsDb = listOf(5f, 4f, 1f, 0f, -2f, 1f, 2f, 4f, 5f, 5f),
    )

    val ALL_PRESETS = listOf(FLAT, BASS, ROCK, POP, JAZZ, CLASSICAL, VOCAL, ELECTRONIC)

    fun byId(id: String): EqPreset? = when (id) {
        EqPresetIds.FLAT -> FLAT
        EqPresetIds.BASS -> BASS
        EqPresetIds.ROCK -> ROCK
        EqPresetIds.POP -> POP
        EqPresetIds.JAZZ -> JAZZ
        EqPresetIds.CLASSICAL -> CLASSICAL
        EqPresetIds.VOCAL -> VOCAL
        EqPresetIds.ELECTRONIC -> ELECTRONIC
        else -> null
    }

    fun label(id: String): String = byId(id)?.label ?: if (id == EqPresetIds.CUSTOM) "Özel" else "Flat"
}
