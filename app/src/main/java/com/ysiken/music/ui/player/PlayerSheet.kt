// FIX-4/1: Player frame path optimizasyonlari (brush cache, tekil dolgu, ayri cizim node'u)
// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.player

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun PlayerSheet(
    state: PlayerSheetState,
    miniBounds: Rect, // px, root koordinatı — onGloballyPositioned ile ÖLÇÜLÜR
    glassTint: () -> Color = { Color.Unspecified },
    solidColor: () -> Color = { Color(0xFF0F0F12) }, // büyük oynatıcı zemini (kapaktan türetilmiş koyu renk)
    isPlaying: Boolean,
    fraction: () -> Float, // şarkı ilerlemesi 0..1; lambda → recomposition yok
    onDismissMini: (() -> Unit)? = null,
    mini: @Composable BoxScope.(dragModifier: Modifier) -> Unit,
    full: @Composable BoxScope.(dragModifier: Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val miniCornerPx = with(density) { 22.dp.toPx() }
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()

    var origin by remember { mutableStateOf(Offset.Zero) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned(onGloballyPositioned = { c ->
                origin = c.positionInRoot()
                rootSize = c.findRootCoordinates().size
            })
    ) {
        if (rootSize == IntSize.Zero) return@Box

        val miniDismissOffset = remember { Animatable(0f) }
        val miniDismissAlpha = remember {
            derivedStateOf { (1f - (miniDismissOffset.value / 180f)).coerceIn(0f, 1f) }
        }

        val miniLocal = { miniBounds.translate(-origin) }
        val fullLocal = { Rect(-origin.x, -origin.y, -origin.x + rootSize.width, -origin.y + rootSize.height) }
        val dragRange = (miniBounds.top - 0f).coerceAtLeast(1f)
        val fullDragModifier = Modifier.fullSheetDraggable(state, dragRange)
        val miniDragModifier = Modifier.miniSheetDraggable(state, dragRange, miniDismissOffset, onDismissMini)

        // Full ağaç yalnızca sürükleme veya geçiş sırasında compose edilir;
        // kapalıyken ağır içerik önceden ısıtılmaz.
        val showFull by remember {
            derivedStateOf {
                state.isDragging ||
                    state.progress.value > 0.001f ||
                    state.progress.isRunning
            }
        }
        val showMini by remember {
            derivedStateOf { state.isDragging || state.progress.value < 0.999f || state.progress.isRunning }
        }
        val isOpen by remember { derivedStateOf { state.progress.value > 0.02f } }

        // Predictive back: geri kaydırma → pencere parmakla küçülür; onaylanırsa mini'ye gömülür.
        PredictiveBackHandler(enabled = isOpen) { events ->
            try {
                events.collect { e -> state.progress.snapTo(1f - 0.45f * e.progress) }
                state.collapse()
            } catch (c: CancellationException) {
                withContext(NonCancellable) { state.expand() }
            }
        }

        // REV11 Görev F — KONFİG DEĞİŞİMİ TEK-SETTLE GUARD'I: wm size / BT fare
        // bağlama-çıkarma gibi YERİNDE konfig değişimlerinde (Activity yeniden
        // kurulmadan) sheet'i en yakın çıpaya tek snap ile indir ve salınım
        // gözcüsüne kısa hold aç (settleAfterConfigurationChange dokümanı).
        // İlk kompozisyon atlanır: seenConfig kilitli remember, activity
        // yeniden kurulumunda taze instance ile sıfırlanır → yeniden kurulumda
        // playerExpanded→expand yolu (MainActivity Effect-A) bozulmaz.
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val seenConfig = remember { mutableStateOf<android.content.res.Configuration?>(null) }
        LaunchedEffect(configuration) {
            val previous = seenConfig.value
            seenConfig.value = configuration
            if (previous != null && previous != configuration) {
                state.settleAfterConfigurationChange()
            }
        }

        val miniClipShape = remember(miniCornerPx) { PlayerHardwareClipShape(miniCornerPx) }

        // Mini ilerleme çizgisi 4 Hz yeterli: çizgi şarkı boyunca ~1-2 px/250 ms ilerler.
        // Tam oynatıcı scrubber'ı paylaşılan SmoothFraction'ı kullanmaya devam eder.
        val coarseMiniFraction = androidx.compose.runtime.produceState(
            initialValue = fraction(),
            isPlaying,
        ) {
            if (!isPlaying) return@produceState
            while (isPlaying) {
                kotlinx.coroutines.delay(250L)
                value = fraction()
            }
        }

        Box(
            Modifier
                // 1) KONUM + BOYUT: 4 kenar bagimsiz lerp -> fullLocal ve miniLocal arasinda donusum
                .layout { measurable, c ->
                    val p = state.progress.value.coerceIn(0f, 1f)
                    val m = miniLocal(); val f = fullLocal()
                    val w = lerp(m.width, f.width, p).roundToInt().coerceAtLeast(0)
                    val h = lerp(m.height, f.height, p).roundToInt().coerceAtLeast(0)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(c.maxWidth, c.maxHeight) {
                        val pPlace = state.progress.value.coerceIn(0f, 1f)
                        val downOffset = if (pPlace < 0.05f) miniDismissOffset.value else 0f
                        val l = lerp(m.left, f.left, pPlace)
                        val t = lerp(m.top, f.top, pPlace) + downOffset
                        placeable.place(l.roundToInt(), t.roundToInt())
                    }
                }
                // 2) KESME: Donanım hızlandırmalı RRect kırpması (Skia CPU yazılımsal scan-converter fallback'ini sıfırlar)
                .graphicsLayer {
                    val p = state.progress.value.coerceIn(0f, 1f)
                    val alphas = playerTransitionAlphas(p)
                    val r = (miniCornerPx * (1f - alphas.corner)).coerceAtLeast(0f)
                    shape = when {
                        r <= 0.5f -> androidx.compose.ui.graphics.RectangleShape
                        r == miniCornerPx -> miniClipShape
                        else -> PlayerHardwareClipShape(r)
                    }
                    clip = true
                    if (p < 0.05f) {
                        alpha = miniDismissAlpha.value
                        compositingStrategy = if (alpha < 1f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    } else {
                        alpha = 1f
                        compositingStrategy = CompositingStrategy.Auto
                    }
                }
                // 4) GOVDE + SPEKULER KENAR: statik yuvarlatilmis dikdortgen
                .drawWithCache {
                    val glassBrush = if (isLowSpec) null else Brush.verticalGradient(
                        listOf(
                            com.ysiken.music.ui.components.GlassColors.White05,
                            Color(0x05FFFFFF),
                            com.ysiken.music.ui.components.GlassColors.White05,
                        )
                    )
                    val rimBrush = if (isLowSpec) null else Brush.linearGradient(
                        0.00f to com.ysiken.music.ui.components.GlassColors.White70,
                        0.30f to com.ysiken.music.ui.components.GlassColors.White08,
                        0.70f to com.ysiken.music.ui.components.GlassColors.White08,
                        1.00f to com.ysiken.music.ui.components.GlassColors.White40,
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    )
                    val stroke = Stroke(if (isLowSpec) 1.dp.toPx() else 2.4.dp.toPx())
                    val lowSpecRimColor = Color.White.copy(alpha = 0.15f)

                    onDrawWithContent {
                        val p = state.progress.value.coerceIn(0f, 1f)
                        val alphas = playerTransitionAlphas(p)
                        val glass = alphas.glass
                        if (glass > 0f && glassBrush != null) {
                            drawRect(glassBrush, alpha = glass)
                        }

                        drawContent()

                        val a = alphas.rim
                        if (a > 0f) {
                            val r = (miniCornerPx * (1f - alphas.corner)).coerceAtLeast(0f)
                            if (isLowSpec) {
                                drawRoundRect(
                                    color = lowSpecRimColor,
                                    cornerRadius = CornerRadius(r, r),
                                    alpha = a,
                                    style = stroke,
                                )
                            } else if (rimBrush != null) {
                                drawRoundRect(
                                    brush = rimBrush,
                                    cornerRadius = CornerRadius(r, r),
                                    alpha = a,
                                    style = stroke,
                                )
                            }
                        }
                    }
                }
                // 5) Bos yerlere dokunus alttaki ekrana sizmasin
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            // FIX-4/1: Zemin ve ince ilerleme çizgisi ayrı Box node'unda (sadece bu node invalidate olur)
            Box(
                Modifier
                    .matchParentSize()
                    .drawWithCache {
                        // Mini bar zemini: tam oynatıcıdaki tint-siyah gradyanı YOK;
                        // yalnızca kapağın baskın tint rengi kullanılır.
                        val tint = glassTint()
                        val hasTint = tint != Color.Unspecified && tint.alpha > 0.01f
                        onDrawBehind {
                            val p = state.progress.value.coerceIn(0f, 1f)
                            val alphas = playerTransitionAlphas(p)
                            val bgAlpha = 0.82f + 0.18f * alphas.solid
                            if (hasTint) {
                                drawRect(tint, alpha = bgAlpha)
                            } else {
                                drawRect(solidColor(), alpha = bgAlpha)
                            }

                            // Alt kenar ilerleme çubuğu: soluk ray + parlak dolgu + beyaz uç.
                            val glass = (1f - p * 1.6f).coerceIn(0f, 1f)
                            if (glass > 0f) {
                                val trackH = 3.dp.toPx()
                                val trackTop = size.height - trackH
                                drawRect(
                                    color = Color.White.copy(alpha = 0.10f),
                                    topLeft = Offset(0f, trackTop),
                                    size = Size(size.width, trackH),
                                    alpha = glass,
                                )
                                val rawFraction = if (isPlaying) coarseMiniFraction.value else fraction()
                                val progressPx = (size.width * rawFraction.coerceIn(0f, 1f))
                                    .coerceIn(0f, size.width)
                                if (progressPx > 0.5f) {
                                    val accent = if (hasTint) tint else Color.White
                                    val bright = androidx.compose.ui.graphics.lerp(accent, Color.White, 0.55f)
                                    drawRect(
                                        color = bright,
                                        topLeft = Offset(0f, trackTop),
                                        size = Size(progressPx, trackH),
                                        alpha = glass * 0.95f,
                                    )
                                }
                            }
                        }
                    }
            )

            if (showFull) {
                Box(
                    Modifier
                        // Buyuk icerik HER ZAMAN ekran boyutunda olculur (ezilmez);
                        // hareket ve alfa donanim katmaninda (graphicsLayer) islenir (sifir re-measure / sifir jank).
                        .layout { m, c ->
                            val pl = m.measure(Constraints.fixed(rootSize.width, rootSize.height))
                            layout(c.maxWidth, c.maxHeight) { pl.place(0, 0) }
                        }
                        .graphicsLayer {
                            val p = state.progress.value.coerceIn(0f, 1f)
                            val f = fullLocal()
                            val l = lerp(miniLocal().left, f.left, p)
                            translationX = f.left - l
                            // Sadece Draw aşamasında okunur: composition/layout yok.
                            alpha = playerTransitionAlphas(p).full
                        },
                ) { full(fullDragModifier) }
            }
            if (showMini) {
                Box(
                    Modifier
                        // Mini icerik HER ZAMAN mini boyutunda olculur (ezilmez / esnemez);
                        // gereksiz re-measure engellenir (sifir jank).
                        .layout { m, c ->
                            val miniW = miniLocal().width.roundToInt().coerceAtLeast(0)
                            val miniH = miniLocal().height.roundToInt().coerceAtLeast(0)
                            val pl = m.measure(Constraints.fixed(miniW, miniH))
                            layout(c.maxWidth, c.maxHeight) { pl.place(0, 0) }
                        }
                        .graphicsLayer {
                            // Mini, p=0.60'a kadar yumuşak söner; full ile örtüşür.
                            alpha = playerTransitionAlphas(state.progress.value).mini
                        },
                ) {
                    mini(miniDragModifier)
                }
            }
        }
    }
}

@Composable
fun PlayerSheet(
    state: PlayerSheetState,
    miniBounds: Rect,
    glassTint: Color,
    solidColor: Color,
    isPlaying: Boolean,
    fraction: () -> Float,
    onDismissMini: (() -> Unit)? = null,
    mini: @Composable BoxScope.(dragModifier: Modifier) -> Unit,
    full: @Composable BoxScope.(dragModifier: Modifier) -> Unit,
) {
    PlayerSheet(
        state = state,
        miniBounds = miniBounds,
        glassTint = { glassTint },
        solidColor = { solidColor },
        isPlaying = isPlaying,
        fraction = fraction,
        onDismissMini = onDismissMini,
        mini = mini,
        full = full,
    )
}

@androidx.compose.runtime.Immutable
private class PlayerHardwareClipShape(val radius: Float) : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        val r = radius.coerceIn(0f, minOf(size.width, size.height) / 2f)
        return androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom = size.height,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
            )
        )
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is PlayerHardwareClipShape && radius == other.radius)

    override fun hashCode(): Int = radius.hashCode()
}
