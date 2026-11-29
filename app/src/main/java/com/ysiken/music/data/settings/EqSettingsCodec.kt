package com.ysiken.music.data.settings

import com.ysiken.music.core.player.audio.EqSettings
import kotlinx.serialization.json.Json

object EqSettingsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encode(settings: EqSettings): String =
        runCatching { json.encodeToString(EqSettings.serializer(), settings.sanitized()) }
            .getOrDefault("")

    fun decode(raw: String?): EqSettings {
        if (raw.isNullOrBlank()) return EqSettings()
        return runCatching {
            json.decodeFromString(EqSettings.serializer(), raw).sanitized()
        }.getOrElse {
            EqSettings()
        }
    }
}
