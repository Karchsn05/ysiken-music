package com.ysiken.music.ui.eq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ysiken.music.core.player.audio.EqBands
import com.ysiken.music.ui.theme.LocalAppTheme
import kotlin.math.round

@Composable
fun EqBandFader(
    label: String,
    gainDb: Float,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val accentColor = LocalAppTheme.current.primaryAccent
    val trackBgColor = remember { Color.White.copy(alpha = 0.12f) }
    val centerLineColor = remember { Color.White.copy(alpha = 0.35f) }
    val disabledAlpha = if (enabled) 1f else 0.4f

    Column(
        modifier = modifier
            .width(44.dp)
            .defaultMinSize(minWidth = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label Hz, ${if (gainDb >= 0) "+" else ""}${String.format(java.util.Locale.US, "%.1f", gainDb)} dB"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = gainDb,
                    range = EqBands.MIN_DB..EqBands.MAX_DB,
                    steps = 48,
                )
                if (enabled) {
                    setProgress { targetValue ->
                        onGainChange(targetValue.coerceIn(EqBands.MIN_DB, EqBands.MAX_DB))
                        true
                    }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Gain display text
        val gainText = remember(gainDb) {
            val prefix = if (gainDb > 0.05f) "+" else ""
            prefix + String.format(java.util.Locale.US, "%.1f", gainDb)
        }
        Text(
            text = gainText,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
            color = if (enabled && gainDb != 0f) accentColor else Color.White.copy(alpha = 0.7f * disabledAlpha),
            maxLines = 1,
        )

        // Vertical Fader Canvas
        Canvas(
            modifier = Modifier
                .width(36.dp)
                .height(180.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        val trackHeight = size.height
                        val thumbPad = 12.dp.toPx()
                        val usableHeight = trackHeight - thumbPad * 2
                        val clampedY = (offset.y - thumbPad).coerceIn(0f, usableHeight)
                        val fraction = 1f - (clampedY / usableHeight) // 1f at top (+12dB), 0f at bottom (-12dB)
                        val rawDb = EqBands.MIN_DB + fraction * (EqBands.MAX_DB - EqBands.MIN_DB)
                        val steppedDb = (round(rawDb * 2f) / 2f).coerceIn(EqBands.MIN_DB, EqBands.MAX_DB)
                        onGainChange(steppedDb)
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures { change, _ ->
                        change.consume()
                        val trackHeight = size.height
                        val thumbPad = 12.dp.toPx()
                        val usableHeight = trackHeight - thumbPad * 2
                        val clampedY = (change.position.y - thumbPad).coerceIn(0f, usableHeight)
                        val fraction = 1f - (clampedY / usableHeight)
                        val rawDb = EqBands.MIN_DB + fraction * (EqBands.MAX_DB - EqBands.MIN_DB)
                        val steppedDb = (round(rawDb * 2f) / 2f).coerceIn(EqBands.MIN_DB, EqBands.MAX_DB)
                        onGainChange(steppedDb)
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val trackW = 6.dp.toPx()
            val trackX = (w - trackW) / 2f
            val thumbRadius = 9.dp.toPx()
            val thumbPad = 12.dp.toPx()
            val usableH = h - thumbPad * 2

            // Background Track
            drawRoundRect(
                color = trackBgColor,
                topLeft = Offset(trackX, thumbPad),
                size = Size(trackW, usableH),
                cornerRadius = CornerRadius(trackW / 2, trackW / 2),
            )

            // Center (0 dB) line
            val centerY = thumbPad + usableH / 2f
            drawLine(
                color = centerLineColor,
                start = Offset(trackX - 4.dp.toPx(), centerY),
                end = Offset(trackX + trackW + 4.dp.toPx(), centerY),
                strokeWidth = 1.5.dp.toPx(),
            )

            // Current thumb position
            val normFraction = (gainDb - EqBands.MIN_DB) / (EqBands.MAX_DB - EqBands.MIN_DB)
            val thumbY = thumbPad + usableH * (1f - normFraction)

            // Active fill from center line to thumb
            val fillTop = minOf(centerY, thumbY)
            val fillBottom = maxOf(centerY, thumbY)
            val fillHeight = fillBottom - fillTop
            if (fillHeight > 1f) {
                drawRoundRect(
                    color = if (enabled) accentColor.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.3f),
                    topLeft = Offset(trackX, fillTop),
                    size = Size(trackW, fillHeight),
                    cornerRadius = CornerRadius(trackW / 2, trackW / 2),
                )
            }

            // Outer thumb glow/border
            drawCircle(
                color = if (enabled) accentColor else Color.White.copy(alpha = 0.6f),
                radius = thumbRadius,
                center = Offset(w / 2f, thumbY),
            )
            // Inner thumb core
            drawCircle(
                color = Color.White,
                radius = thumbRadius * 0.45f,
                center = Offset(w / 2f, thumbY),
            )
        }

        // Center frequency label (31, 62, 125, 250, 500, 1k, etc.)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = Color.White.copy(alpha = 0.7f * disabledAlpha),
            maxLines = 1,
        )
    }
}
