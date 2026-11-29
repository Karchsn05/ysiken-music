package com.ysiken.music.ui.cover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ysiken.music.ui.components.AppBrandLogo

private val BgTop = Color(0xFF160B0E)
private val BgBottom = Color(0xFF0B0A0D)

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

    val containerModifier = if (frameless) {
        modifier
            .aspectRatio(1f)
            .drawWithCache {
                val glow = Brush.radialGradient(
                    0f to primary.copy(alpha = 0.28f),
                    0.50f to primary.copy(alpha = 0.08f),
                    1f to Color.Transparent,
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
            .clip(RoundedCornerShape(cornerRadius))
            .drawWithCache {
                val bg = Brush.verticalGradient(listOf(BgTop, BgBottom))
                val glow = Brush.radialGradient(
                    0f to primary.copy(alpha = 0.25f),
                    0.55f to primary.copy(alpha = 0.06f),
                    1f to Color.Transparent,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                    radius = size.minDimension * 0.70f,
                )
                onDrawBehind {
                    drawRect(bg)
                    drawRect(glow)
                }
            }
    }

    Box(
        modifier = containerModifier,
        contentAlignment = Alignment.Center,
    ) {
        AppBrandLogo(
            size = logoSize,
        )
    }
}
