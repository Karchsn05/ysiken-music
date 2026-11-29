// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.ysiken.music.R

val TextPrimary = Color(0xFFF5F5F5)
val TextSecondary = Color(0xFFA6A6A6)

// Kırmızı — Logodaki Kırmızı (#991616) — Uygulamanın Varsayılan Tema Rengi
private val RedColorScheme = darkColorScheme(
    primary = Color(0xFF991616), // Logodaki Kırmızı
    onPrimary = Color.White,
    secondary = Color(0xFFCC2222), // Kırmızı Aksan
    onSecondary = Color.White,
    tertiary = Color(0xFFFF4D4D), // Açık Kırmızı
    onTertiary = Color.White,
    background = Color(0xFF140A0A), // Koyu Zemin
    onBackground = Color(0xFFFFF0F0),
    surface = Color(0xFF1A0E0E),
    onSurface = Color(0xFFFFF0F0),
    surfaceVariant = Color(0xFF2B1414),
    onSurfaceVariant = Color(0xFFE2C4C4),
    surfaceContainer = Color(0xFF220F0F),
    surfaceContainerHigh = Color(0xFF2F1515),
    surfaceContainerHighest = Color(0xFF3D1C1C),
    outline = Color(0xFF8B2525),
)

// Fuşya (Siber Fuşya / Magenta)
private val RetroSynthwaveColorScheme = darkColorScheme(
    primary = Color(0xFFFF007F), // Siber Fuşya / Magenta
    onPrimary = Color.White,
    secondary = Color(0xFF00F5D4), // Neon Turkuaz
    onSecondary = Color(0xFF051D19),
    tertiary = Color(0xFF9D4EDD), // Elektrik Mor
    onTertiary = Color.White,
    background = Color(0xFF0B0716), // Synth Evren Boşluğu
    onBackground = Color(0xFFF3E8FF),
    surface = Color(0xFF110B24),
    onSurface = Color(0xFFF3E8FF),
    surfaceVariant = Color(0xFF1C1338),
    onSurfaceVariant = Color(0xFFC7B2E6),
    surfaceContainer = Color(0xFF181030),
    surfaceContainerHigh = Color(0xFF251949),
    surfaceContainerHighest = Color(0xFF332263),
    outline = Color(0xFF7A4BB8),
)

// Amber (Retro CRT Amber & İkaz Turuncusu)
private val AmberTerminalColorScheme = darkColorScheme(
    primary = Color(0xFFFFB020), // CRT Amber
    onPrimary = Color(0xFF241500),
    secondary = Color(0xFFFF6B35), // İkaz Turuncusu
    onSecondary = Color(0xFF241000),
    tertiary = Color(0xFFFFD166), // Fosfor Sarısı
    onTertiary = Color(0xFF241A00),
    background = Color(0xFF14100A), // Karanlık Fosfor Odası
    onBackground = Color(0xFFFFF3DD),
    surface = Color(0xFF1A140C),
    onSurface = Color(0xFFFFF3DD),
    surfaceVariant = Color(0xFF2A2012),
    onSurfaceVariant = Color(0xFFE0CFA8),
    surfaceContainer = Color(0xFF221A0F),
    surfaceContainerHigh = Color(0xFF2F2415),
    surfaceContainerHighest = Color(0xFF3D2F1B),
    outline = Color(0xFF9C7A3C),
)

// Turkuaz (Kutup Nanesi & Buz Mavisi)
private val ArcticMintColorScheme = darkColorScheme(
    primary = Color(0xFF7CF0D8), // Kutup Nanesi
    onPrimary = Color(0xFF00291F),
    secondary = Color(0xFF5AA9FF), // Buz Mavisi
    onSecondary = Color(0xFF001B33),
    tertiary = Color(0xFFB8F2FF), // Buzul Şeffaflığı
    onTertiary = Color(0xFF00303B),
    background = Color(0xFF0A1214), // Kutup Gecesi
    onBackground = Color(0xFFE8FAF5),
    surface = Color(0xFF0F1A1D),
    onSurface = Color(0xFFE8FAF5),
    surfaceVariant = Color(0xFF1A2C30),
    onSurfaceVariant = Color(0xFFC2DDD9),
    surfaceContainer = Color(0xFF152226),
    surfaceContainerHigh = Color(0xFF1E3034),
    surfaceContainerHighest = Color(0xFF284044),
    outline = Color(0xFF4E8A82),
)

