package com.ysiken.music.ui.eq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.ysiken.music.core.player.audio.EqGainCalculator
import com.ysiken.music.ui.theme.LocalAppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EqResponseCurve(
    bandGainsDb: List<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val accentColor = LocalAppTheme.current.primaryAccent
    val curvePoints = produceState(emptyList<Pair<Float, Float>>(), bandGainsDb) {
        value = withContext(Dispatchers.Default) {
            EqGainCalculator.computeCurvePoints(bandGainsDb, sampleRate = 48_000, pointCount = 100)
        }
    }.value

    val gridColor = remember { Color.White.copy(alpha = 0.08f) }
    val zeroDbColor = remember { Color.White.copy(alpha = 0.22f) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(110.dp),
    ) {
        val w = size.width
        val h = size.height

        // Range: -15 dB to +15 dB
        val minDb = -15f
        val maxDb = 15f
        val dbSpan = maxDb - minDb

        fun dbToY(db: Float): Float {
            val norm = (db - minDb) / dbSpan
            return h * (1f - norm.coerceIn(0f, 1f))
        }

        // Horizontal Grid lines: -10 dB, 0 dB, +10 dB
        val yPlus10 = dbToY(10f)
        val yZero = dbToY(0f)
        val yMinus10 = dbToY(-10f)

        drawLine(gridColor, Offset(0f, yPlus10), Offset(w, yPlus10), strokeWidth = 1.dp.toPx())
        drawLine(zeroDbColor, Offset(0f, yZero), Offset(w, yZero), strokeWidth = 1.5.dp.toPx())
        drawLine(gridColor, Offset(0f, yMinus10), Offset(w, yMinus10), strokeWidth = 1.dp.toPx())

        if (curvePoints.isNotEmpty()) {
            val strokePath = Path()
            val fillPath = Path()

            val firstPoint = curvePoints.first()
            val startX = firstPoint.first * w
            val startY = dbToY(firstPoint.second)

            strokePath.moveTo(startX, startY)
            fillPath.moveTo(startX, yZero)
            fillPath.lineTo(startX, startY)

            for (i in 1 until curvePoints.size) {
                val pt = curvePoints[i]
                val px = pt.first * w
                val py = dbToY(pt.second)
                strokePath.lineTo(px, py)
                fillPath.lineTo(px, py)
            }

            fillPath.lineTo(w, yZero)
            fillPath.close()

            // Soft glow fill under response curve
            val fillBrush = Brush.verticalGradient(
                colors = listOf(
                    if (enabled) accentColor.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                startY = minOf(startY, yZero),
                endY = maxOf(startY, yZero) + 30.dp.toPx(),
            )
            drawPath(fillPath, brush = fillBrush)

            // Main response curve stroke
            drawPath(
                path = strokePath,
                color = if (enabled) accentColor else Color.White.copy(alpha = 0.4f),
                style = Stroke(
                    width = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                ),
            )
        }
    }
}
