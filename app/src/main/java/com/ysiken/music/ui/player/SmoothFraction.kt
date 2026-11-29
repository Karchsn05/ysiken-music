// FIX-4/1: Yarim piksel esik optimizasyonu (120 Hz gereksiz invalidation engellendi)
package com.ysiken.music.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * ExoPlayer'dan gelen periyodik positionMs güncellemelerini
 * her frame'de pürüzsüzce ekstrapole ederek 0..1 aralığında akıcı fraction üretir.
 * Seek durumlarında (>1500ms fark) doğrudan snap eder; normal oynatmada ise
 * frame elapsed ile ilerletir ve ufak drift'i (diff * 0.05) pürüzsüzce sönümler.
 * Recomposition tetiklemez; akışlar LaunchedEffect içinde dinlenir.
 *
 * Optimizasyonlar:
 * 1. Oynatma duraklatıldığında veya süre <= 0 olduğunda `combine(...).first { ... }` ile
 *    VSYNC döngüsü tamamen askıya alınır; sıfır CPU / GPU VSYNC tüketimi sağlanır.
 * 2. 120 FPS akıcılığını (8.33ms pacing) hiçbir şarkı süresinde bozmadan,
 *    gereksiz snapshot state yazımlarını süreye uyarlanan dinamik eşik ile engeller.
 * 3. İlk açılışta StateFlow'daki anlık değerleri okuyarak 0f zıplamasını (flash) önler.
 */