// Mercan (Gün Batımı Mercanı & Gün Işığı Sarısı)
private val SunsetJamColorScheme = darkColorScheme(
    primary = Color(0xFFFF7A5C), // Gün Batımı Mercanı
    onPrimary = Color(0xFF2E0D04),
    secondary = Color(0xFFFFD166), // Gün Işığı Sarısı
    onSecondary = Color(0xFF2E2000),
    tertiary = Color(0xFFFF9E80), // Alacakaranlık Şeftalisi
    onTertiary = Color(0xFF2E1206),
    background = Color(0xFF150E0B), // Alacakaranlık
    onBackground = Color(0xFFFFEFE6),
    surface = Color(0xFF1C130E),
    onSurface = Color(0xFFFFEFE6),
    surfaceVariant = Color(0xFF2E1F17),
    onSurfaceVariant = Color(0xFFE6CDBD),
    surfaceContainer = Color(0xFF251811),
    surfaceContainerHigh = Color(0xFF332116),
    surfaceContainerHighest = Color(0xFF432B1D),
    outline = Color(0xFFA66E4E),
)

// Mor (Lavanta Moru & Derin Menekşe)
private val VioletHazeColorScheme = darkColorScheme(
    primary = Color(0xFFB388FF), // Lavanta Moru
    onPrimary = Color(0xFF1E0E3E),
    secondary = Color(0xFF7C4DFF), // Derin Menekşe
    onSecondary = Color.White,
    tertiary = Color(0xFFD1B3FF), // Sis Lavantası
    onTertiary = Color(0xFF241040),
    background = Color(0xFF100C1A), // Menekşe Sisi
    onBackground = Color(0xFFF5EFFF),
    surface = Color(0xFF151022),
    onSurface = Color(0xFFF5EFFF),
    surfaceVariant = Color(0xFF241A3D),
    onSurfaceVariant = Color(0xFFD5C6F0),
    surfaceContainer = Color(0xFF1D1530),
    surfaceContainerHigh = Color(0xFF291D45),
    surfaceContainerHighest = Color(0xFF36265C),
    outline = Color(0xFF7E5FC0),
)

val AppFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

private val ModernTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        color = TextPrimary,
    ),
    bodySmall = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = TextSecondary,
    ),
    labelLarge = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
    ),
)

