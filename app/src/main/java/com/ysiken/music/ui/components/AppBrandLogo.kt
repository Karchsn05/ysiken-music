package com.ysiken.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ysiken.music.ui.theme.LocalAppTheme

private val PlayStroke = Stroke(width = 40f, join = StrokeJoin.Round)
private val HandOutlineStroke = Stroke(width = 42f, cap = StrokeCap.Round, join = StrokeJoin.Round)

private val LogoPlayPath by lazy(LazyThreadSafetyMode.PUBLICATION) {
    Path().apply {
        moveTo(405f, 303f)
        lineTo(750f, 510f)
        lineTo(405f, 717f)
        close()
    }
}

private val LogoHandPath by lazy(LazyThreadSafetyMode.PUBLICATION) {
    Path().apply {
        moveTo(369f, 535f)
        lineTo(369f, 477f)
        arcTo(Rect(Offset(415f, 477f), 46f), 180f, 180f, false)
        lineTo(461f, 257f)
        arcTo(Rect(Offset(502.5f, 257f), 41.5f), 180f, 180f, false)
        lineTo(544f, 518f)
        arcTo(Rect(Offset(586f, 518f), 42f), 180f, 180f, false)
        lineTo(628f, 544f)
        arcTo(Rect(Offset(663.5f, 544f), 35.5f), 180f, 180f, false)
        lineTo(699f, 690f)
        lineTo(673f, 814f)
        lineTo(440f, 814f)
        cubicTo(380f, 814f, 330f, 775f, 300f, 725f)
        cubicTo(286f, 704f, 277f, 678f, 276f, 650f)
        cubicTo(276f, 610f, 296f, 580f, 326f, 553f)
        cubicTo(340f, 541f, 354f, 536f, 369f, 535f)
        close()
    }
}

private val LogoFingersPath by lazy(LazyThreadSafetyMode.PUBLICATION) {
    Path().apply {
        moveTo(461f, 477f); lineTo(461f, 539f)
        moveTo(544f, 518f); lineTo(544f, 564f)
        moveTo(628f, 544f); lineTo(628f, 594f)
        moveTo(369f, 535f); lineTo(369f, 644f)
    }
}

/**
 * Ysiken Music resmi vektörel marka amblemi (REV13 Görev A):
 * - Katman 1 (Altta): Beyaz yuvarlak köşeli Oynat Üçgeni.
 * - Katman 2 (Ortada): Temanın aksan rengiyle dinamik boyanan El dolgusu.
 * - Katman 3 (Üstte): Net siyah dış kontür ve parmak araları ayrım çizgileri (daima siyah).
 *
 * Her boyutta keskin ve düzgün ölçeklenir; ters katman ve kontür kaybı sorunları giderilmiştir.
 */
@Composable
fun AppBrandLogo(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    handColor: Color? = null,
) {
    val theme = LocalAppTheme.current
    val resolvedHandColor = handColor ?: theme.primaryAccent

    Box(modifier = modifier.size(size).testTag("app_brand_logo")) {
        Canvas(modifier = Modifier.size(size)) {
            drawAppBrandLogo(
                widthPx = this.size.width,
                heightPx = this.size.height,
                handColor = resolvedHandColor,
            )
        }
    }
}

internal fun DrawScope.drawAppBrandLogo(
    widthPx: Float,
    heightPx: Float,
    handColor: Color,
) {
    // 720x720 vektör uzayına göre ölçekleme (-152, -155 ötelemesi dahil)
    val scale = minOf(widthPx, heightPx) / 720f
    if (scale <= 0f) return
    withTransform({
        scale(scale, scale, Offset.Zero)
        translate(-152f, -155f)
    }) {
        // 1. Katman: Oynat üçgeni (beyaz dolgu + beyaz kalın kontür)
        drawPath(LogoPlayPath, Color.White)
        drawPath(
            LogoPlayPath,
            Color.White,
            style = PlayStroke,
        )

        // 2. Katman: El dolgusu (temaya göre dinamik aksan rengi)
        drawPath(LogoHandPath, handColor)

        // 3. Katman: El siyah dış kontürü
        drawPath(
            LogoHandPath,
            Color.Black,
            style = HandOutlineStroke,
        )

        // 4. Katman: Parmak araları ve başparmak ayrım çizgileri (siyah)
        drawPath(
            LogoFingersPath,
            Color.Black,
            style = HandOutlineStroke,
        )
    }
}