@Composable
fun rememberSmoothFraction(
    positionMsFlow: StateFlow<Long>,
    durationMsFlow: StateFlow<Long>,
    isPlayingFlow: StateFlow<Boolean>,
    minWriteIntervalMs: Long = 0L,
): State<Float> {
    val initialFraction = remember {
        safeFraction(positionMsFlow.value.toDouble(), durationMsFlow.value.toDouble())
    }
    val fraction = remember { mutableFloatStateOf(initialFraction) }

    LaunchedEffect(positionMsFlow, durationMsFlow, isPlayingFlow, minWriteIntervalMs) {
        var isPlaying = isPlayingFlow.value
        var duration = durationMsFlow.value
        var currentPosMs = positionMsFlow.value.toDouble()
        var drift = 0.0
        var lastFrameNanos = 0L
        var lastWriteNanos = 0L

        if (duration > 0L) {
            val f = safeFraction(currentPosMs, duration.toDouble())
            if (abs(fraction.floatValue - f) >= 1e-6f) {
                fraction.floatValue = f
            }
        }

        coroutineScope {
            // 1. Durum toplayıcı: ExoPlayer'dan gelen ham pozisyonları ve durumları dinler
            launch {
                combine(
                    positionMsFlow,
                    durationMsFlow,
                    isPlayingFlow,
                ) { pos, dur, playing -> Triple(pos, dur, playing) }
                    .collect { (rawPos, newDur, newPlaying) ->
                        val wasPlaying = isPlaying
                        val prevDur = duration
                        isPlaying = newPlaying
                        duration = newDur

                        if (newDur <= 0L) {
                            currentPosMs = 0.0
                            drift = 0.0
                            lastFrameNanos = 0L
                            if (fraction.floatValue != 0f) {
                                fraction.floatValue = 0f
                            }
                            return@collect
                        }

                        if (!newPlaying) {
                            currentPosMs = rawPos.toDouble()
                            drift = 0.0
                            lastFrameNanos = 0L
                            val pausedFraction = safeFraction(rawPos.toDouble(), newDur.toDouble())
                            if (abs(fraction.floatValue - pausedFraction) >= 1e-6f) {
                                fraction.floatValue = pausedFraction
                            }
                            return@collect
                        }

                        if (!wasPlaying || prevDur != newDur) {
                            // Duraklatmadan devam edildi veya şarkı değişti
                            currentPosMs = rawPos.toDouble()
                            drift = 0.0
                            lastFrameNanos = 0L
                            val resumedFraction = safeFraction(rawPos.toDouble(), newDur.toDouble())
                            if (abs(fraction.floatValue - resumedFraction) >= 1e-6f) {
                                fraction.floatValue = resumedFraction
                            }
                            return@collect
                        }

                        val diff = rawPos - currentPosMs
                        if (abs(diff) > 1500L) {
                            // Seek durumu (>1500ms fark) -> doğrudan snap et
                            currentPosMs = rawPos.toDouble()
                            drift = 0.0
                            lastFrameNanos = 0L
                            val seekFraction = safeFraction(rawPos.toDouble(), newDur.toDouble())
                            if (abs(fraction.floatValue - seekFraction) >= 1e-6f) {
                                fraction.floatValue = seekFraction
                            }
                        } else {
                            // Normal oynatma -> geri zıplama olmadan ufak drift'i sönümle
                            drift = diff
                        }
                    }
            }

            // 2. 120 FPS pürüzsüz frame enterpolasyon döngüsü (nanosaniye VSYNC hassasiyeti)
            launch {
                while (isActive) {
                    if (!isPlaying || !isPlayingFlow.value || duration <= 0L || durationMsFlow.value <= 0L) {
                        // Oynatma duraklatıldığında veya süre <= 0 olduğunda VSYNC tüketimini tamamen durdur ve aktif oynatmayı bekle
                        combine(isPlayingFlow, durationMsFlow) { playing, dur -> playing && dur > 0L }
                            .first { it }
                        isPlaying = isPlayingFlow.value
                        duration = durationMsFlow.value
                        currentPosMs = positionMsFlow.value.toDouble()
                        drift = 0.0
                        lastFrameNanos = 0L
                        val resumedFraction = safeFraction(currentPosMs, duration.toDouble())
                        if (abs(fraction.floatValue - resumedFraction) >= 1e-6f) {
                            fraction.floatValue = resumedFraction
                        }
                    }

                    withFrameNanos { frameTimeNanos ->
                        if (isPlaying && isPlayingFlow.value && duration > 0L) {
                            val dtMs = if (lastFrameNanos == 0L) {
                                0.0
                            } else {
                                ((frameTimeNanos - lastFrameNanos) / 1_000_000.0).coerceIn(0.0, 100.0)
                            }
                            lastFrameNanos = frameTimeNanos

                            // Ufak drift'i (diff * 0.05) pürüzsüzce sönümle
                            val correction = drift * 0.05
                            drift -= correction
                            currentPosMs = (currentPosMs + dtMs + correction).coerceIn(0.0, duration.toDouble())
                            val newFraction = safeFraction(currentPosMs, duration.toDouble())

                            // FIX-4/1: yarım pikselden küçük ilerlemeleri yazma (120 Hz'de gereksiz invalidation önlenir)
                            // Eski formül (4.0/duration) 240s'lik parçada ~1.67e-5 eşik üretiyordu;
                            // frame başına delta ~3.47e-5 olduğundan her frame yazılıyordu.
                            val updateThreshold = (0.5f / 1080f).coerceAtLeast(1f / 4096f) // ≈ 4.6e-4
                            val intervalDue = minWriteIntervalMs <= 0L ||
                                frameTimeNanos - lastWriteNanos >= minWriteIntervalMs * 1_000_000L
                            if (intervalDue && abs(fraction.floatValue - newFraction) >= updateThreshold) {
                                fraction.floatValue = newFraction
                                lastWriteNanos = frameTimeNanos
                            }
                        }
                    }
                }
            }
        }
    }

    return fraction
}

fun safeFraction(numerator: Double, denominator: Double): Float {
    if (denominator <= 0.0 || numerator.isNaN() || denominator.isNaN()) return 0f
    val f = (numerator / denominator).toFloat()
    return if (f.isNaN() || f.isInfinite()) 0f else f.coerceIn(0f, 1f)
}