enum class AppThemeMode(
    val id: String,
    val title: String,
    val description: String,
    val swatchPrimary: Color,
    val swatchSecondary: Color = swatchPrimary,
) {
    RED(
        id = "RED",
        title = "Kırmızı",
        description = "Logodaki kırmızı (#991616)",
        swatchPrimary = Color(0xFF991616),
        swatchSecondary = Color(0xFF991616),
    ),
    FUCHSIA(
        id = "FUCHSIA",
        title = "Fuşya",
        description = "Siber fuşya (#FF007F)",
        swatchPrimary = Color(0xFFFF007F),
        swatchSecondary = Color(0xFFFF007F),
    ),
    AMBER(
        id = "AMBER",
        title = "Amber",
        description = "Retro CRT amber (#FFB020)",
        swatchPrimary = Color(0xFFFFB020),
        swatchSecondary = Color(0xFFFFB020),
    ),
    TURQUOISE(
        id = "TURQUOISE",
        title = "Turkuaz",
        description = "Kutup nanesi (#7CF0D8)",
        swatchPrimary = Color(0xFF7CF0D8),
        swatchSecondary = Color(0xFF7CF0D8),
    ),
    CORAL(
        id = "CORAL",
        title = "Mercan",
        description = "Gün batımı mercanı (#FF7A5C)",
        swatchPrimary = Color(0xFFFF7A5C),
        swatchSecondary = Color(0xFFFF7A5C),
    ),
    PURPLE(
        id = "PURPLE",
        title = "Mor",
        description = "Lavanta moru (#B388FF)",
        swatchPrimary = Color(0xFFB388FF),
        swatchSecondary = Color(0xFFB388FF),
    );

    companion object {
        fun fromId(id: String?): AppThemeMode {
            return when (id?.uppercase()) {
                "RED", "KIRMIZI" -> RED
                "FUCHSIA", "FUSYA", "RETRO_SYNTHWAVE", "PEMBE", "PINK" -> FUCHSIA
                "AMBER", "AMBER_TERMINAL" -> AMBER
                "TURQUOISE", "TURKUAZ", "ARCTIC_MINT" -> TURQUOISE
                "CORAL", "MERCAN", "SUNSET_JAM" -> CORAL
                "PURPLE", "MOR", "VIOLET", "VIOLET_HAZE" -> PURPLE
                else -> RED // PASTEL_PIXEL veya bilinmeyenler doğrudan varsayılan RED'e düşer
            }
        }

        // Geriye dönük uyumluluk alias'ları
        val PASTEL_PIXEL: AppThemeMode get() = RED
        val RETRO_SYNTHWAVE: AppThemeMode get() = FUCHSIA
        val AMBER_TERMINAL: AppThemeMode get() = AMBER
        val ARCTIC_MINT: AppThemeMode get() = TURQUOISE
        val SUNSET_JAM: AppThemeMode get() = CORAL
        val VIOLET_HAZE: AppThemeMode get() = PURPLE
    }
}

private val LowSpecBackgroundBrush = androidx.compose.ui.graphics.SolidColor(Color(0xFF101214))
private val DefaultBackgroundBrush = Brush.verticalGradient(
    listOf(Color(0xFF161A1D), Color(0xFF0C0E10), Color(0xFF000000)),
)

data class AppThemeState(
    val mode: AppThemeMode = AppThemeMode.RED,
    val primaryAccent: Color = Color(0xFF991616),
    val secondaryAccent: Color = Color(0xFFCC2222),
    /** Tüm menülerde ortak hafif arka plan gradyanı (tam simsiyah değil —
     *  kullanıcı kuralı 2026-10-03: Keşfet gradyanı İSTİSNASIZ bütün menülerde). */
    val backgroundBrush: Brush = if (com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice) {
        LowSpecBackgroundBrush
    } else {
        DefaultBackgroundBrush
    },
)

val LocalAppTheme = staticCompositionLocalOf { AppThemeState() }

@Composable
fun YMusicTheme(
    themeMode: String = "RED",
    content: @Composable () -> Unit,
) {
    val currentMode = AppThemeMode.fromId(themeMode)

    val colorScheme = when (currentMode) {
        AppThemeMode.RED -> RedColorScheme
        AppThemeMode.FUCHSIA -> RetroSynthwaveColorScheme
        AppThemeMode.AMBER -> AmberTerminalColorScheme
        AppThemeMode.TURQUOISE -> ArcticMintColorScheme
        AppThemeMode.CORAL -> SunsetJamColorScheme
        AppThemeMode.PURPLE -> VioletHazeColorScheme
    }

    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val themeState = remember(currentMode, isLowSpec) {
        AppThemeState(
            mode = currentMode,
            primaryAccent = colorScheme.primary,
            secondaryAccent = colorScheme.secondary,
            backgroundBrush = if (isLowSpec) {
                LowSpecBackgroundBrush
            } else {
                DefaultBackgroundBrush
            },
        )
    }

    CompositionLocalProvider(LocalAppTheme provides themeState) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ModernTypography,
            content = content,
        )
    }
}
