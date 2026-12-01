package com.ysiken.music.ui.cover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ysiken.music.ui.components.AppBrandLogo
import com.ysiken.music.ui.components.drawAppBrandLogo
import com.ysiken.music.ui.theme.LocalAppTheme
import java.util.concurrent.ConcurrentHashMap

private val BgTop = Color(0xFF160B0E)
private val BgBottom = Color(0xFF0B0A0D)
private val BgBrush = Brush.verticalGradient(listOf(BgTop, BgBottom))
private val CoverShape8 = RoundedCornerShape(8.dp)
private val CoverShape10 = RoundedCornerShape(10.dp)
private val CoverShape14 = RoundedCornerShape(14.dp)
private val CoverShape16 = RoundedCornerShape(16.dp)
private val BrandLogoPainterCache = ConcurrentHashMap<Long, AppBrandLogoCoverPainter>()

/**
 * Sıfır recomposition / sıfır MutableState kapak fallback [Painter]'ı.
 * `AsyncImage(error = ..., fallback = ...)` üzerinde kullanılır; Coil yükleme
 * hatası aldığında Compose ağacını değiştirmeden doğrudan Canvas içinde
 * koyu zemin + radyal vurgu + [AppBrandLogo] çizer.
 */
internal class AppBrandLogoCoverPainter(
    private val primaryColor: Color,
    private val frameless: Boolean = false,
) : Painter() {

    private val glowStops = if (frameless) {
        arrayOf(
            0f to primaryColor.copy(alpha = 0.28f),
            0.50f to primaryColor.copy(alpha = 0.08f),
            1f to Color.Transparent,
        )
    } else {
        arrayOf(
            0f to primaryColor.copy(alpha = 0.25f),
            0.55f to primaryColor.copy(alpha = 0.06f),
            1f to Color.Transparent,
        )
    }

    private val glowCacheLock = Any()
    private val glowKeys = LongArray(16)
    private val glowBrushes = arrayOfNulls<Brush>(16)
    private var glowCount = 0
    private var glowCursor = 0

    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        val minDim = minOf(w, h)
        if (minDim <= 0f) return

        if (!frameless) {
            drawRect(BgBrush)
        }
        drawRect(getOrCreateGlowBrush(w, h, minDim))

        val logoPx = if (frameless) {
            96.dp.toPx().coerceAtMost(minDim * 0.70f)
        } else {
            (minDim * 0.48f).coerceIn(18.dp.toPx(), 48.dp.toPx()).coerceAtMost(minDim * 0.72f)
        }
        val left = (w - logoPx) * 0.5f
        val top = (h - logoPx) * 0.5f
        translate(left = left, top = top) {
            drawAppBrandLogo(
                widthPx = logoPx,
                heightPx = logoPx,
                handColor = primaryColor,
            )
        }
    }

    private fun getOrCreateGlowBrush(w: Float, h: Float, minDim: Float): Brush {
        val key = (w.toRawBits().toLong() shl 32) or (h.toRawBits().toLong() and 0xFFFFFFFFL)
        synchronized(glowCacheLock) {
            for (i in 0 until glowCount) {
                if (glowKeys[i] == key) {
                    glowBrushes[i]?.let { return it }
                }
            }
            val created = Brush.radialGradient(
                colorStops = glowStops,
                center = Offset(w * 0.5f, h * 0.5f),
                radius = minDim * (if (frameless) 0.65f else 0.70f),
            )
            val slot = if (glowCount < glowKeys.size) {
                glowCount++
            } else {
                val idx = glowCursor
                glowCursor = (glowCursor + 1) % glowKeys.size
                idx
            }
            glowKeys[slot] = key
            glowBrushes[slot] = created
            return created
        }
    }
}

fun brandLogoCoverPainter(primaryColor: Color, frameless: Boolean = false): Painter {
    val cacheKey = (primaryColor.toArgb().toLong() shl 1) or (if (frameless) 1L else 0L)
    return BrandLogoPainterCache.getOrPut(cacheKey) {
        AppBrandLogoCoverPainter(primaryColor = primaryColor, frameless = frameless)
    }
}

@Composable
fun rememberBrandLogoCoverPainter(frameless: Boolean = false): Painter {
    val primary = LocalAppTheme.current.primaryAccent
    return remember(primary, frameless) {
        brandLogoCoverPainter(primaryColor = primary, frameless = frameless)
    }
}

/**
 * Albüm kapağı olmayan şarkılar için hafif, statik ve sıfır CPU tüketen resmi logo fallback kapağı.
 * Merkezinde Ysiken Music'in resmi vektörel logosu ([AppBrandLogo]) yer alır.
 *
 * @param title Erişilebilirlik ve API uyumluluğu için tutulur.
 * @param artist Erişilebilirlik ve API uyumluluğu için tutulur.
 * @param modifier Dış düzen değiştiricisi.
 * @param isPlaying API uyumluluğu için tutulur; statik çizimde CPU harcamaz.
 * @param cornerRadius Kart köşeleri için yuvarlama yarıçapı.
 * @param frameless true ise dış kart çerçevesi olmadan doğrudan ekranda havada süzülür.
 */
@Composable
fun SongCover(
    title: String,
    artist: String,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    cornerRadius: Dp = 16.dp,
    frameless: Boolean = false,
    logoSize: Dp = if (frameless) 96.dp else 24.dp,
) {
    val primary = MaterialTheme.colorScheme.primary
    val glowStops = remember(primary, frameless) {
        if (frameless) {
            arrayOf(
                0f to primary.copy(alpha = 0.28f),
                0.50f to primary.copy(alpha = 0.08f),
                1f to Color.Transparent,
            )
        } else {
            arrayOf(
                0f to primary.copy(alpha = 0.25f),
                0.55f to primary.copy(alpha = 0.06f),
                1f to Color.Transparent,
            )
        }
    }
    val clipShape = when (cornerRadius) {
        8.dp -> CoverShape8
        10.dp -> CoverShape10
        14.dp -> CoverShape14
        16.dp -> CoverShape16
        else -> remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    }

    val containerModifier = if (frameless) {
        modifier
            .aspectRatio(1f)
            .drawWithCache {
                val glow = Brush.radialGradient(
                    colorStops = glowStops,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                    radius = size.minDimension * 0.65f,
                )
                onDrawBehind {
                    drawRect(glow)
                }
            }
    } else {
        modifier
            .aspectRatio(1f)
            .clip(clipShape)
            .drawWithCache {
                val glow = Brush.radialGradient(
                    colorStops = glowStops,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                    radius = size.minDimension * 0.70f,
                )
                onDrawBehind {
                    drawRect(BgBrush)
                    drawRect(glow)
                }
            }
    }

    Box(
        modifier = containerModifier.testTag("song_cover_fallback"),
        contentAlignment = Alignment.Center,
    ) {
        AppBrandLogo(
            size = logoSize,
        )
    }
}
