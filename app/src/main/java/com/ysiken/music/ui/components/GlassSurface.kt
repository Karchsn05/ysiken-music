// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop

/**
 * Liquid glass yüzeyi — tek geçişli düz tint + 1 dp hafif kenarlık.
 *
 * BİLİNÇLİ KISIT (2026-10-02, kullanıcı onaylı): backdrop 1.0.0'ın
 * `Modifier.drawBackdrop` node'u Android 16 + Compose 1.9'ta RenderThread'de
 * stack overflow ile uygulamayı çökertiyor (tombstone: pinImages, 512 kare).
 * Bu yüzden yüzeyler backdrop yerine tint fallback çiziyor.
 *
 * Tüm segmentler aynı ucuz yolu kullanır: HIGH'daki ek graphicsLayer (FBO)
 * ve 2.4 dp gradyan rim kaldırıldı; RenderThread'e ek RenderNode yükü yok.
 * `backdrop`/`useBlur` parametreleri API uyumluluğu için korunur.
 */
@Composable
fun GlassSurface(
    backdrop: Backdrop? = null,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    tint: Color = Color.Unspecified,
    tintProducer: (() -> Color)? = null,
    useBlur: Boolean = true,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val fallback = MaterialTheme.colorScheme.surfaceContainer

    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val activeTint = tintProducer?.invoke() ?: tint
                val resolved = if (activeTint.isUnspecified || activeTint == Color.Transparent) fallback else activeTint
                drawRect(resolved.copy(alpha = 0.85f))
            }
            // Tek-geçişli donanımsal 1.dp hafif kenarlık (sıfır shader yükü)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape),
        content = content,
    )
}
