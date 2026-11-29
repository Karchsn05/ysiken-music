package com.ysiken.music.ui.player

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * MiniPlayer <-> FullPlayer geçişinin tek doğruluk kaynağı.
 *
 * Tasarım kuralları (Faz 3):
 *  - Açılış 450 ms / kapanış 380 ms: sert yayın ~130 ms'lik "kesme" hissini kaldırır.
 *  - Mini ve full opaklık pencereleri ÜST ÜSTE biner; p = 0.20..0.40 aralığında
 *    toplam görünürlük 0.70'in altına inmez ("boş cam" karesi yok).
 *  - Tüm değerler yalnız Draw aşamasında (graphicsLayer / drawBehind) okunur.
 */
object PlayerTransitionSpec {
    // —— Süreler ————————————————————————————————————————————————
    const val OPEN_DURATION_MS = 450
    const val CLOSE_DURATION_MS = 380

    // —— Sürükleme bırakışı: kritik sönümlü, taşmasız yay ——————————
    const val DRAG_SETTLE_STIFFNESS = 220f
    const val DRAG_SETTLE_DAMPING = 1f

    // —— Opaklık pencereleri (p: 0 = mini, 1 = full) —————————————
    // Mini geç sönmeye başlar, full erken belirir; böylece orta bölgede
    // iki içerik katmanı birlikte görünür ve cam boş kalmaz.
    const val MINI_FADE_START = 0.06f
    const val MINI_FADE_END = 0.60f
    const val FULL_FADE_START = 0.08f
    const val FULL_FADE_END = 0.70f

    const val SOLID_FADE_START = 0.06f
    const val SOLID_FADE_END = 0.68f
    const val CORNER_FADE_END = 0.90f
    const val NAV_FADE_END = 0.60f
    const val GLASS_FADE_END = 0.62f
    const val RIM_FADE_END = 0.55f

    val Easing: Easing = FastOutSlowInEasing

    fun openSpec() = tween<Float>(durationMillis = OPEN_DURATION_MS, easing = Easing)
    fun closeSpec() = tween<Float>(durationMillis = CLOSE_DURATION_MS, easing = Easing)

    fun dragSettleSpec() = spring<Float>(
        dampingRatio = DRAG_SETTLE_DAMPING,
        stiffness = DRAG_SETTLE_STIFFNESS,
        visibilityThreshold = 0.001f,
    )
}

/** Hermite smoothstep: uçlarda türevi sıfır olan, keskin olmayan geçiş. */
fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x < edge0) 0f else 1f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Tek bir karede okunan, saf (yan etkisiz) geçiş opaklıkları. */
data class PlayerTransitionAlphas(
    val mini: Float,
    val full: Float,
    val solid: Float,
    val glass: Float,
    val rim: Float,
    val nav: Float,
    val corner: Float,
)

/**
 * p = 0 (mini) -> 1 (full) için tüm görsel ağırlıkları üretir.
 * Composition/Layout'tan bağımsızdır; yalnız graphicsLayer/draw lambda'larında çağrılır.
 */
fun playerTransitionAlphas(p: Float): PlayerTransitionAlphas {
    val x = p.coerceIn(0f, 1f)
    return PlayerTransitionAlphas(
        mini = 1f - smoothstep(
            PlayerTransitionSpec.MINI_FADE_START,
            PlayerTransitionSpec.MINI_FADE_END,
            x,
        ),
        full = smoothstep(
            PlayerTransitionSpec.FULL_FADE_START,
            PlayerTransitionSpec.FULL_FADE_END,
            x,
        ),
        solid = smoothstep(
            PlayerTransitionSpec.SOLID_FADE_START,
            PlayerTransitionSpec.SOLID_FADE_END,
            x,
        ),
        glass = 1f - smoothstep(0f, PlayerTransitionSpec.GLASS_FADE_END, x),
        rim = 1f - smoothstep(0f, PlayerTransitionSpec.RIM_FADE_END, x),
        nav = 1f - smoothstep(0f, PlayerTransitionSpec.NAV_FADE_END, x),
        corner = smoothstep(0f, PlayerTransitionSpec.CORNER_FADE_END, x),
    )
}
