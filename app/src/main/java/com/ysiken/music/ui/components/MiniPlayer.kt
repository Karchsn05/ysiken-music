// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.sp
import com.ysiken.music.R
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ysiken.music.core.player.NowPlaying
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.ui.cover.coverModel
import com.ysiken.music.ui.cover.rememberBrandLogoCoverPainter
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mini Oynatıcı Bileşeni:
 * - Sağa/sola kaydırırken önceki ve sonraki şarkılar çubukta 1:1 parmakla görünür.
 * - Çekme mesafesine göre şarkı başlığının yazı rengi canlı oynatma rengine (primary accent) dinamik dönüşür.
 * - Sola kaydırma sonraki şarkıya, sağa kaydırma doğrudan önceki şarkıya atlar (şarkıyı başa sarmadan).
 * - Oynat/Duraklat tuşu sabit kalır; dokunma büyük oynatıcıyı açar.
 */
@Composable
fun MiniPlayerContent(
    nowPlaying: NowPlaying,
    isPlaying: Boolean,
    playerConnection: PlayerConnection,
    modifier: Modifier = Modifier,
    isBuffering: Boolean = false,
    onClick: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    val isBrightTheme = appTheme.mode == com.ysiken.music.ui.theme.AppThemeMode.TURQUOISE ||
        appTheme.mode == com.ysiken.music.ui.theme.AppThemeMode.AMBER

    val queue by playerConnection.queue.collectAsStateWithLifecycle()
    val currentIndex = remember(queue, nowPlaying.videoId) {
        val idx = queue.indexOfFirst { it.videoId == nowPlaying.videoId }
        if (idx != -1) idx else queue.indexOfFirst { it.isCurrent }
    }
    val prevSong = remember(queue, currentIndex) {
        if (currentIndex > 0) queue[currentIndex - 1] else null
    }
    val nextSong = remember(queue, currentIndex) {
        if (currentIndex != -1 && currentIndex < queue.lastIndex) queue[currentIndex + 1] else null
    }

    val horizontalOffset = remember { Animatable(0f) }
    var trackAreaWidth by remember { mutableIntStateOf(0) }
    val dragChannel = remember { kotlinx.coroutines.channels.Channel<Float>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(dragChannel) {
        for (target in dragChannel) {
            horizontalOffset.snapTo(target)
        }
    }

    val songCoverModel = remember(nowPlaying.videoId, nowPlaying.localThumbPath, nowPlaying.localCoverPath, nowPlaying.thumbnail, nowPlaying.thumbnailHigh) {
        nowPlaying.coverModel(preferHighRes = false)
    }
    val nextCoverModel = remember(nextSong?.videoId, nextSong?.thumbnail) {
        nextSong?.coverModel()
    }
    val prevCoverModel = remember(prevSong?.videoId, prevSong?.thumbnail) {
        prevSong?.coverModel()
    }
    val onTogglePlayPause = remember(playerConnection) {
        { playerConnection.togglePlayPause() }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Şarkı Tanıtım ve Yatay Kaydırma Alanı
        Box(
            modifier = Modifier
                .weight(1f)
                .clipToBounds()
                .onSizeChanged { trackAreaWidth = it.width }
                .miniPlayerUnifiedGesture(
                    onClick = onClick,
                    onHorizontalDrag = { delta ->
                        val current = horizontalOffset.value
                        // Liste başında veya sonunda esneklik (rubber-band)
                        val effectiveDelta = when {
                            current < 0 && nextSong == null -> delta * 0.25f
                            current > 0 && prevSong == null -> delta * 0.25f
                            else -> delta
                        }
                        dragChannel.trySend(current + effectiveDelta)
                    },
                    onDragStopped = { velocity ->
                        coroutineScope.launch {
                            val current = horizontalOffset.value
                            val w = trackAreaWidth.toFloat().coerceAtLeast(100f)
                            val threshold = with(density) { 65.dp.toPx() }

                            if ((current < -threshold || velocity < -500f) && nextSong != null) {
                                // Sola çekildi -> Sonraki şarkıya akıcı geçiş
                                horizontalOffset.animateTo(
                                    targetValue = -w,
                                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                                )
                                playerConnection.next()
                                horizontalOffset.snapTo(0f)
                            } else if ((current > threshold || velocity > 500f) && prevSong != null) {
                                // Sağa çekildi -> Önceki şarkıya doğrudan geçiş
                                horizontalOffset.animateTo(
                                    targetValue = w,
                                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                                )
                                playerConnection.previous(force = true)
                                horizontalOffset.snapTo(0f)
                            } else {
                                // Eşik geçilmedi: yaylanarak merkeze dön
                                horizontalOffset.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                            }
                        }
                    },
                ),
        ) {
            val w = trackAreaWidth.toFloat().coerceAtLeast(100f)
            val isDraggingOrOffset by remember {
                derivedStateOf { abs(horizontalOffset.value) > 1f || horizontalOffset.isRunning }
            }

            // 1. Çalan Mevcut Şarkı — GPU katmanında sıfır recomposition
            MiniTrackItem(
                coverModel = songCoverModel,
                title = nowPlaying.title,
                artist = nowPlaying.artist,
                isBuffering = isBuffering,
                isPlaying = isPlaying,
                modifier = Modifier.graphicsLayer {
                    val off = horizontalOffset.value
                    translationX = off
                    val pull = (abs(off) / (w * 0.45f)).coerceIn(0f, 1f)
                    alpha = 1f - 0.45f * pull
                },
            )

            // 2. Sonraki Şarkı (Sola kaydırırken sağdan çubuğa girer)
            if (nextSong != null && isDraggingOrOffset) {
                MiniTrackItem(
                    coverModel = nextCoverModel,
                    title = nextSong.title,
                    artist = nextSong.artist,
                    isBuffering = false,
                    isPlaying = false,
                    titleColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer {
                        val off = horizontalOffset.value
                        translationX = off + w
                        alpha = if (off < -1f) (abs(off) / (w * 0.45f)).coerceIn(0f, 1f) else 0f
                    },
                )
            }

            // 3. Önceki Şarkı (Sağa kaydırırken soldan çubuğa girer)
            if (prevSong != null && isDraggingOrOffset) {
                MiniTrackItem(
                    coverModel = prevCoverModel,
                    title = prevSong.title,
                    artist = prevSong.artist,
                    isBuffering = false,
                    isPlaying = false,
                    titleColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer {
                        val off = horizontalOffset.value
                        translationX = off - w
                        alpha = if (off > 1f) (abs(off) / (w * 0.45f)).coerceIn(0f, 1f) else 0f
                    },
                )
            }
        }

        Spacer(Modifier.width(6.dp))

        val sleepRemaining by playerConnection.sleepTimerSecondsRemaining.collectAsStateWithLifecycle()
        if (sleepRemaining != null) {
            val sleepText = if (sleepRemaining == -1L) {
                "Şarkı Sonu"
            } else {
                val m = (sleepRemaining ?: 0L) / 60
                val s = (sleepRemaining ?: 0L) % 60
                "%02d:%02d".format(m, s)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.50f))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.60f), RoundedCornerShape(8.dp))
                    .clickable { onClick() }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sleep_timer),
                        contentDescription = "Uyku Zamanlayıcı",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = sleepText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
        }

        // Oynat / Duraklat Butonu
        val isGuestLocked = com.ysiken.music.data.jam.JamGate.guestLock
        IconButton(
            onClick = onTogglePlayPause,
            enabled = !isGuestLocked,
            // Faz 3: kontrol butonu kendi GPU katmanında; sheet morph'u onu yeniden çizmez.
            modifier = Modifier.graphicsLayer { },
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Duraklat" else "Çal",
                tint = if (isGuestLocked) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                } else if (isBrightTheme) {
                    Color.White
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

@Composable
private fun MiniTrackItem(
    coverModel: String?,
    title: String,
    artist: String,
    isBuffering: Boolean,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    titleColor: Color = Color.White,
    artistColor: Color = GlassColors.White70,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    // Mini bantta marquee her zaman kapalı: başlık/sanatçı taşarsa ellipsis
    // kullanılır (çalarken bile pencere kare kare yeniden çizilmez).
    val imageRequest = remember(coverModel, context, isLowSpec) {
        coverModel?.let { model ->
            coil.request.ImageRequest.Builder(context)
                .data(model)
                .size(140, 140)
                .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                .allowHardware(!isLowSpec)
                .crossfade(false)
                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                .build()
        }
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (imageRequest == null) {
                com.ysiken.music.ui.cover.SongCover(
                    title = title,
                    artist = artist,
                    isPlaying = isPlaying,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(GlassTokens.ShapeThumb),
                    cornerRadius = 8.dp,
                )
            } else {
                val brandLogoPainter = rememberBrandLogoCoverPainter()
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    error = brandLogoPainter,
                    fallback = brandLogoPainter,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(GlassTokens.ShapeThumb)
                        // Faz 3: kapak GPU katmanında; geçiş boyunca yeniden decode/çizim yok.
                        .graphicsLayer { },
                )
            }
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(46.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        // Faz 3: başlık/artist bloğu tek GPU katmanı — geçişte metin re-layout'u yok.
        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { },
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.size(2.dp))
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                color = artistColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 30° Açı Kilitli Birleşik Jest Dedektörü (Argon Mimari Çözümü).
 * Tek dokunuş (tap), yatay şarkı kaydırma ve dikey sheet hareketini kusursuz ayrıştırır.
 * Yatay eğim dikey eğimin 1.4 katı (30° tolerans konisi) olduğunda ekseni kilitler ve
 * dikey sheet'in jesti çalmasını engeller.
 */
@Composable
fun Modifier.miniPlayerUnifiedGesture(
    onClick: () -> Unit,
    onHorizontalDrag: (delta: Float) -> Unit,
    onDragStopped: (velocity: Float) -> Unit,
): Modifier {
    val currentOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)
    val currentOnHorizontalDrag by androidx.compose.runtime.rememberUpdatedState(onHorizontalDrag)
    val currentOnDragStopped by androidx.compose.runtime.rememberUpdatedState(onDragStopped)

    return pointerInput(Unit) {
        val touchSlop = viewConfiguration.touchSlop
        val velocityTracker = VelocityTracker()

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            velocityTracker.resetTracking()
            velocityTracker.addPosition(down.uptimeMillis, down.position)

            var totalDx = 0f
            var totalDy = 0f
            var isHorizontal = false
            var isLocked = false

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    // Parmak kaldırıldı
                    if (!isLocked) {
                        // Touch slop aşılmadı: Tek dokunuşla oynatıcıyı aç
                        change.consume()
                        currentOnClick()
                    } else if (isHorizontal) {
                        change.consume()
                        val velocity = velocityTracker.calculateVelocity().x
                        currentOnDragStopped(velocity)
                    }
                    break
                }

                velocityTracker.addPosition(change.uptimeMillis, change.position)
                val dx = change.position.x - change.previousPosition.x
                val dy = change.position.y - change.previousPosition.y
                totalDx += dx
                totalDy += dy

                if (!isLocked) {
                    val distSq = totalDx * totalDx + totalDy * totalDy
                    if (distSq > touchSlop * touchSlop) {
                        isLocked = true
                        // 30° açı konisi (horizontalBiasRatio = 1.4f)
                        if (kotlin.math.abs(totalDx) >= kotlin.math.abs(totalDy) * 1.4f) {
                            isHorizontal = true
                            change.consume()
                            currentOnHorizontalDrag(totalDx)
                        } else {
                            isHorizontal = false
                        }
                    }
                } else if (isHorizontal) {
                    change.consume()
                    currentOnHorizontalDrag(dx)
                }
            }
        }
    }
}
