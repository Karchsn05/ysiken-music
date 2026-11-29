// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.ysiken.music.core.util.DevicePerformanceManager
import com.ysiken.music.ui.components.GlassColors
import kotlinx.coroutines.delay

@Composable
fun WaveformScrubber(
    fraction: () -> Float,
    onSeek: (Float) -> Unit,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    // State nesneleri Composition kapsamında okunmaz; doğrudan Draw aşamasında (onDrawBehind)
    // okunarak 120 Hz sürükleme boyunca Composition ve Layout aşamaları tamamen bypass edilir.
    val dragFractionState = remember { mutableStateOf<Float?>(null) }
    val settleTargetState = remember { mutableStateOf<Float?>(null) }
    val currentOnSeek by rememberUpdatedState(onSeek)
    val reusableTrackPath = remember { Path() }
    val isLowSpec = DevicePerformanceManager.rememberIsLowSpecDevice()

    val currentSettleTarget = settleTargetState.value
    LaunchedEffect(currentSettleTarget) {
        if (currentSettleTarget != null) {
            delay(350)
            settleTargetState.value = null
        }
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            // Donanım RenderNode izolasyonu: 120 Hz playhead ilerlemesi üst PlayerScreen katmanını kirletmez.
            .graphicsLayer()
            .pointerInput(Unit) {
                val inset = 6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun f(x: Float): Float {
                        val denom = size.width - 2 * inset
                        if (denom <= 0f) return 0f
                        val result = (x - inset) / denom
                        return if (result.isNaN() || result.isInfinite()) 0f else result.coerceIn(0f, 1f)
                    }
                    var currentTarget = f(down.position.x)
                    dragFractionState.value = currentTarget
                    horizontalDrag(down.id) { change ->
                        change.consume()
                        currentTarget = f(change.position.x)
                        dragFractionState.value = currentTarget
                    }
                    dragFractionState.value = null
                    settleTargetState.value = currentTarget
                    currentOnSeek(currentTarget)
                }
            }
            .drawWithCache {
                val thumbR = 6.dp.toPx() // sabit 12dp daire
                val trackStart = thumbR
                val trackW = size.width - 2 * thumbR
                val cy = size.height / 2f

                // Zero-GC: Path nesnesi yeniden tahsis edilmez, reset() ile sıfırlanıp tekrar kullanılır.
                reusableTrackPath.reset()
                val lineH = 3.5.dp.toPx()
                val r = lineH / 2f
                reusableTrackPath.addRoundRect(
                    RoundRect(trackStart, cy - r, trackStart + trackW, cy + r, CornerRadius(r)),
                )

                val dim = GlassColors.White24
                val glowHalf = 28.dp.toPx()
                val glowBrush = if (isLowSpec) null else Brush.horizontalGradient(
                    listOf(Color.Transparent, GlassColors.White60, Color.Transparent),
                    startX = -glowHalf,
                    endX = glowHalf,
                )
                val glowSize = Size(glowHalf * 2f, size.height)
                val glowTopLeft = Offset(-glowHalf, 0f)

                onDrawBehind {
                    val raw = dragFractionState.value ?: settleTargetState.value ?: fraction()
                    val shown = if (raw.isNaN() || raw.isInfinite()) 0f else raw.coerceIn(0f, 1f)
                    val px = trackStart + trackW * shown

                    // 1. Çalınmamış kısım (soluk beyaz çubuklar)
                    drawPath(reusableTrackPath, dim)

                    // 2. Çalınan kısım (vurgu renginde kesilerek boyanır)
                    clipRect(left = 0f, top = 0f, right = px, bottom = size.height) {
                        drawPath(reusableTrackPath, accent)
                    }

                    // 3. Playhead yumuşak ışık parlaması (Düşük donanımda clipPath ve gradient stencil yükü atlanır)
                    if (!isLowSpec && glowBrush != null) {
                        clipRect(left = trackStart, top = cy - r, right = trackStart + trackW, bottom = cy + r) {
                            drawContext.transform.translate(px, 0f)
                            try {
                                drawRect(
                                    brush = glowBrush,
                                    topLeft = glowTopLeft,
                                    size = glowSize,
                                )
                            } finally {
                                drawContext.transform.translate(-px, 0f)
                            }
                        }
                    }
                }
            }
    )
}

