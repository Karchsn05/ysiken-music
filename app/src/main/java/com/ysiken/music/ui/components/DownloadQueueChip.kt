// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ysiken.music.data.downloader.DownloadQueueState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Kutucuğu aşağı kaydırarak durdurma eşiği. */
private const val DISMISS_DRAG_DP = 88

/**
 * Görev J — aşağı kaydırarak durdurma akışının SAF durum makinesi (unit test kontratı):
 *
 *   LIVE ──requestStop()──▶ STOPPING ──undo()──▶ RESTORED ──settle()──▶ LIVE
 *                             │  (1 sn Geri Al penceresi)
 *                             └─undoWindowElapsed()─▶ STOPPED ──settle()──▶ LIVE
 *
 * Zamanlayıcılar UI tarafında (LaunchedEffect + delay) çalışır; makine yalnız
 * geçiş kurallarını bilir → JUnit4 ile sanal zaman gerektirmeden test edilir.
 */
class DownloadStopFlow(
    private val onStop: () -> Unit = {},
    private val onUndo: () -> Unit = {},
) {
    enum class Phase { LIVE, STOPPING, STOPPED, RESTORED }

    private val _phase = MutableStateFlow(Phase.LIVE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** Eşik aşıldı: kuyruğu kes ([onStop] → cancelPendingAll) + Geri Al penceresini aç. */
    fun requestStop() {
        if (_phase.value != Phase.LIVE) return
        _phase.value = Phase.STOPPING
        onStop()
    }

    /** Pencere içinde Geri Al: kuyruğu geri yükle ([onUndo] → restorePending). */
    fun undo() {
        if (_phase.value != Phase.STOPPING) return
        _phase.value = Phase.RESTORED
        onUndo()
    }

    /** Pencere boşa geçti: durdurma kesinleşir, undo artık etkisizdir. */
    fun undoWindowElapsed() {
        if (_phase.value == Phase.STOPPING) _phase.value = Phase.STOPPED
    }

    /** Kısa bilgi gösterimi bitti: makine canlı kuyruk görünümüne döner. */
    fun settle() {
        if (_phase.value == Phase.STOPPED || _phase.value == Phase.RESTORED) _phase.value = Phase.LIVE
    }

    companion object {
        /** Kullanıcı isteği: Geri Al tuşu 1 SN görünür; dolarsa indirmeler durur. */
        const val UNDO_WINDOW_MS = 1_000L

        /** "Durduruldu / Geri yüklendi" kısa gösterimi, sonra kutucuk kaybolur. */
        const val SETTLED_MESSAGE_MS = 1_200L
    }
}

/**
 * Görev J — mini oynatıcı indiriliyor kutucuğu:
 * - Kuyruk boş değilken görünür: "↓ İndiriliyor · N sırada" + o an indirilen şarkı.
 * - KONUM (MainActivity çapası): oynatma yoksa mini oynatıcının yerinde, varsa
 *   mini oynatıcının üzerinde; tam oynatıcı açıksa gizlenir ([anchorVisible]).
 * - AŞAĞI KAYDIRMA: eşiği geçince "İndirmeler durduruluyor…" + 1 sn "Geri Al";
 *   pencere dolarsa "İndirmeler durduruldu" kısa gösterim ve çıkış.
 * - Animasyonlar: giriş expand+fade, sürüklemede offset+alpha takibi, bırakışta
 *   spring yaylanma, metin geçişleri slide+fade (frame bütçesine dikkatli).
 */
@Composable
fun DownloadQueueChip(
    queue: DownloadQueueState,
    glassTint: () -> Color = { Color.Unspecified },
    backdrop: com.kyant.backdrop.Backdrop?,
    anchorVisible: Boolean = true,
    onStopDownloads: () -> Unit,
    onRestoreDownloads: () -> Unit,
    modifier: Modifier = Modifier,
    // Tam oynatıcı açılırken mini bar ile birlikte solma (deferred okuma —
    // sürükleme frame'lerinde recomposition yok; 0 = görünür).
    sheetProgress: () -> Float = { 0f },
) {
    val stopFlow = remember { DownloadStopFlow(onStop = onStopDownloads, onUndo = onRestoreDownloads) }
    val phase by stopFlow.phase.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current

    // Kutucuk: kuyrukta iş varken ya da durdurma/geri-al akışı sürerken görünür.
    val visible = anchorVisible && (queue.isActive || phase != DownloadStopFlow.Phase.LIVE)

    // Zamanlayıcılar: 1 sn Geri Al penceresi + durduruldu/geri-yüklendi kısa gösterimi.
    LaunchedEffect(phase) {
        when (phase) {
            DownloadStopFlow.Phase.STOPPING -> {
                delay(DownloadStopFlow.UNDO_WINDOW_MS)
                stopFlow.undoWindowElapsed()
            }
            DownloadStopFlow.Phase.STOPPED, DownloadStopFlow.Phase.RESTORED -> {
                delay(DownloadStopFlow.SETTLED_MESSAGE_MS)
                stopFlow.settle()
            }
            DownloadStopFlow.Phase.LIVE -> Unit
        }
    }

    val dragOffset = remember { Animatable(0f) }
    val dragChannel = remember { kotlinx.coroutines.channels.Channel<Float>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(dragChannel) {
        for (target in dragChannel) {
            dragOffset.snapTo(target)
        }
    }
    val dismissThresholdPx = with(density) { DISMISS_DRAG_DP.dp.toPx() }

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(tween(220)),
        exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(tween(180)),
        modifier = modifier,
    ) {
        GlassSurface(
            backdrop = backdrop,
            shape = RoundedCornerShape(22.dp),
            tintProducer = glassTint,
            useBlur = false,
            modifier = Modifier
                .padding(horizontal = 14.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    // Sürüklerken kutucuk parmakla aşağı kayar, hafifçe solar;
                    // tam oynatıcı yükselirken mini bar gibi aşağı kayarak kaybolur.
                    val p = sheetProgress()
                    translationY = dragOffset.value + (p * 50f)
                    alpha = ((1f - dragOffset.value / 220f).coerceIn(0.25f, 1f)) *
                        (1f - (p / 0.25f)).coerceIn(0f, 1f)
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            if (phase == DownloadStopFlow.Phase.LIVE) {
                                dragChannel.trySend((dragOffset.value + dragAmount).coerceAtLeast(0f))
                            }
                        },
                        onDragEnd = {
                            coroutineScope.launch {
                                if (phase == DownloadStopFlow.Phase.LIVE && dragOffset.value >= dismissThresholdPx) {
                                    // Eşik aşıldı: anında kuyruk kesilir + 1 sn Geri Al penceresi açılır.
                                    stopFlow.requestStop()
                                    dragOffset.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
                                } else if (dragOffset.value > 0f) {
                                    // Eşik altında bırakıldı: yaylanarak geri.
                                    dragOffset.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            coroutineScope.launch {
                                dragOffset.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                            }
                        },
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when (phase) {
                            DownloadStopFlow.Phase.LIVE -> Icons.Filled.Download
                            DownloadStopFlow.Phase.STOPPING -> Icons.Filled.Stop
                            DownloadStopFlow.Phase.STOPPED -> Icons.Filled.Check
                            DownloadStopFlow.Phase.RESTORED -> Icons.Filled.Restore
                        },
                        contentDescription = null,
                        tint = if (phase == DownloadStopFlow.Phase.LIVE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.White.copy(alpha = 0.85f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                    // Gerçek ilerleme: o an indirilen şarkının yüzdesi (canlı veri).
                    if (phase == DownloadStopFlow.Phase.LIVE && queue.currentTitle != null) {
                        CircularProgressIndicator(
                            progress = { queue.currentProgress / 100f },
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                AnimatedContent(
                    targetState = phase,
                    transitionSpec = {
                        (fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                            (fadeOut(tween(110)) + slideOutVertically(tween(160)) { it / 4 })
                    },
                    label = "download_chip_phase",
                    modifier = Modifier.weight(1f),
                ) { targetPhase ->
                    when (targetPhase) {
                        DownloadStopFlow.Phase.LIVE -> {
                            val headline = when {
                                queue.currentTitle != null && queue.pending.isNotEmpty() ->
                                    "İndiriliyor · ${queue.pending.size} sırada"
                                queue.currentTitle != null -> "İndiriliyor"
                                queue.pending.isNotEmpty() -> "Kuyrukta · ${queue.pending.size} şarkı"
                                else -> "İndiriliyor"
                            }
                            Column {
                                Text(
                                    text = headline,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.65f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                queue.currentTitle?.let { title ->
                                    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = if (isLowSpec) Modifier else Modifier.basicMarquee(iterations = 1),
                                    )
                                }
                            }
                        }
                        DownloadStopFlow.Phase.STOPPING -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "İndirmeler durduruluyor…",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { stopFlow.undo() },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text(
                                    text = "Geri Al",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        DownloadStopFlow.Phase.STOPPED -> Text(
                            text = "İndirmeler durduruldu",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                        )
                        DownloadStopFlow.Phase.RESTORED -> Text(
                            text = "Kuyruk geri yüklendi",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DownloadQueueChip(
    queue: DownloadQueueState,
    glassTint: Color,
    backdrop: com.kyant.backdrop.Backdrop?,
    anchorVisible: Boolean = true,
    onStopDownloads: () -> Unit,
    onRestoreDownloads: () -> Unit,
    modifier: Modifier = Modifier,
    sheetProgress: () -> Float = { 0f },
) {
    DownloadQueueChip(
        queue = queue,
        glassTint = { glassTint },
        backdrop = backdrop,
        anchorVisible = anchorVisible,
        onStopDownloads = onStopDownloads,
        onRestoreDownloads = onRestoreDownloads,
        modifier = modifier,
        sheetProgress = sheetProgress,
    )
}
