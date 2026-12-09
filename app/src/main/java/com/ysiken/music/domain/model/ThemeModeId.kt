package com.ysiken.music.domain.model

/**
 * Tema modunun kalıcı kimlik eşlemesi ve aksan rengi (ARGB).
 *
 * UI enum'undan ([com.ysiken.music.ui.theme.AppThemeMode]) bağımsızdır: veri
 * katmanı ([com.ysiken.music.data.settings.SettingsRepository]) ve servisler
 * yalnız bu tipi kullanır; böylece `data`/`service` katmanları Compose/UI
 * tiplerine bağımlı olmaz. Tek kaynak: alias → kanonik kimlik eşlemesi burada.
 */
enum class ThemeModeId(val id: String, val accentArgb: Long) {
    RED("RED", 0xFF991616),
    FUCHSIA("FUCHSIA", 0xFFFF007F),
    AMBER("AMBER", 0xFFFFB020),
    TURQUOISE("TURQUOISE", 0xFF7CF0D8),
    CORAL("CORAL", 0xFFFF7A5C),
    PURPLE("PURPLE", 0xFFB388FF),
    ;

    companion object {
        val DEFAULT: ThemeModeId = RED

        /**
         * Kalıcı tercih kimliğini çözer. Eski/alias kimlikler (ör.
         * `RETRO_SYNTHWAVE`, `PASTEL_PIXEL`) kanonik moda eşlenir; bilinmeyen
         * değer [DEFAULT]'a düşer (mevcut davranış korunur).
         */
        fun fromId(id: String?): ThemeModeId = when (id?.trim()?.uppercase()) {
            "RED", "KIRMIZI" -> RED
            "FUCHSIA", "FUSYA", "RETRO_SYNTHWAVE", "PEMBE", "PINK" -> FUCHSIA
            "AMBER", "AMBER_TERMINAL" -> AMBER
            "TURQUOISE", "TURKUAZ", "ARCTIC_MINT" -> TURQUOISE
            "CORAL", "MERCAN", "SUNSET_JAM" -> CORAL
            "PURPLE", "MOR", "VIOLET", "VIOLET_HAZE" -> PURPLE
            else -> DEFAULT
        }

        /** Kalıcı tercih için kanonik kimlik (alias'lar tekilleştirilir). */
        fun canonicalId(id: String?): String = fromId(id).id
    }
}
