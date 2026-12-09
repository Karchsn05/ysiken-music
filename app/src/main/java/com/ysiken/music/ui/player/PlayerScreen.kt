// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.player
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.ImmutableSet
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.core.common.toImmutableSet
import com.ysiken.music.core.common.emptyImmutableList
import com.ysiken.music.core.common.emptyImmutableSet
import com.ysiken.music.core.common.LyricsSyncController
import com.ysiken.music.core.player.toSong
import com.ysiken.music.core.player.TechnicalTrackInfo
import com.ysiken.music.ui.components.OptionsSheet
import com.ysiken.music.ui.components.SongOption
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogPanel
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassTextField
import androidx.compose.ui.graphics.isUnspecified

import androidx.compose.foundation.basicMarquee
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.ysiken.music.ui.theme.LocalAppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import com.ysiken.music.ui.components.AddToPlaylistDialog
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalOfflineMode
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import com.ysiken.music.ui.components.GlassColors
import com.ysiken.music.ui.components.GlassDarkContentColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.compose.ui.res.painterResource
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.ysiken.music.R
import com.ysiken.music.core.common.formatDuration
import com.ysiken.music.core.player.toSong
import com.ysiken.music.ui.cover.coverModel
import com.ysiken.music.ui.cover.rememberBrandLogoCoverPainter
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.ui.components.rememberReorderState
import com.ysiken.music.ui.components.reorderItem
import kotlin.math.roundToInt
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.platform.LocalContext
import com.ysiken.music.data.jam.JamController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

// 120Hz VSYNC Motion Fluidity: Hoisted static shapes (prevents per-frame allocation churn)
private val Shape4Dp = RoundedCornerShape(4.dp)
private val Shape8Dp = RoundedCornerShape(8.dp)
private val Shape10Dp = RoundedCornerShape(10.dp)
private val Shape12Dp = RoundedCornerShape(12.dp)
private val Shape14Dp = RoundedCornerShape(14.dp)
private val Shape16Dp = RoundedCornerShape(16.dp)
private val Shape20Dp = RoundedCornerShape(20.dp)
private val Shape24Dp = RoundedCornerShape(24.dp)
private val ShapeTop24Dp = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

@EntryPoint
@InstallIn(SingletonComponent::class)
interface JamEntryPoint {
    fun jamController(): JamController
}

/** Lyric otokaydırma v3 (2026-10-06): A/B bayrağı kaldırıldı — tek implementasyon
 *  (LyricsLinesList dokümanına bak: kendini-onaran yakınsama döngüsü). */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreenContent(
    viewModel: PlayerViewModel,
    dragModifier: Modifier = Modifier,
    onCollapse: () -> Unit,
    glassTint: Color,
    backdrop: com.kyant.backdrop.Backdrop?,
    artistFollowed: Boolean? = null,
    onToggleArtistFollow: () -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    fraction: (() -> Float)? = null,
    onOpenEq: () -> Unit = {},
) {
    PlayerScreenContent(
        viewModel = viewModel,
        dragModifier = dragModifier,
        onCollapse = onCollapse,
        glassTint = { glassTint },
        backdrop = backdrop,
        artistFollowed = artistFollowed,
        onToggleArtistFollow = onToggleArtistFollow,
        onOpenArtist = onOpenArtist,
        fraction = fraction,
        onOpenEq = onOpenEq,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreenContent(
    viewModel: PlayerViewModel,
    dragModifier: Modifier = Modifier,
    onCollapse: () -> Unit,
    glassTint: () -> Color = { Color.Unspecified },
    backdrop: com.kyant.backdrop.Backdrop?,
    // Görev F2 — büyük oynatıcı sanatçı takip tuşu. artistFollowed: aktif
    // şarkının sanatçısı takipte mi (AppViewModel.isCurrentSongArtistFollowed;
    // null = kimlik yok → tuş GİZLİ). Aksiyon AppViewModel'e bağlanır
    // (MainActivity kablosu) — PlayerViewModel'e DOKUNULMADI.
    artistFollowed: Boolean? = null,
    onToggleArtistFollow: () -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    fraction: (() -> Float)? = null,
    onOpenEq: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val context = LocalContext.current

    val jamController = remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            JamEntryPoint::class.java,
        ).jamController()
    }
    val jamState by jamController.state.collectAsStateWithLifecycle()
    val isGuest = jamState.role == JamController.Role.GUEST

    val nowPlaying by viewModel.nowPlaying.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val isBuffering by viewModel.isBuffering.collectAsStateWithLifecycle()
    val controller by viewModel.playerConnection.controllerFlow.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    val shuffle by viewModel.shuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val isExtendingQueue by viewModel.extendingQueue.collectAsStateWithLifecycle()
    val likedIds by viewModel.likedIds.collectAsStateWithLifecycle()

    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()

    val appTheme = LocalAppTheme.current
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    var showNowPlayingOptionsSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showLyricsOffsetDialog by remember { mutableStateOf(false) }
    var showSaveQueueDialog by remember { mutableStateOf(false) }
    val lyricsOffsetMs by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
    var showQueue by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Söz görünümü: gömülü (oynatıcı içinde) mi, yüzen pencere mi?
    var lyricsView by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var floatingLyrics by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    val song = nowPlaying ?: return

    // Şarkı sözü yoksa ~2.8 sn sonra otomatik olarak kapak ekranına dön
    LaunchedEffect(lyricsView, lyrics, song.videoId) {
        if (lyricsView && (lyrics == null || lyrics?.lines?.isEmpty() == true)) {
            delay(2800)
            if (lyrics == null || lyrics?.lines?.isEmpty() == true) {
                lyricsView = false
            }
        }
    }

    val isDownloaded = downloadedIds.contains(song.videoId) || song.isDownloaded

    val isLowSpecDevice = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val activeCoverModel = remember(song.videoId, song.localCoverPath, song.localThumbPath, song.thumbnailHigh, song.thumbnail) {
        song.coverModel(preferHighRes = true)
    }

    val playerCoverRequest = remember(activeCoverModel, context, isLowSpecDevice) {
        activeCoverModel?.let { coverModel ->
            coil.request.ImageRequest.Builder(context)
                .data(coverModel)
                // B1 — düşük segment: hero kapak 600px'e sınırlanır; tam çözünürlük
                // (w1200 ve üzeri) decode edilmez. Normal segmentte davranış değişmez.
                .apply {
                    if (isLowSpecDevice) {
                        size(600, 600)
                    }
                }
                .bitmapConfig(if (isLowSpecDevice) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                .allowHardware(!isLowSpecDevice)
                .crossfade(150)
                .build()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .then(dragModifier),
    ) {
        // Maliyetsiz GPU gradyan zemin: bulanık kapak bitmap'i YOK (decode/blur/
        // RenderEffect/offscreen layer yok). Ton, kapağın baskın palet renginden
        // gelir; Brush yalnız çizim fazında (tint/boyut değişince) bir kez kurulur.
        val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val tint = glassTint()
                    val hasTint = !tint.isUnspecified && tint.alpha > 0.01f
                    val background = if (hasTint) {
                        Brush.verticalGradient(
                            0.0f to lerp(tint, Color.White, 0.10f),
                            0.55f to lerp(tint, Color.Black, 0.72f),
                            1.0f to Color(0xFF060608),
                        )
                    } else {
                        // Ton yoksa mevcut koyu dikey gradyan korunur.
                        Brush.verticalGradient(
                            listOf(
                                GlassColors.Black55,
                                Color(0xFF101012),
                            )
                        )
                    }
                    val topGlow = if (hasTint) {
                        Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = 0.06f), Color.Transparent),
                            center = Offset(size.width / 2f, 0f),
                            radius = size.maxDimension.coerceAtLeast(1f) * 0.75f,
                        )
                    } else {
                        null
                    }
                    onDrawBehind {
                        drawRect(brush = background)
                        topGlow?.let { drawRect(brush = it) }
                    }
                },
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Üst çekme çubuğu ve sürüklenebilir hap tutamaç
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .then(dragModifier),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 44.dp, height = 5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.45f)),
                )
            }

            val sleepTimerBadgeRemaining by viewModel.sleepTimerSecondsRemaining.collectAsStateWithLifecycle()
            if (sleepTimerBadgeRemaining != null) {
                val badgeText = if (sleepTimerBadgeRemaining == -1L) {
                    "Uyku Zamanlayıcı: Şarkı Sonu"
                } else {
                    val m = (sleepTimerBadgeRemaining ?: 0L) / 60
                    val s = (sleepTimerBadgeRemaining ?: 0L) % 60
                    "Uyku Zamanlayıcı: %02d:%02d".format(m, s)
                }
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp, bottom = 8.dp)
                        .clip(Shape16Dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), Shape16Dp)
                        .clickable { showSleepTimerDialog = true }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sleep_timer),
                            contentDescription = "Uyku Zamanlayıcı",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(14.dp))
            }

            // Albüm kapağı: yatayda şarkı değiştirme (akıcı Animatable)
            val swipeOffsetX = remember { Animatable(0f) }
            var coverWidthPx by remember { mutableStateOf(0) }
            LaunchedEffect(song.videoId) {
                swipeOffsetX.snapTo(0f)
            }

            // TEK CAM KÜME — TEK SEÇİM (kullanıcı kararı 2026-10-03): [Lyrics |
            // Şarkı | Klip] aynı hap; yalnız BİR segment dolu. Lyrics seçiliyken
            // Şarkı/Klip dolgusuz; Şarkı/Klip'e basınca söz kapanır, kapak/klip
            // geri gelir. Yüzen altyazı açıkken Lyrics segmenti kaybolur, arkada
            // kapak görünür ve Şarkı/Klip geçişi serbest.
            Row(
                Modifier
                    .fillMaxWidth()
                    .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.ysiken.music.ui.components.GlassSurface(
                    backdrop = backdrop,
                    shape = Shape20Dp,
                    tintProducer = glassTint,
                ) {
                    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !floatingLyrics,
                            enter = androidx.compose.animation.expandHorizontally(
                                animationSpec = tween(280),
                                expandFrom = Alignment.Start,
                            ) + androidx.compose.animation.fadeIn(tween(280)),
                            exit = androidx.compose.animation.shrinkHorizontally(
                                animationSpec = tween(220),
                                shrinkTowards = Alignment.Start,
                            ) + androidx.compose.animation.fadeOut(tween(220)),
                        ) {
                            Text(
                                "Lyrics",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (lyricsView) MaterialTheme.colorScheme.onPrimary else GlassColors.White65,
                                modifier = Modifier
                                    .graphicsLayer { alpha = if (lyrics == null) 0.35f else 1f }
                                    .clip(Shape16Dp)
                                    .background(
                                        if (lyricsView) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    )
                                    .clickable(enabled = lyrics != null) { lyricsView = true }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        Box(
                            Modifier
                                .clip(Shape16Dp)
                                .background(
                                    if (!lyricsView) MaterialTheme.colorScheme.primary
                                    else Color.Transparent,
                                )
                                .clickable {
                                    lyricsView = false
                                }
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(
                                "Şarkı",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (!lyricsView) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.65f),
                            )
                        }
                    }
                }
            }

            // GÖMÜLÜ GÖRÜNÜM: sözler / kapak — dinamik Crossfade geçişi
            // (kullanıcı: "ekranda dinamik geçiş olmalı", 2026-10-03).
            // KLİP DALI DEVRE DIŞI (2026-10-05, kullanıcı kararı).
            // KASET GÖRÜNÜMÜ KALDIRILDI (2026-10-06, kullanıcı kararı: "kaset
            // animasyonunu yok et") — gömülü görünüm hep kapak; üzerindeki
            val contentKey = if (lyricsView) 0 else 1
            androidx.compose.animation.Crossfade(
                targetState = contentKey,
                animationSpec = tween(150, easing = FastOutSlowInEasing),
                label = "player_content",
            ) { key ->
            if (key == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .graphicsLayer { translationX = swipeOffsetX.value }
                        .then(
                            if (!isLowSpec) {
                                Modifier.shadow(
                                    elevation = 8.dp,
                                    shape = Shape24Dp,
                                    clip = false,
                                    ambientColor = Color.Black.copy(alpha = 0.35f),
                                    spotColor = Color.Black.copy(alpha = 0.50f),
                                )
                            } else Modifier
                        )
                        .clip(Shape24Dp)
                        .background(Color.Black.copy(alpha = 0.40f))
                        .border(1.dp, Color.White.copy(alpha = 0.15f), Shape24Dp),
                ) {
                    LyricsLinesList(
                        lyrics = lyrics,
                        positionFlow = viewModel.positionMs,
                        isPlayingFlow = viewModel.isPlaying,
                        title = song.title,
                        artist = song.artist,
                        lyricsOffsetMs = lyricsOffsetMs,
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Yüzen altyazı butonu: 1:1 kutunun içine overlay olarak yerleştirilir;
                    // Şarkı / Lyrics geçişlerinde alttaki kontrollerin (başlık, scrubber, butonlar)
                    // kaymasını ve zıplamasını kesinlikle engeller.
                    if (lyrics != null) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                                .clip(GlassTokens.ShapeChip)
                                .background(Color.Black.copy(alpha = 0.65f))
                                .border(1.dp, Color.White.copy(alpha = 0.20f), GlassTokens.ShapeChip)
                                .clickable {
                                    if (android.provider.Settings.canDrawOverlays(context)) {
                                        com.ysiken.music.service.LyricsOverlayService.start(context)
                                        lyricsView = false
                                    } else {
                                        val intent = android.content.Intent(
                                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            android.net.Uri.parse("package:${context.packageName}"),
                                        ).apply {
                                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(
                                "Yüzen Altyazı",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                        }
                    }
                }
            } else {
                val showFrameless = playerCoverRequest == null

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .onSizeChanged { coverWidthPx = it.width }
                        .graphicsLayer { translationX = swipeOffsetX.value }
                        .then(
                            if (!showFrameless) {
                                Modifier
                                    .then(
                                        if (!isLowSpec) {
                                            Modifier.shadow(
                                                elevation = 8.dp,
                                                shape = Shape24Dp,
                                                clip = false,
                                                ambientColor = Color.Black.copy(alpha = 0.35f),
                                                spotColor = Color.Black.copy(alpha = 0.50f),
                                            )
                                        } else Modifier
                                    )
                                    .clip(Shape24Dp)
                                    .border(
                                        width = 1.dp,
                                        brush = Brush.verticalGradient(
                                            listOf(
                                                Color.White.copy(alpha = 0.20f),
                                                Color.White.copy(alpha = 0.05f),
                                            ),
                                        ),
                                        shape = Shape24Dp,
                                    )
                            } else Modifier
                        )
                        .pointerInput(isGuest) {
                            if (isGuest) return@pointerInput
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
                                        if (isLocked && isHorizontal) {
                                            change.consume()
                                            val velocity = velocityTracker.calculateVelocity().x
                                            val current = swipeOffsetX.value
                                            val w = coverWidthPx.toFloat().coerceAtLeast(300f)
                                            val threshold = 70.dp.toPx()

                                            coroutineScope.launch {
                                                if (current < -threshold || velocity < -500f) {
                                                    // Sola fırlatıldı -> Sonraki şarkı (Next)
                                                    android.util.Log.i("P-SWIPE", "dir=next offset=$current velocity=$velocity")
                                                    swipeOffsetX.animateTo(
                                                        targetValue = -w,
                                                        animationSpec = tween(150, easing = FastOutSlowInEasing),
                                                    )
                                                    viewModel.next()
                                                    swipeOffsetX.snapTo(0f)
                                                } else if (current > threshold || velocity > 500f) {
                                                    // Sağa fırlatıldı -> Önceki şarkı (Previous)
                                                    android.util.Log.i("P-SWIPE", "dir=prev offset=$current velocity=$velocity")
                                                    swipeOffsetX.animateTo(
                                                        targetValue = w,
                                                        animationSpec = tween(150, easing = FastOutSlowInEasing),
                                                    )
                                                    viewModel.previous(force = true)
                                                    swipeOffsetX.snapTo(0f)
                                                } else {
                                                    // Eşik aşılmadı: merkeze yaylan
                                                    swipeOffsetX.animateTo(
                                                        targetValue = 0f,
                                                        animationSpec = spring(
                                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                                            stiffness = Spring.StiffnessMediumLow,
                                                        ),
                                                    )
                                                }
                                            }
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
                                            // 30° açı konisi: yatay hareket dikeyin 1.3 katıysa yatay ekseni kilitle (sheet'in jesti çalmasını engelle)
                                            if (kotlin.math.abs(totalDx) >= kotlin.math.abs(totalDy) * 1.3f) {
                                                isHorizontal = true
                                                change.consume()
                                                coroutineScope.launch {
                                                    swipeOffsetX.snapTo(totalDx)
                                                }
                                            } else {
                                                isHorizontal = false
                                            }
                                        }
                                    } else if (isHorizontal) {
                                        change.consume()
                                        coroutineScope.launch {
                                            swipeOffsetX.snapTo(swipeOffsetX.value + dx)
                                        }
                                    }
                                }
                            }
                        },
                ) {
                    if (showFrameless) {
                        com.ysiken.music.ui.cover.SongCover(
                            title = song.title,
                            artist = song.artist,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 24.dp,
                            frameless = true,
                        )
                    } else {
                        val brandLogoPainter = rememberBrandLogoCoverPainter()
                        AsyncImage(
                            model = playerCoverRequest,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            error = brandLogoPainter,
                            fallback = brandLogoPainter,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(Shape24Dp),
                        )
                    }
                    // Şarkı çözümlenirken/akış tamponlanırken dönen yükleme göstergesi
                    if (isBuffering) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .then(if (!showFrameless) Modifier.clip(Shape24Dp) else Modifier)
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(64.dp),
                                strokeWidth = 5.dp,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
            } // Crossfade

            Spacer(Modifier.weight(1f))

            // KAPAK ALTINDAKİ ADAPTİF SCRIM KALDIRILDI (kullanıcı kararı, 2026-10-21):
            // Açık kapaklarda kontrol kümesi koyu bir kutuya alınıyor ve 14dp iç
            // padding yüzünden tuşlar birbirine yaklaşıyordu ("My Love" vs "OMG"
            // farkı). Artık HER şarkıda/temada düz, kutusuz ve tam genişlikte
            // düzen kullanılır (OMG görünümü). İkon kontrastı için luminance
            // hesabı korunur; yalnız kutu/padding kaldırıldı.
            val isBrightTheme = appTheme.mode == com.ysiken.music.ui.theme.AppThemeMode.TURQUOISE ||
                appTheme.mode == com.ysiken.music.ui.theme.AppThemeMode.AMBER
            // Tint 600 ms animasyonla değişiyor; doğrudan composition'da okumak tüm
            // player'ı her tint karesinde yeniden besteliyordu. derivedStateOf tinti
            // kendi içinde okur → yalnız boolean sonucu değişince recomposition olur.
            val isLightCoverOrTheme by remember(appTheme, isBrightTheme) {
                derivedStateOf {
                    val tint = glassTint()
                    val activeLuminance = if (!tint.isUnspecified && tint != Color.Transparent) {
                        tint.luminance()
                    } else {
                        appTheme.primaryAccent.luminance()
                    }
                    isBrightTheme || activeLuminance > 0.42f
                }
            }
            val useDarkIcons by remember(appTheme, isBrightTheme) {
                derivedStateOf {
                    val tint = glassTint()
                    val activeLuminance = if (!tint.isUnspecified && tint != Color.Transparent) {
                        tint.luminance()
                    } else {
                        appTheme.primaryAccent.luminance()
                    }
                    isBrightTheme || activeLuminance > 0.5f
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (!isPlaying) Modifier else Modifier.basicMarquee(iterations = 3),
                    )
                    Text(
                        text = song.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(Shape4Dp)
                            .clickable {
                                onCollapse()
                                onOpenArtist(song.artist)
                            },
                    )
                    // Online dinlenme sayacı (YouTube) — bilinmiyorsa şarkı-başına
                    // tek istekle çekilir (kullanıcı onaylı; ~1 istek/şarkı)
                    LaunchedEffect(song.videoId, song.playCount) {
                        if (song.playCount == 0L) viewModel.requestPlayCount(song.videoId)
                    }
                    if (song.playCount > 0) {
                        Text(
                            text = "${com.ysiken.music.core.network.parser.formatPlayCount(song.playCount)} kez dinlendi",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.45f),
                            maxLines = 1,
                        )
                    }
                }
                // Fazlalık Lyrics IconButton SİLİNDİ (2026-10-03): söz girişi yalnız
                // üstteki Şarkı/Klip kümesinin en solundaki Lyrics tuşundan.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = viewModel::toggleLike) {
                        if (song.liked) {
                            Icon(
                                painter = painterResource(R.drawable.ic_brand_favorite),
                                contentDescription = "Favori",
                                tint = Color.Unspecified,
                                modifier = Modifier.size(26.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.FavoriteBorder,
                                contentDescription = "Favori",
                                tint = Color.White,
                            )
                        }
                    }

                    IconButton(onClick = { showNowPlayingOptionsSheet = true }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "Şarkı Seçenekleri",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Düz Çubuk İlerleme Göstergesi (Büyük oynatıcıda tamamen düz, titreşimsiz çubuk)
            // rememberSmoothFraction MainActivity.kt kökünde tekilleştirilmiştir; fraction parametresi doğrudan tüketilir.
            val smoothScrubberFraction: () -> Float = fraction ?: {
                val dur = viewModel.durationMs.value
                if (dur > 0L) (viewModel.positionMs.value.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
            }
            WaveformScrubber(
                fraction = smoothScrubberFraction,
                onSeek = { f ->
                    if (!isGuest) {
                        val targetMs = (f * durationMs).toLong()
                        viewModel.seekTo(targetMs)
                        jamController.notifySeek(targetMs)
                    }
                },
                accent = appTheme.primaryAccent,
                modifier = Modifier
                    .graphicsLayer { alpha = if (isGuest) 0.35f else 1f }
                    .pointerInput(isGuest) {
                        if (isGuest) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PositionTimeText(
                    positionFlow = viewModel.positionMs,
                )
                val durationText = remember(durationMs / 1000) { formatDuration(durationMs / 1000) }
                Text(
                    text = durationText,
                    color = GlassColors.White70,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Spacer(Modifier.height(16.dp))

            // Dolgulu Liquid Glass Kontrol Butonları
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                GlassCircleButton(
                    onClick = { viewModel.setShuffle(!shuffle) },
                    size = 48.dp,
                    isPrimary = shuffle,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brand_shuffle),
                        contentDescription = "Karışık",
                        tint = if (shuffle && useDarkIcons) GlassDarkContentColor else Color.Unspecified,
                        modifier = Modifier.size(22.dp).graphicsLayer { alpha = if (shuffle) 1f else 0.65f },
                    )
                }

                GlassCircleButton(
                    onClick = { viewModel.previous(force = false) },
                    modifier = Modifier.graphicsLayer { alpha = if (isGuest) 0.35f else 1f },
                    enabled = !isGuest,
                    size = 56.dp,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brand_prev),
                        contentDescription = "Önceki",
                        tint = if (useDarkIcons && !isLightCoverOrTheme) GlassDarkContentColor else Color.Unspecified,
                        modifier = Modifier.size(32.dp),
                    )
                }

                GlassCircleButton(
                    onClick = { viewModel.togglePlayPause() },
                    modifier = Modifier.graphicsLayer { alpha = if (isGuest) 0.35f else 1f },
                    enabled = !isGuest,
                    size = 72.dp,
                    flatWhite = true,
                ) {
                    // OYNAT/DURAKLAT İKONU HER ŞARKIDA AYNI (kullanıcı kararı, 2026-10-21):
                    // Daha önce kapak parlaklığına göre tint koyuya dönüyordu ve marka
                    // gradyanı (fuşya→turkuaz) kayboluyordu ("tuş değişmeye devam
                    // ediyor"). Tint daima Unspecified → drawable'ın kendi gradyanı
                    // kullanılır (OMG görünümü).
                    Icon(
                        painter = painterResource(if (isPlaying) R.drawable.ic_brand_pause else R.drawable.ic_brand_play),
                        contentDescription = if (isPlaying) "Duraklat" else "Çal",
                        tint = Color.Unspecified,
                        modifier = Modifier.size(40.dp),
                    )
                }

                GlassCircleButton(
                    onClick = { viewModel.next() },
                    modifier = Modifier.graphicsLayer { alpha = if (isGuest) 0.35f else 1f },
                    enabled = !isGuest,
                    size = 56.dp,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brand_next),
                        contentDescription = "Sonraki",
                        tint = if (useDarkIcons && !isLightCoverOrTheme) GlassDarkContentColor else Color.Unspecified,
                        modifier = Modifier.size(32.dp),
                    )
                }

                val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
                GlassCircleButton(
                    onClick = viewModel::cycleRepeat,
                    size = 48.dp,
                    isPrimary = repeatActive,
                ) {
                    val repeatRes = if (repeatMode == Player.REPEAT_MODE_ONE) {
                        R.drawable.ic_brand_repeat_one
                    } else {
                        R.drawable.ic_brand_repeat
                    }
                    Icon(
                        painter = painterResource(repeatRes),
                        contentDescription = "Tekrar",
                        tint = if (repeatActive && useDarkIcons) GlassDarkContentColor else Color.Unspecified,
                        modifier = Modifier.size(22.dp).graphicsLayer { alpha = if (repeatActive) 1f else 0.65f },
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // SOL GRUP (Görev F2): dinamik İndirme butonu + Sanatçı Takibi
                // tuşu tek grupta — SpaceBetween'ın [sol grup | Jam hapı | sağ
                // çift] düzeni bozulmaz; takip tuşu indirmenin sağına, Jam
                // hapının SOLUNA düşer (kullanıcı: "büyük oynatıcıda da bir
                // sanatçı takibi tuşu olmalı"). artistFollowed null ise tuş
                // çizilmez (boşa tık yok).
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Dinamik İndirme Butonu: İndirildi (ic_brand_downloaded), İndiriliyor (çember), İndirilebilir (ic_brand_download)
                    IsolatedDownloadButton(
                        videoId = song.videoId,
                        isDownloaded = isDownloaded,
                        onDownload = viewModel::downloadCurrent,
                        downloadTasksFlow = viewModel.downloadTasks,
                    )

                    // Görev F2 / REV13 Görev B — Sanatçı Takibi: artistBrowseId eksik parçalarda
                    // tuşun kaybolması yerine zarif disabled / fallback görünümü (soluk PersonAdd).
                    IconButton(
                        onClick = onToggleArtistFollow,
                        enabled = artistFollowed != null,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            if (artistFollowed == true) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd,
                            contentDescription = when (artistFollowed) {
                                true -> "Sanatçıyı Takipten Çıkar"
                                false -> "Sanatçıyı Takip Et"
                                null -> "Sanatçı Kimliği Aranıyor"
                            },
                            tint = when (artistFollowed) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> Color.White
                                null -> Color.White.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                // JAM TUŞU = TEK JAM YÖNETİM YERİ (Görev A, 2026-10-06 — kullanıcı:
                // "bizim ana jam yönetim yeri olcak"). GÖREV A2 REVİZYONU
                // (2026-10-06, kullanıcı testi): hap HER ZAMAN kompakt — alt
                // aksiyon satırının düzenini ASLA bozmaz ("jam tuşuna basınca
                // genişliyor ve sıradakiler tuşunu ekran dışına atıyor");
                // HOST/GUEST yönetimi dokunuşla hapın ÜSTÜNDE açılan cam
                // panelde. OTOMATİK PAYLAŞIM KALDIRILDI ("kullanıcı isteği
                // olmadan davet linki paylaşıyor"): NONE dokunuşu yalnız host
                // başlatır; paylaşım YALNIZ paneldeki [Davet Linki] çipinden.
                // REV11 E6: başarı-Toast'u KALDIRILDI (kullanıcı: "jam odası
                // oluşturuldu bildirimi çıkıyor — uygulama-dışı gibi duran
                // bildirimler her yerden kaldırılmalı"). Durum geri bildirimi
                // artık Jam hapının kendi rengi/panelinden; hata Toast'u (aşağıda)
                // dürüst hata bildirimi olarak KALDI.
                val startJamHosting: () -> Unit = {
                    jamController.startHostingInternet()
                }
                val shareJamInvite: () -> Unit = {
                    val code = jamController.state.value.roomCode ?: jamController.state.value.inviteLink
                    if (!code.isNullOrBlank()) {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, code)
                        }
                        context.startActivity(
                            android.content.Intent.createChooser(send, "Jam Kodu"),
                        )
                    } else {
                        Toast.makeText(context, "Jam odası açılamadı — tekrar deneyin", Toast.LENGTH_LONG).show()
                    }
                }
                if (com.ysiken.music.data.jam.JamAvailability.enabled) {
                    JamControlPill(
                        jamState = jamState,
                        onStartHosting = startJamHosting,
                        onShareInvite = shareJamInvite,
                        onTransfer = {
                            if (jamState.guestConnected) {
                                jamController.transferHost()
                            }
                        },
                        onRequestTakeover = {
                            jamController.requestTakeover()
                        },
                        onLeave = {
                            jamController.leave()
                        },
                        backdrop = backdrop,
                        glassTint = glassTint,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { showAddToPlaylistDialog = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = "Çalma Listesine Ekle",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }

                    IconButton(
                        onClick = { showQueue = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_brand_queue),
                            contentDescription = "Sıradakiler",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }

            }

            Spacer(Modifier.weight(0.3f))
        }

        // Canlı Altyazı — taşınabilir/boyutlandırılabilir saydam yüzen pencere
        // REV11 Görev F kural (a): sözü olmayan şarkıda panel HİÇ render
        // edilmez (açıkken şarkı değişip söz-siz duruma düşülürse de gizlenir).
        val currentLyr = lyrics
        if (floatingLyrics && currentLyr != null && currentLyr.lines.isNotEmpty()) {
            FloatingLyricsPanel(
                lyrics = currentLyr,
                positionFlow = viewModel.positionMs,
                isPlayingFlow = viewModel.isPlaying,
                lyricsOffsetMs = lyricsOffsetMs,
                onClose = { floatingLyrics = false },
            )
        }
        // ═══ REV14 Görev 2: Sıradakiler Menüsü (Queue Sheet) 120 FPS Akıcı Çözümü ═══
        // ModalBottomSheet Dialog penceresi kaldırıldı. İçerideki LazyColumn'un dikey scroll fling
        // jestleri artık M3 BottomSheet tarafından bloke edilmez; 120 FPS akıcılık korunur.
        // - Scrim'e dokunarak kapatılır.
        // - BackHandler tek jestte anında kapatır (dialog penceresi gecikmesi sıfır).
        AnimatedVisibility(
            visible = showQueue,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { showQueue = false },
                    ),
            )
        }

        AnimatedVisibility(
            visible = showQueue,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(280, easing = FastOutSlowInEasing),
            ),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(220, easing = FastOutSlowInEasing),
            ),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                shape = ShapeTop24Dp,
                color = Color(0xFF0F0F10).copy(alpha = 0.94f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val queueDownloadTasks by viewModel.downloadTasks.collectAsStateWithLifecycle()
                val radioMode by viewModel.radioMode.collectAsStateWithLifecycle()
                QueueSheetContent(
                    queue = queue.toImmutableList(),
                    isGuest = isGuest,
                    onSeek = {
                        if (!isGuest) {
                            viewModel.playQueueIndex(it)
                        }
                    },
                    onCommitMove = if (isGuest) { _, _ -> } else viewModel::moveQueueItem,
                    onRemove = if (isGuest) { _, _ -> } else viewModel::removeFromQueue,
                    onDownload = viewModel::downloadQueueItem,
                    onExtend = viewModel::extendQueue,
                    isExtending = isExtendingQueue,
                    onToggleLikeEntry = viewModel::toggleQueueItemLike,
                    onStartRadio = viewModel::startRadioFrom,
                    onPlayNext = viewModel::playNextEntry,
                    likedIds = likedIds.toImmutableSet(),
                    downloadedIds = downloadedIds.toImmutableSet(),
                    downloadTasks = queueDownloadTasks.toImmutableList(),
                    radioMode = radioMode,
                    onSelectRadioMode = viewModel::setRadioMode,
                    onClearQueue = { viewModel.clearQueueKeepCurrent() },
                    onSaveQueueAsPlaylist = { showSaveQueueDialog = true },
                    onDeduplicateQueue = { viewModel.deduplicateQueue() },
                    onShuffleUpcomingQueue = { viewModel.shuffleUpcomingQueue() },
                    onJamSuggest = { jamController.requestPlay(it.toSong()) },
                    onJamAddToQueue = { jamController.addToHostQueue(it.toSong()) },
                )
            }
        }
    }


    if (showAddToPlaylistDialog) {
        AddToPlaylistDialog(
            playlists = playlists.toImmutableList(),
            onDismiss = { showAddToPlaylistDialog = false },
            onCreateAndAdd = { name ->
                viewModel.createPlaylistAndAdd(name)
                showAddToPlaylistDialog = false
            },
            onSelect = { playlist ->
                viewModel.addToPlaylist(playlist.id)
                showAddToPlaylistDialog = false
            },
        )
    }

    if (showNowPlayingOptionsSheet) {
        OptionsSheet(
            song = song.toSong(),
            isLiked = song.liked || likedIds.contains(song.videoId),
            isDownloaded = isDownloaded,
            artistFollowed = artistFollowed,
            guestMode = isGuest,
            onDismiss = { showNowPlayingOptionsSheet = false },
            onToggleLike = {
                viewModel.toggleLike()
            },
            onToggleArtistFollow = {
                if (!isGuest) onToggleArtistFollow()
            },
            onRadio = {
                showNowPlayingOptionsSheet = false
                if (!isGuest) viewModel.extendQueue(song.videoId)
            },
            onOpenEq = {
                showNowPlayingOptionsSheet = false
                onOpenEq()
            },
            onOpenSleepTimer = {
                showNowPlayingOptionsSheet = false
                showSleepTimerDialog = true
            },
            onOpenLyricsOffset = {
                showNowPlayingOptionsSheet = false
                showLyricsOffsetDialog = true
            },
            onAction = { option ->
                showNowPlayingOptionsSheet = false
                when (option) {
                    is SongOption.AddToPlaylist -> {
                        showAddToPlaylistDialog = true
                    }
                    is SongOption.GoToArtist -> {
                        onCollapse()
                        onOpenArtist(song.artist)
                    }
                    is SongOption.Download -> {
                        viewModel.downloadCurrent()
                    }
                    is SongOption.DeleteDownload -> {
                        viewModel.downloadCurrent()
                    }
                    is SongOption.Share -> {
                        val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=${song.videoId}")
                        }
                        context.startActivity(android.content.Intent.createChooser(sendIntent, "Şarkıyı Paylaş"))
                    }
                    is SongOption.PlayNext -> {
                        viewModel.extendQueue(song.videoId)
                    }
                    is SongOption.AddToQueue -> {
                        viewModel.extendQueue(song.videoId)
                    }
                    is SongOption.JamSuggest -> {
                        jamController.requestPlay(song.toSong())
                        android.widget.Toast.makeText(context, "Şarkı ev sahibine önerildi", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    is SongOption.JamAddToQueue -> {
                        jamController.addToHostQueue(song.toSong())
                        android.widget.Toast.makeText(context, "Şarkı Jam sırasına eklendi", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    else -> {}
                }
            },
        )
    }

    if (showSleepTimerDialog) {
        val sleepRemaining by viewModel.sleepTimerSecondsRemaining.collectAsStateWithLifecycle()
        var sliderMinutes by remember(sleepRemaining) {
            val initial = if (sleepRemaining != null && sleepRemaining!! > 0) {
                (sleepRemaining!! / 60).coerceIn(5, 120).toFloat()
            } else {
                30f
            }
            mutableFloatStateOf(initial)
        }

        GlassDialog(onDismiss = { showSleepTimerDialog = false }) { requestClose ->
            GlassDialogPanel(modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp)) {
                GlassDialogHeader(title = "Uyku Zamanlayıcı", onClose = requestClose)
                Spacer(Modifier.height(14.dp))

                val currentSelectedMins = sliderMinutes.roundToInt()

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (sleepRemaining != null && sleepRemaining!! > 0) {
                        val m = sleepRemaining!! / 60
                        val s = sleepRemaining!! % 60
                        Text(
                            text = "Kalan Süre: %02d:%02d".format(m, s),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                    } else if (sleepRemaining == -1L) {
                        Text(
                            text = "Aktif: Şarkı Sonunda Kapanacak",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                    }

                    Text(
                        text = "$currentSelectedMins Dakika",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Spacer(Modifier.height(12.dp))

                Slider(
                    value = sliderMinutes,
                    onValueChange = { sliderMinutes = it },
                    valueRange = 5f..120f,
                    steps = 22,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("5 dk", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.5f))
                    Text("60 dk", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.5f))
                    Text("120 dk", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.5f))
                }

                Spacer(Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassPill(
                        onClick = {
                            viewModel.setSleepTimerMinutes(currentSelectedMins)
                            requestClose()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Başlat ($currentSelectedMins dk)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }

                    GlassPill(
                        onClick = {
                            viewModel.setSleepTimerEndOfSong()
                            requestClose()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Şarkı Sonu",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }

                if (sleepRemaining != null) {
                    Spacer(Modifier.height(8.dp))
                    GlassPill(
                        onClick = {
                            viewModel.cancelSleepTimer()
                            requestClose()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Zamanlayıcıyı Kapat",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
    }

    if (showLyricsOffsetDialog) {
        val currentOffset by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
        GlassDialog(onDismiss = { showLyricsOffsetDialog = false }) { requestClose ->
            GlassDialogPanel(modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp)) {
                GlassDialogHeader(title = "Söz Senkronizasyonu", onClose = requestClose)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Mevcut Ofset: " + (if (currentOffset >= 0) "+" + currentOffset else "" + currentOffset) + " ms",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                Text(
                    text = "Sözler vokalden erken geliyorsa (+), geç geliyorsa (-) ayarlayın.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassPill(
                        onClick = { viewModel.setLyricsOffsetMs(currentOffset - 500L) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "-500ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    GlassPill(
                        onClick = { viewModel.setLyricsOffsetMs(currentOffset - 100L) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "-100ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    GlassPill(
                        onClick = { viewModel.setLyricsOffsetMs(currentOffset + 100L) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "+100ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    GlassPill(
                        onClick = { viewModel.setLyricsOffsetMs(currentOffset + 500L) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "+500ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassPill(
                    onClick = { viewModel.setLyricsOffsetMs(0L) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Sıfırla (0 ms)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }

    if (showSaveQueueDialog) {
        var playlistTitle by remember { mutableStateOf("") }
        GlassDialog(onDismiss = { showSaveQueueDialog = false }) { requestClose ->
            GlassDialogPanel(modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp)) {
                GlassDialogHeader(title = "Listeye Kaydet", onClose = requestClose)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Mevcut çalma sırası yeni bir çalma listesi olarak kaydedilecek.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                GlassTextField(
                    value = playlistTitle,
                    onValueChange = { playlistTitle = it },
                    placeholder = "Çalma listesi adı",
                    modifier = Modifier.fillMaxWidth(),
                    onDone = {
                        if (playlistTitle.isNotBlank()) {
                            viewModel.saveQueueAsPlaylist(playlistTitle.trim(), onSaved = { requestClose() })
                        }
                    },
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    GlassPill(
                        onClick = if (playlistTitle.isNotBlank()) {
                            {
                                viewModel.saveQueueAsPlaylist(playlistTitle.trim(), onSaved = { requestClose() })
                            }
                        } else null,
                    ) {
                        Text(
                            text = "Kaydet",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (playlistTitle.isNotBlank()) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f),
                        )
                    }
                }
            }
        }
    }

    BackHandler(enabled = floatingLyrics) { floatingLyrics = false }
    BackHandler(enabled = showQueue) { showQueue = false }
}

/**
 * FAZ 2.6: PlayerScreen genelinde gereksiz recomposition'ları önlemek için
 * tekil 48dp indirme butonunu izole eden ve sadece ilgili videoId'nin görev durumu
 * değiştiğinde yeniden çizilen bileşen.
 */
@Composable
private fun IsolatedDownloadButton(
    videoId: String,
    isDownloaded: Boolean,
    onDownload: () -> Unit,
    downloadTasksFlow: StateFlow<List<DownloadTask>>,
    modifier: Modifier = Modifier,
) {
    val currentTask by remember(videoId, downloadTasksFlow) {
        downloadTasksFlow
            .map { list ->
                list.firstOrNull { it.videoId == videoId && (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING) }
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)

    val isDownloading = currentTask != null
    val downloadProgress = currentTask?.progress ?: 0

    when {
        isDownloaded -> {
            Box(
                modifier = modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_downloaded),
                    contentDescription = "İndirildi",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        isDownloading -> {
            Box(
                modifier = modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    progress = { downloadProgress / 100f },
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        else -> {
            IconButton(
                onClick = onDownload,
                modifier = modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_download),
                    contentDescription = "Hızlı İndir",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** Canlı altyazı paneli: pozisyona göre aktif satır vurgulu, otomatik kaydırmalı.
 *
 *  REV11 Görev F kuralları (2026-10-07):
 *   (a) SÖZÜ OLMAYAN ŞARKIDA PANEL AÇILMAZ — render bloğu zaten
 *       `floatingLyrics && lyrics != null` ile kapılandı (şarkı değişip söz
 *       bulunamazsa panel anında gizlenir; satır metni boş görünmez).
 *   (b) PANEL BOYUTU SABİT: boyut yalnız kullanıcı resize grip'i (ve ilk
 *       açılış varsayılanı) ile belirlenir; İÇERİK UZUNLUĞU boyutu
 *       değiştirmez (Box sabit `side` kare; satır taşarsa kaydırma/ellipsis).
 *   (c) RESIZE'DA PUNTO DA ÖLÇEKLENİR: fontScale = side / tabanSide
 *       (ilk açılış varsayılan boyutu); "pencere küçülüp yazı büyük
 *       kalmamalı" — 0.6..1.8 aralığında kenetlenir.
 *  Pozisyon akışı interpolasyonlu (isPlayingFlow → LyricsLinesList F fix'i). */
@Composable
private fun FloatingLyricsPanel(
    lyrics: com.ysiken.music.data.lyrics.SyncedLyrics?,
    positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    isPlayingFlow: kotlinx.coroutines.flow.StateFlow<Boolean>?,
    lyricsOffsetMs: Long = 0L,
    onClose: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxWDp = maxWidth
        val maxHDp = maxHeight
        val density = LocalDensity.current
        // Maksimum boyut = albüm kapağı (içerik genişliği, kare). REV9 Görev H
        // (2026-10-06): YÜKSEKLİK TAVANI eklendi — yatayda 0.74f × ~915dp genişlik
        // ~677dp'lik kare üretip ~360dp yükseklikte ekran dışına taşıyordu.
        // Dikeyde yükseklik tavanı bağlamaz (yükseklik >> genişlik) → davranış
        // değişmez. remember anahtarları pencere boyutu: döndürmede bayat ölçü
        // taşınmaz (H raporu karar 7 — configChanges yüzünden onCreate tekrar
        // çalışmadığından Unit-key'li remember'lar eski ekrana göre kalıyordu).
        val maxSide = (maxWDp - 48.dp).coerceAtLeast(200.dp)
            .coerceAtMost((maxHDp - 48.dp).coerceAtLeast(200.dp))
        var side by remember(maxWidth, maxHeight) {
            mutableStateOf((maxWDp * 0.74f).coerceIn(220.dp, maxSide))
        }
        // REV11 F (c): taban boyut = ilk açılış varsayılanı; grip ile resize
        // edilse bile punto bu orana göre ölçeklenir (min/max kenetli).
        val baseSide = remember(maxWidth, maxHeight) {
            (maxWDp * 0.74f).coerceIn(220.dp, maxSide)
        }
        val panelFontScale = (side / baseSide).coerceIn(0.6f, 1.8f)
        var offset by remember(maxWidth, maxHeight) { mutableStateOf(Offset.Zero) }
        var controlsVisible by remember { mutableStateOf(true) }
        var tick by remember { mutableStateOf(0) }

        LaunchedEffect(maxWidth, maxHeight) {
            with(density) {
                offset = Offset(
                    ((maxWDp - side).coerceAtLeast(0.dp)).toPx() / 2f,
                    ((maxHDp - side).coerceAtLeast(0.dp)).toPx() * 0.14f,
                )
            }
        }
        // Kontroller: dokunuşta belirir, 1 sn sonra 0.3 sn içinde gizlenir
        LaunchedEffect(tick) {
            if (tick > 0) {
                delay(1000)
                controlsVisible = false
            }
        }
        val controlsAlpha by animateFloatAsState(
            targetValue = if (controlsVisible) 1f else 0f,
            animationSpec = tween(durationMillis = 300),
            label = "lyrics_controls",
        )

        fun clampX(x: Float): Float {
            val maxX = with(density) { ((maxWDp - side).coerceAtLeast(0.dp)).toPx() }
            return x.coerceIn(0f, maxX)
        }
        fun clampY(y: Float): Float {
            val maxY = with(density) { ((maxHDp - side).coerceAtLeast(0.dp)).toPx() }
            return y.coerceIn(0f, maxY)
        }
        val onBump = {
            controlsVisible = true
            tick++
        }

        Box(
            Modifier
                .offset { IntOffset(clampX(offset.x).roundToInt(), clampY(offset.y).roundToInt()) }
                .size(side)
                .clip(Shape16Dp)
                .background(Color.Black.copy(alpha = 0.42f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), Shape16Dp)
                // Ortasından tutup sürükleme: özel taşıma alanı YOK
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { onBump() },
                    ) { change, dragAmount ->
                        change.consume()
                        onBump()
                        offset = Offset(clampX(offset.x + dragAmount.x), clampY(offset.y + dragAmount.y))
                    }
                },
        ) {
            LyricsLinesList(
                lyrics = lyrics,
                positionFlow = positionFlow,
                isPlayingFlow = isPlayingFlow,
                fontScale = panelFontScale,
                lyricsOffsetMs = lyricsOffsetMs,
                modifier = Modifier.fillMaxSize(),
            )
            // X: dokunuşta belirir, 1 sn sonra 0.3 sn içinde gizlenir.
            // TAMAMEN ŞEFFAF (kullanıcı: "etrafındaki beyazlığı imha et") —
            // yalnız çarpı ikonu görünür.
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(30.dp)
                    .graphicsLayer { alpha = controlsAlpha },
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Kapat",
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(15.dp),
                )
            }
            // Boyutlandırma: kare oran kilitli — üst ve kenar aynı oranda büyür;
            // en fazla albüm kapağı boyutunda
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(32.dp)
                    .graphicsLayer { alpha = controlsAlpha }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { onBump() },
                        ) { change, dragAmount ->
                            change.consume()
                            onBump()
                            with(density) {
                                val delta = ((dragAmount.x + dragAmount.y) / 2f).toDp()
                                side = (side + delta).coerceIn(200.dp, maxSide)
                            }
                            offset = Offset(clampX(offset.x), clampY(offset.y))
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(14.dp)) {
                    for (i in 1..3) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.65f),
                            start = Offset(0f, size.height * i / 4f),
                            end = Offset(size.width * i / 4f, size.height),
                            strokeWidth = 4f,
                        )
                    }
                }
            }
        }
    }
}

/** Söz satırları: kalın + puntolu; aktif satır primary, otomatik kaydırmalı.
 *
 *  OTOKEYDIRMA v3 (2026-10-06) — "basılı tutarken akıcı akıyor, parmağımı
 *  çektiğimde kare atlıyor" bug'ının kök nedeni ve çözümü:
 *
 *  KÖK NEDEN (cihazda screenrecord ile kanıtlandı): v2 tasarımı satır
 *  değişiminde TEK SEFERLİK 340ms tween atıyor ve sonucu ASLA yeniden ölçmüyordu.
 *  Üç yarış bunu bozuyordu:
 *   1) Aktif satır büyüyünce (16→21sp) item yüksekliği değişir; tween BÜYÜME
 *      ÖNCESİ layoutInfo ile hesaplanır → hedef kayar, düzeltme yoktur → liste
 *      satırdan satıra sürüklenir, aktif satır viewport'tan kaçar.
 *   2) Sheet/panel sürüklemesi sırasında her frame re-layout olur; iptal→restart
 *      yarışı tween'i yarı yolda öldürür (kısmi/yanlış yönlü hareketler).
 *   3) Ölen tween'i onaran mekanizma YOKTUR: liste donar; satır görünmez olunca
 *      animateScrollToItem TELEPORT yapar ("kare atlama") — hem gömülü hem
 *      yüzen pencerede (ortak bu composable).
 *
 *  ÇÖZÜM — TEK SAHİPLİ, KENDİNİ ONARAN YAKINSAMA DÖNGÜSÜ:
 *   - Hedef (aktif satır, viewport boyutu) snapshotFlow ile izlenir; 80ms
 *     sakinleşme (debounce) sonrası TEK yakınsama turu başlar (re-layout
 *     fırtınasında tween thrash yok).
 *   - Her turda delta LAYOUT'TAN TAZE okunur ve küçük adımlı tween (340ms,
 *     FastOutSlowIn) ile yakınsanır; tur bitiminde tekrar ölçülür — kalıntı
 *      delta varsa yeni tur devam eder (büyüme yarışı/iptaller kendiliğinden onarılır).
 *   - ÇİFTE-TETİK GUARD: |delta| <= 1f olunca tur kapanır; aynı hedefe ikinci
 *     kez tween atılmaz.
 *   - SIKIŞMA GUARD: tween hiç ilerleme kaydetmezse tur biter; sonraki
 *     hedef/viewport değişimi taze başlar (sonsuz dönme yok).
 *   - Parmak ekranda olsa da olmasa da akış devam eder (kullanıcının beğendiği
 *     "basılı tutarken akıcı akıyor" davranışı KORUNUR); bırakıştan sonra
 *     anchor'a kesintisiz, sıçramasız yakınsama yapılır.
 *   - Kullanıcı kaydırması bilinçli olarak KAPALI kalır (userScrollEnabled=false):
 *     yüzen pencerede parmakla taşıma + sheet collapse kararları korunur.
 *
 *  REV11 GÖREV F (2026-10-07) — BIRAKIŞTA AKICILIK FİX'İ (v3 döngüsüne
 *  dokunulmadan, yalnız POZİSYON TİK KAYNAĞI ayrıştırıldı):
 *  Ölçüm (gfxinfo framestats, 60Hz emülatör): parmak sürerken kare aralığı
 *  sürekli (p50 16.7ms, boşluk yok); BIRAKINCA akış 500ms'lik ölü boşluklarla
 *  geliyordu (120 kare / 19 sn ≈ 6.3 fps; >100ms boşlukların p50'si TAM 500ms
 *  = PlayerConnection position tik periyodu). Kök neden: satır geçişi ancak
 *  500ms'lik ham tik ile algılanıyor (+80ms debounce) → hareket 340ms'lik
 *  patlamalar hâlinde, aralarında donuk yarım saniyeler.
 *  FİX: isPlayingFlow verildiğinde ham tikler taban alınır ve aktif satır
 *  HER FRAME ekstrapole edilen pozisyonla aranır (basePos + uptime delta;
 *  duraklatınca ekstrapolasyon durur, ham tike döner). Yakınsama döngüsü
 *  (snapshotFlow → debounce → tween) AYNEN korunur; yalnız hedefi ZAMINDA
 *  doğar — 500ms algılama gecikmesi + ölü boşluk kalkar.
 */
@Composable
private fun PositionTimeText(
    positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    modifier: Modifier = Modifier,
) {
    val posSec by remember(positionFlow) {
        positionFlow.map { it / 1000 }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0L)
    val formatted = remember(posSec) { formatDuration(posSec) }
    Text(
        text = formatted,
        color = Color.White.copy(alpha = 0.7f),
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier,
    )
}

/**
 *  @param fontScale REV11 F — yüzen panel punto ölçeği (panel boyutu / taban
 *  boyut; "pencere küçülüp yazı büyük kalmamalı" kuralı). Gömülü görünüm 1f.
 */
@Composable
private fun LyricsLinesList(
    lyrics: com.ysiken.music.data.lyrics.SyncedLyrics?,
    positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    modifier: Modifier = Modifier,
    isPlayingFlow: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    fontScale: Float = 1f,
    title: String = "",
    artist: String = "",
    lyricsOffsetMs: Long = 0L,
) {
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            val emptyMsg = if (title.isNotBlank()) {
                if (artist.isNotBlank()) "♪ $title - $artist\n(Söz Bulunamadı)"
                else "♪ $title\n(Söz Bulunamadı)"
            } else {
                "Bu şarkı için senkronize söz bulunamadı."
            }
            Text(
                emptyMsg,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Şarkı değişince indeks sıfırlanır (eski şarkının indeksi yeni listeye
    // taşınmasın); pozisyon tikinde ilk gerçek değer ~500ms içinde gelir.
    var rawActiveIndex by remember(lyrics) { mutableIntStateOf(-1) }
    val activeIndex by remember(lyrics) {
        androidx.compose.runtime.derivedStateOf { rawActiveIndex }
    }

    // Pozisyon akışı collect'te okunur — satır değişmeden recompose yok (v2 fix'i).
    // REV11 F: ham tik aynı zamanda ekstrapolasyon tabanı (basePos/baseAt).
    // §7: basePos/baseAt Snapshot state yerine düz referans olarak tutulur ki
    // 500ms'lik positionMs akışı gereksiz Snapshot invalidation / recomposition tetiklemesin.
    // DEVIR 28: +250ms lookahead ofseti ile ses/vokal başlangıcıyla tam senkronizasyon.
    val lineTimesMs = remember(lyrics) { lyrics.lines.map { it.timeMs } }
    val baseTiming = remember(lyrics) { LongArray(2) } // [0] = basePos, [1] = baseAt
    val seekSignal = remember(lyrics) { Channel<Unit>(Channel.CONFLATED) }
    LaunchedEffect(lyrics) {
        positionFlow.collect { pos ->
            baseTiming[0] = pos
            baseTiming[1] = android.os.SystemClock.uptimeMillis()
            val idx = LyricsSyncController.lineIndexAt(
                lineTimesMs,
                LyricsSyncController.effectivePosition(
                    pos,
                    LyricsSyncController.DEFAULT_OFFSET_MS,
                    lyricsOffsetMs,
                ),
            )
            if (idx != rawActiveIndex) rawActiveIndex = idx
            seekSignal.trySend(Unit)
        }
    }
    // Akıllı satır zamanlama döngüsü: Her 8.33ms'de (120 Hz) withFrameNanos ile
    // binary search yapmak yerine, sonraki satırın başlangıç zamanına kalan süreyi
    // hesaplayıp coroutine'i dinlendirir (Main Thread CPU %32 -> <%2).
    LaunchedEffect(lyrics, isPlayingFlow) {
        if (isPlayingFlow == null) return@LaunchedEffect
        while (true) {
            if (!isPlayingFlow.value) {
                isPlayingFlow.first { it }
                baseTiming[0] = positionFlow.value
                baseTiming[1] = android.os.SystemClock.uptimeMillis()
            }

            val now = android.os.SystemClock.uptimeMillis()
            val baseAt = baseTiming[1]
            // İlk pozisyon henüz gelmediyse kısa bir bekleme yap
            if (baseAt == 0L) {
                withTimeoutOrNull(50L) { seekSignal.receive() }
                continue
            }

            val currentPos = LyricsSyncController.extrapolate(baseTiming[0], baseAt, now)
            val effectivePos = LyricsSyncController.effectivePosition(
                currentPos,
                LyricsSyncController.DEFAULT_OFFSET_MS,
                lyricsOffsetMs,
            )

            val currIdx = rawActiveIndex
            // Güvenlik doğrulaması: Pozisyon mevcut satırın gerisine düştüyse (seek geri)
            val currentLineStart = if (currIdx in lineTimesMs.indices) lineTimesMs[currIdx] else 0L
            if (currIdx >= 0 && effectivePos < currentLineStart) {
                val idx = LyricsSyncController.lineIndexAt(lineTimesMs, effectivePos)
                if (idx != rawActiveIndex) rawActiveIndex = idx
            }

            // Bir sonraki satırın başlangıç zamanını bul
            val nextIdx = if (rawActiveIndex < 0) 0 else rawActiveIndex + 1
            val remainingMs = LyricsSyncController.nextLineRemainingMs(
                lineTimesMs,
                rawActiveIndex,
                effectivePos,
            )
            if (remainingMs == null) {
                // Son satıra ulaşıldı: Şarkı sonuna kadar veya seek yapılana kadar dinlen
                withTimeoutOrNull(500L) { seekSignal.receive() }
            } else if (remainingMs <= 0L) {
                // Satır geçiş eşiğine ulaşıldı: Doğrudan veya lineIndexAt ile güncelle
                val idx = LyricsSyncController.lineIndexAt(lineTimesMs, effectivePos)
                rawActiveIndex = if (idx >= nextIdx) idx else nextIdx
            } else if (remainingMs <= 16L) {
                // Geçiş eşiğine çok yaklaşıldı (son 16ms): kare zamanlaması için withFrameNanos ile tam eşikte tetikle
                androidx.compose.runtime.withFrameNanos { }
            } else {
                // Satır arası süre genelde 2-5 saniyedir: Maksimum 100ms veya kalan süre kadar dinlen
                // (100ms cap ve seekSignal sayesinde seek anında yakalanır, CPU %2 altında kalır)
                val delayMs = LyricsSyncController.idleDelayMs(remainingMs)
                withTimeoutOrNull(delayMs) { seekSignal.receive() }
            }
        }
    }

    // TEK KESİNTİSİZ OTOKEYDIRMA: 120 FPS akıcı yakınsama döngüsü (parmak bırakıldığında 30-60'a düşmez).
    // (Gömülü görünüm ve FloatingLyricsPanel bu TEK composable üzerinden paylaşır.)
    LaunchedEffect(lyrics, listState) {
        snapshotFlow { activeIndex to listState.layoutInfo.viewportSize.height }
            .collectLatest { (target, _) ->
                if (target < 0) return@collectLatest
                while (true) {
                    // Kullanıcı/fling kaydırması bitmeden tween atma: snapshotFlow suspend ile sıfır-CPU bekle
                    if (listState.isScrollInProgress) {
                        snapshotFlow { listState.isScrollInProgress }.first { !it }
                    }
                    val info = listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.index == target }
                    if (info == null) {
                        // Hedef viewport dışında (seek vb.): tek kez getir; ardından
                        // while turu anchor'a ince yakınsamayı bitirir. Sıkışırsa tur biter.
                        val beforeIdx = listState.firstVisibleItemIndex to
                            listState.firstVisibleItemScrollOffset
                        try {
                            listState.animateScrollToItem(target)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            // geçici layout durumu — sonraki turda tekrar dene
                        }
                        val afterIdx = listState.firstVisibleItemIndex to
                            listState.firstVisibleItemScrollOffset
                        if (beforeIdx == afterIdx) break
                        continue
                    }
                    val anchor = listState.layoutInfo.viewportSize.height * 0.30f
                    val delta = info.offset - anchor
                    if (kotlin.math.abs(delta) <= 1f) break // ÇİFTE-TETİK GUARD: hedefteyiz
                    val before = listState.firstVisibleItemIndex to
                        listState.firstVisibleItemScrollOffset
                    try {
                        listState.scroll {
                            var consumed = 0f
                            val anim = Animatable(0f)
                            anim.animateTo(
                                delta,
                                tween(300, easing = FastOutSlowInEasing),
                            ) {
                                val step = value - consumed
                                consumed += scrollBy(step)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        // geçici layout durumu — sonraki turda tekrar dene
                    }
                    val after = listState.firstVisibleItemIndex to
                        listState.firstVisibleItemScrollOffset
                    if (before == after && kotlin.math.abs(delta) > 8f) break // SIKIŞMA GUARD
                }
            }
    }
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        modifier = modifier,
        // BİLİNÇLİ KARAR: kullanıcı parmakla liste kaydıramaz — yüzen pencerede
        // parmak sürükleme pencereyi TAŞIR, gömülü görünümde sheet'i kapatır.
        // Otokaydırma v3 döngüsü dokunma sırasında da akışı sürdürür (donma yok).
        userScrollEnabled = false,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            top = 12.dp,
            end = 16.dp,
            bottom = 52.dp,
        ),
    ) {
        items(
            count = lyrics.lines.size,
            key = { index -> "${lyrics.lines[index].timeMs}_$index" },
            contentType = { "lyric_row" },
        ) { index ->
            val line = lyrics.lines[index]
            val isActive = index == activeIndex
            val scale by animateFloatAsState(
                targetValue = if (isActive) 1.15f else 1.0f,
                animationSpec = tween(durationMillis = 200),
                label = "lyric_scale",
            )
            val textColor by animateColorAsState(
                targetValue = if (isActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.82f),
                animationSpec = tween(durationMillis = 200),
                label = "lyric_color",
            )
            Text(
                text = line.text.ifBlank { "…" },
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                    fontSize = (17f * fontScale).sp,
                ),
                color = textColor,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    },
            )
        }
    }
}

/** Swipe dismiss eşiği: satır genişliğinin bu oranından fazlası kaydırılan
 *  satır listeden atılır. */
private const val QUEUE_SWIPE_DISMISS_FRACTION = 0.45f

/** LazyColumn satır contentType'ı — homojen satır seti; öğe yeniden kullanımı
 *  (reuse) extend/scroll sırasında netleşir (fps fix'i, 2026-10-06). */
private const val QUEUE_ROW_CONTENT_TYPE = "queueRow"

/** Görsel kuyruk anlık görüntüsü: liste + türetilmiş satır anahtarları TEK
 *  immutable nesnede. ÇÖKME FİX'İ (2026-10-06) — kök neden: eski yapıda
 *  visualQueue (MutableState) ile stableKeys (remember(visualQueue)) İKİ AYRI
 *  state'ti; auto-extend VM kuyruğunu büyüttüğü anda LazyColumn item provider'ı
 *  composition DIŞINDA (SnapshotStateObserver.drainChanges → derivedState
 *  yeniden hesabı → NearestRangeKeyIndexMap) YENİ öğe sayısını okuyor ama key
 *  lambda'sı son composition'dan kalma ESKİ stableKeys'i kullanıyordu →
 *  "java.lang.IndexOutOfBoundsException: Index 50 out of bounds for length 50"
 *  (PlayerScreen.kt:1458, cihaz logcat 08:42:44 + 08:43:00 iki kez doğrulandı).
 *  Tek kaynak kuralı: her yazım setVisualQueue() üzerinden — liste ve
 *  anahtarlar AYNI snapshot'ta üretilir; key lambda'sı ayrıca state'ten TAZE
 *  okur + getOrNull ile sınır-güvenlidir (çift sigorta). */
internal class QueueVisualState(
    val items: List<com.ysiken.music.core.player.QueueEntry>,
    val keys: List<String>,
)

/** QueueVisualState üretimi: videoId tekrarlarına dayanıklı sabit anahtarlar
 *  ("videoId#tekrarNo") — sıra değişse de parçanın anahtarı parçayla gezinir.
 *  Görünürlük: internal — birim test kontratı (RR-UI-FIX1, QueueVisualStateTest)
 *  belgelenmiş çökme-fix'in anahtar üretimini ve TEK-snapshot invariant'ını kilitler. */
internal fun queueVisualOf(
    items: List<com.ysiken.music.core.player.QueueEntry>,
): QueueVisualState {
    val seen = HashMap<String, Int>()
    val keys = items.map { entry ->
        val n = seen.getOrDefault(entry.videoId, 0)
        seen[entry.videoId] = n + 1
        "${entry.videoId}#$n"
    }
    return QueueVisualState(items, keys)
}

/** ÇÖKME FİX'İ key-lambda çekirdeği (RR-UI-FIX1 — birim test kontratı):
 *  gerçek anahtar TAZE visual.keys'ten okunur + getOrNull ile sınır-güvenli;
 *  fallback "queueRow#idx" gerçek anahtarlarla ("videoId#tekrar" biçimiyle)
 *  asla çakışmaz ve tekrarsızdır. */
internal fun queueRowKeyFor(
    keys: List<String>,
    displayedIndices: List<Int>,
    listIdx: Int,
): String {
    val realIdx = displayedIndices.getOrNull(listIdx) ?: listIdx
    return keys.getOrNull(realIdx) ?: "queueRow#$realIdx"
}

/** Başlıksız cam kuyruk sheet'i (~%55 ekran):
 *  - Liste: uzun basıp ÖZGÜRCE sürükle (tutulan satır parmağa kilitli), İKİ
 *    YÖNDE KAYDIR = Sıradan At (kullanıcı kararı 2026-10-06: "sağa da atsan
 *    sola da atsan listeden çıkarmak gerekirdi"); yandan renk YOK, satır
 *    kaydırdıkça SOLAR ve eşikte düşer. Beğen swipe'dan kaldırıldı — 3-nokta
 *    menüdeki "Beğen" satırından yapılır. Satır menüsü + doğrudan indirme.
 *  - Extend (REV11 Görev C değişikliği): listenin SONUNDA "Listeyi Uzat" cam
 *    hap tuşu — basınca extendQueue çalışır, uzatma sürerken tuş devre dışı +
 *    dönen gösterge. Eski NestedScroll diben-zorlama (yükselen küre) hattı
 *    KALDIRILDI (kullanıcı kararı: uzatma gizli scroll-zorlaması değil,
 *    BİLİNÇLİ tuş olmalı).
 *
 *  REORDER MİMARİSİ (2026-10-06): onMove yalnız YEREL görsel sırayı
 *  (QueueVisualState, AYNI snapshot) günceller; slot + translationY lockstep
 *  ilerler, satır parmağa kilitli kalır. animateItem placementSpec sürükleme
 *  boyunca snap() → spring restart yok; bırakışta tek yaylanma + VM'e TEK
 *  yazım (moveMediaItem from→to; binder çağrıları FIFO → hızlı ardışık
 *  sürüklemeler de tutarlı uygulanır). VM'in bayat ön-yazımları uzlaşma
 *  bloğunda filtrelenir → bırakışta sıçrama yok.
 *
 *  Swipe-fix (2026-10-03): rememberSwipeToDismissBoxState lambda'yı İLK
 *  composition'da yakalar → index/entry rememberUpdatedState ile taze okunur;
 *  çalan şarkı dismiss edilemez. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheetContent(
    queue: ImmutableList<com.ysiken.music.core.player.QueueEntry>,
    isGuest: Boolean = false,
    onSeek: (Int) -> Unit,
    onCommitMove: (Int, Int) -> Unit,
    onRemove: (String, Int) -> Unit,
    onDownload: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
    onExtend: () -> Unit = {},
    isExtending: Boolean = false,
    onToggleLikeEntry: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
    onStartRadio: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
    onPlayNext: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
    likedIds: ImmutableSet<String> = emptyImmutableSet(),
    downloadedIds: ImmutableSet<String> = emptyImmutableSet(),
    downloadTasks: ImmutableList<com.ysiken.music.domain.model.DownloadTask> = emptyImmutableList(),
    radioMode: com.ysiken.music.domain.model.RadioMode = com.ysiken.music.domain.model.RadioMode.STANDARD,
    onSelectRadioMode: (com.ysiken.music.domain.model.RadioMode) -> Unit = {},
    onClearQueue: () -> Unit = {},
    onSaveQueueAsPlaylist: () -> Unit = {},
    onDeduplicateQueue: () -> Unit = {},
    onShuffleUpcomingQueue: () -> Unit = {},
    onJamSuggest: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
    onJamAddToQueue: (com.ysiken.music.core.player.QueueEntry) -> Unit = {},
) {

    // ---- Yerel görsel sıra (reorder tek-yazım mimarisi) ----
    // Sürükleme SIRASINDA swap'lar yalnız buraya uygulanır (binder beklemez);
    // sürükleme BİTİNCE net (from,to) tek yazımla VM'e gider.
    // ÇÖKME FİX'İ (2026-10-06): görsel sıra + satır anahtarları TEK nesnede
    // (QueueVisualState — sınıf dokümanına bak). Tüm yazımlar setVisualQueue
    // üzerinden; tüm okumalar visual.items / visual.keys üzerinden.
    val isOffline = LocalOfflineMode.current
    var visual by remember { mutableStateOf(queueVisualOf(queue)) }
    var dragOrigin by remember { mutableIntStateOf(-1) }
    var awaitingCommitSync by remember { mutableStateOf(false) }
    var reorderGeneration by remember { mutableLongStateOf(0L) }
    var committedGeneration by remember { mutableLongStateOf(0L) }
    // 3-nokta menüsü: açılan satır + görsel sıradaki index'i
    var optionsRow by remember { mutableStateOf<com.ysiken.music.core.player.QueueEntry?>(null) }
    var optionsRowIndex by remember { mutableIntStateOf(-1) }

    fun listsMatch(
        a: List<com.ysiken.music.core.player.QueueEntry>,
        b: List<com.ysiken.music.core.player.QueueEntry>,
    ): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].videoId != b[i].videoId || a[i].isCurrent != b[i].isCurrent) return false
        }
        return true
    }

    // TEK YAZIM NOKTASI: liste ve anahtarlar AYNI anlık görüntüde üretilir —
    // extend/reorder/sync hangi yoldan gelirse gelsin ikisi asla ayrışamaz.
    val onSetVisualQueue = { items: List<com.ysiken.music.core.player.QueueEntry> ->
        visual = queueVisualOf(items)
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    // Anında yerel swap: görsel sıra ile ReorderState AYNI snapshot'ta
    // ilerler → slot + translationY lockstep, satır parmağa kilitli.
    val reorder = rememberReorderState(listState = listState) { from, to ->
        if (dragOrigin == -1) dragOrigin = from
        onSetVisualQueue(visual.items.toMutableList().apply { add(to, removeAt(from)) })
    }
    reorder.itemCount = visual.items.size

    // Sürükleme bitti (endDrag/cancel → draggingIndex -1): net taşımayı TEK
    // yazımla gönder. (Bir maddeye yapılan ardışık komşu swap'lar matematiksel
    // olarak tek net move'dur; ilk swap'ın `from`'u = sürükleme başlangıcı.)
    val latestCommitMove by rememberUpdatedState(onCommitMove)
    val latestVmQueue by rememberUpdatedState(queue)
    LaunchedEffect(Unit) {
        var lastDraggingIndex = -1
        snapshotFlow { reorder.draggingIndex }.collect { idx ->
            if (idx >= 0) {
                lastDraggingIndex = idx
            } else if (dragOrigin != -1) {
                val from = dragOrigin
                val to = lastDraggingIndex
                dragOrigin = -1
                if (from != to) {
                    reorderGeneration++
                    awaitingCommitSync = true
                    latestCommitMove(from, to)
                }
            }
        }
    }

    // VM sırası ↔ yerel sıra uzlaşması: sürükleme yokken VM'den AL; tek yazım
    // beklemedeyken yalnız eşleşme kontrol et (binder'dan gelen BAYAT ön-yazımı
    // asla alma — yoksa bırakışta satırlar eski sıraya geri sıçrar).
    LaunchedEffect(queue, reorder.isDragging, awaitingCommitSync) {
        if (reorder.isDragging) return@LaunchedEffect
        if (awaitingCommitSync) {
            // Eşleşme (uzatma son-ekini göz ardı ederek): move yazımı yerleşti.
            if (queue.size >= visual.items.size &&
                (0 until visual.items.size).all { visual.items[it].videoId == queue[it].videoId }
            ) {
                awaitingCommitSync = false
                committedGeneration = reorderGeneration
                if (visual.items.size != queue.size) onSetVisualQueue(queue) // uzatma ekleri
            }
        } else if (!listsMatch(visual.items, queue)) {
            onSetVisualQueue(queue)
        }
    }
    // İşlemsel nesil belirteci (reorderGeneration):
    // Sabit 1.5 sn'lik kör zamanlayıcı yerine, her sürükleme hareketine ait
    // benzersiz işlem belirteci izlenir. Eski işlem zamanlayıcıları veya bayat
    // VM güncellemeleri güncel yerel listeyi bozamaz ve yarış koşulu oluşturamaz.
    LaunchedEffect(reorderGeneration, reorder.isDragging) {
        val currentGen = reorderGeneration
        if (currentGen > 0L && currentGen > committedGeneration && !reorder.isDragging) {
            // İşlem zaman aşımı güvencesi: Yalnızca bu belirteç henüz onaylanmadıysa ve yeni bir sürükleme yoksa
            // yerel sırayı koruyarak VM ile güvenli uzlaşma sağlar.
            delay(1500)
            if (reorderGeneration == currentGen && awaitingCommitSync && !reorder.isDragging) {
                awaitingCommitSync = false
                committedGeneration = currentGen
                onSetVisualQueue(latestVmQueue)
            }
        }
    }
    // REV14 Görev 2: O an çalan şarkıya otomatik odaklanma (bağlam için 1 önceki şarkıyla birlikte)
    // RR-UI-FIX1 — STALE PENCERE KAPATMASI: LaunchedEffect(Unit) İLK composition'daki
    // currentSongIndex'i yakalayıp bir daha çalışmıyordu — sheet açılırken kuyruk
    // henüz boşsa (index -1) veya açılış anında liste tazelendiyse ilk odak bir
    // DAHA hiç denenmiyordu (bayat odak penceresi). Artık odak kararı her
    // visual.items tazelemede yeniden değerlendirilir; İLK geçerli odakta bir kez
    // yapılır (initialFocusDone), kullanıcı sürüklemeye geçerse otomatik odak
    // kendini devre dışı bırakır ve hedef satır getOrNull guard'ıyla doğrulanır —
    // bayat/sınır dışı index'le scroll YOK.
    var initialFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(visual.items) {
        if (initialFocusDone) return@LaunchedEffect
        if (reorder.isDragging) {
            // Kullanıcı kontrolü ele aldı: otomatik ilk odak atlanır.
            initialFocusDone = true
            return@LaunchedEffect
        }
        if (visual.items.isEmpty()) return@LaunchedEffect
        val currentSongIndex = visual.items.indexOfFirst { it.isCurrent }
        // İlk DOLU kuyruk anlık görüntüsünde odak kararı bir defalık verilir.
        initialFocusDone = true
        if (currentSongIndex > 0) {
            val target = (currentSongIndex - 1).coerceAtLeast(0)
            if (visual.items.getOrNull(target) != null) {
                listState.scrollToItem(target)
            }
        }
    }

    // REV14 Görev 2: 120 FPS akıcılık için O(1) indirme görev haritası
    val activeStatuses = remember { setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING) }
    val activeTasksMap = remember(downloadTasks) {
        downloadTasks.filter { it.status in activeStatuses }.associateBy { it.videoId }
    }

    // EXTEND (REV11 Görev C, 2026-10-07): eski NestedScroll diben-zorlama
    // hattı (QueueExtendController/QueueExtendAccumulator + yükselen küre)
    // KALDIRILDI — kullanıcı kararı: uzatma BİLİNÇLİ BİR TUŞ olmalı, gizli
    // scroll-zorlaması değil. Liste SONUNDAKİ cam hap "Listeyi Uzat" tuşu
    // aynı extendQueue hattını çalıştırır (aşağıda, listenin son öğesi).
    // autoplayRadio (PlaybackService radyo-devamı) DOKUNULMADI.

    // REV9 Görev H (2026-10-06) — kuyruk sheet YATAY TAVANI: 0.56f oranı yatayda
    // (~360dp pencere) ~200dp'lik ezik bir sheet üretir (başlık + 2-3 satır,
    // sürüklenebilir liste ezilir — H raporu §1.1). Yatayda oran yerine tavan +
    // taban: pencere yüksekliğinin %70'i ile sınırlı, küçük ekranda min≤max
    // güvencesiyle taban yine tavana bağlı. Dikey davranış AYNEN 0.56f.
    val queueConfiguration = LocalConfiguration.current
    val queueIsLandscape =
        queueConfiguration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (queueIsLandscape) {
                    val queueCap = (queueConfiguration.screenHeightDp * 0.70f).dp
                    Modifier.heightIn(min = minOf(280.dp, queueCap), max = queueCap)
                } else {
                    // Sheet açılışta ekranın yarısını kaplar (kullanıcı kararı)
                    Modifier.fillMaxHeight(0.56f)
                }
            ),
    ) {
        val playableIds = com.ysiken.music.ui.components.LocalPlayableOfflineIds.current
        var offlineOnlyFilter by remember { mutableStateOf(false) }
        val displayedIndices = remember(visual.items, isOffline, offlineOnlyFilter, downloadedIds, playableIds) {
            if (!isOffline || !offlineOnlyFilter) {
                visual.items.indices.toList()
            } else {
                visual.items.indices.filter { idx ->
                    val e = visual.items[idx]
                    e.isCurrent || downloadedIds.contains(e.videoId) || playableIds.contains(e.videoId)
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Çalma Sırası (${displayedIndices.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isOffline) {
                    val chipActive = offlineOnlyFilter
                    Row(
                        modifier = Modifier
                            .clip(Shape16Dp)
                            .background(
                                if (chipActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                else Color.White.copy(alpha = 0.08f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (chipActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.18f),
                                shape = Shape16Dp,
                            )
                            .clickable { offlineOnlyFilter = !offlineOnlyFilter }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DownloadDone,
                            contentDescription = null,
                            tint = if (chipActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Yalnız Çevrimdışı",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (chipActive) Color.White else Color.White.copy(alpha = 0.8f),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                QueueOverflowMenu(
                    onClearQueue = onClearQueue,
                    onSaveQueueAsPlaylist = onSaveQueueAsPlaylist,
                    onShuffleUpcomingQueue = onShuffleUpcomingQueue,
                )
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {


            LazyColumn(
                Modifier
                    .fillMaxWidth(),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp),
            ) {
            items(
                count = displayedIndices.size,
                // ÇÖKME FİX'İ (2026-10-06): anahtar TAZE visual.keys'ten okunur +
                // getOrNull ile sınır-güvenli (ayrıntı: QueueVisualState dokümanı
                // — composition-dışı provider YENİ sayı ile ESKİ anahtarları
                // karıştırmamalı). Fallback "queueRow#idx" gerçek anahtarlarla
                // (videoId formatı) asla çakışmaz ve tekrarsızdır. Çekirdek:
                // [queueRowKeyFor] — birim test kontratı (QueueVisualStateTest).
                key = { listIdx -> queueRowKeyFor(visual.keys, displayedIndices, listIdx) },
                // FPS: homojen satır seti — reuse'ı netleştirir.
                contentType = { QUEUE_ROW_CONTENT_TYPE },
            ) { listIdx ->
                val index = displayedIndices.getOrNull(listIdx) ?: return@items
                val entry = visual.items.getOrNull(index) ?: return@items
                val liked = likedIds.contains(entry.videoId)
                val isEntryDownloaded = downloadedIds.contains(entry.videoId)
                val isEntryPlayable = isEntryDownloaded || playableIds.contains(entry.videoId)
                val isDimmed = isOffline && !isEntryPlayable
                // Swipe lambda'sı ilk composition'da yakalanır → index/entry
                // State'ten okunur (bayat index YANLIŞ şarkıyı işlemez)
                val currentIndex by rememberUpdatedState(index)
                val currentEntry by rememberUpdatedState(entry)
                // ÇİFT-TETİK KİLİDİ (komşu-silme fix'i 2/3 — REV11 Görev C):
                // hızlı fling / eşik-jitter'da confirmValueChange yönlü değer
                // için bir kez daha teyit edebiliyor → eski index-silmesi
                // İKİNCİ çağrıda KOMŞUYU siliyordu (kuyrukta bu kilit YOKTU;
                // emsal: PlaylistDetailScreen cihaz E2E bulgusu). Satır-başına
                // tek çağrı: tetiklenince kilitlenir; satır listeden düşünce
                // (key ayrılır) dispose olur, taze instance taze kilit alır.
                val removeFired = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                val dismissState = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        when (value) {
                            // HER İKİ YÖN (StartToEnd VE EndToStart) = Sıradan
                            // At (kullanıcı kararı 2026-10-06); Beğen 3-nokta
                            // menüde. Index/entry rememberUpdatedState ile taze
                            // okunur; silme KİMLİKLE (videoId + görsel ordinal)
                            // yapılır — bayat index komşuya sıçramaz.
                            SwipeToDismissBoxValue.StartToEnd,
                            SwipeToDismissBoxValue.EndToStart,
                            -> {
                                if (!isGuest && !currentEntry.isCurrent) {
                                    if (removeFired.compareAndSet(false, true)) {
                                        val i = currentIndex
                                        val ordinal = visual.items
                                            .take(i)
                                            .count { it.videoId == currentEntry.videoId }
                                        onRemove(currentEntry.videoId, ordinal)
                                        val mutable = visual.items.toMutableList()
                                        if (i in mutable.indices) {
                                            mutable.removeAt(i)
                                            onSetVisualQueue(mutable)
                                        }
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            SwipeToDismissBoxValue.Settled -> true
                        }
                    },
                    positionalThreshold = { totalDistance ->
                        totalDistance * QUEUE_SWIPE_DISMISS_FRACTION
                    },
                )
                // ATILMIŞ HOLDER REUSE KURTARMASI (komşu-silme fix'i 3/3):
                // rememberSaveable'lı dismiss state, satır anahtarı yeniden
                // kullanıldığında (videoId-tekrar remap'i) veya listeden çıkıp
                // geri girdiğinde "dismissed" pozda kalabiliyordu — satır
                // ekran dışı/alfasız çizilir. (Re)girişte ve anahtar
                // değişiminde kutuyu Settled'a çak: yeni instance'ta no-op.
                // (emsal: PlaylistDetailScreen undo-geri-gelme düzeltmesi.)
                LaunchedEffect(visual.keys.getOrNull(index) ?: "queueRow#$index") {
                    if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                        dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                    }
                }
                SwipeToDismissBox(
                    state = dismissState,
                    // Sola kaydırma = silme; çalan şarkı atılamaz (PlayerConnection
                    // zaten yoksayar — dismissed kalıp X görünmemesi için kapalı)
                    enableDismissFromEndToStart = !isGuest && !entry.isCurrent,
                    // Sağa kaydırma da artık silme — aynı kural çalan şarkıda:
                    // her iki yönde jest KAPALI.
                    enableDismissFromStartToEnd = !isGuest && !entry.isCurrent,
                    // ARKA PLAN KURALI (2026-10-06): RENK YOK — yandan hiçbir
                    // görüntü gelmez; satırın kendisi kaydırdıkça solar.
                    backgroundContent = {},
                    modifier = Modifier.animateItem(
                        // REORDER FİX'İ: sürükleme boyunca yerleşim SNAP — her
                        // yerel swap'ta spring restart'ı olmaz ("sürekli
                        // animasyon" yok); sürükleme bitince yaylanma geri gelir.
                        placementSpec = if (reorder.isDragging) {
                            snap()
                        } else {
                            spring(
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = IntOffset.VisibilityThreshold,
                            )
                        },
                    ),
                ) {
                    val canReorderRow = !isGuest && displayedIndices.size == visual.items.size
                    val rowContext = LocalContext.current
                    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
                    val queueCoverModel = remember(entry.videoId, entry.thumbnail) {
                        entry.coverModel()
                    }
                    val queueThumbRequest = remember(queueCoverModel, rowContext, isLowSpec) {
                        queueCoverModel?.let { model ->
                            val px = if (isLowSpec) 88 else 132
                            coil.request.ImageRequest.Builder(rowContext)
                                .data(model)
                                .size(px, px)
                                .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                                .allowHardware(!isLowSpec)
                                .crossfade(false)
                                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                                .build()
                        }
                    }
                    val formattedDuration = remember(entry.durationSec) {
                        if (entry.durationSec > 0) formatDuration(entry.durationSec) else ""
                    }
                    val onRowSeekClick = remember(index, onSeek) {
                        { onSeek(index) }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (canReorderRow) Modifier.reorderItem(reorder, index) else Modifier)
                            // Satır kaydırdıkça SOLAR: swipe progress eşik
                            // payına oranlanıp alpha 1→0; eşikte satır düşer.
                            // Durgun halde (targetValue == Settled) tam opak.
                            // FPS: durgun satırda yalnız targetValue okunur —
                            // alpha matematiği yalnız swipe-progress > 0 iken.
                            .graphicsLayer {
                                val guestAlpha = if (isGuest) 0.4f else 1f
                                val offlineAlpha = if (isDimmed) 0.38f else 1f
                                val dismissAlpha = if (dismissState.targetValue == SwipeToDismissBoxValue.Settled) {
                                    1f
                                } else {
                                    1f - (dismissState.progress / QUEUE_SWIPE_DISMISS_FRACTION)
                                        .coerceIn(0f, 1f)
                                }
                                alpha = guestAlpha * offlineAlpha * dismissAlpha
                            }
                            .clickable(enabled = !isGuest, onClick = onRowSeekClick)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(Shape8Dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (queueThumbRequest == null) {
                                com.ysiken.music.ui.cover.SongCover(
                                    title = entry.title,
                                    artist = entry.artist,
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 8.dp,
                                )
                            } else {
                                val brandLogoPainter = rememberBrandLogoCoverPainter()
                                AsyncImage(
                                    model = queueThumbRequest,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    error = brandLogoPainter,
                                    fallback = brandLogoPainter,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title,
                                // MADDE 3 (2026-10-06): kuyruk zemininde başlık
                                // kontrastı — tam beyaz + SemiBold (aktif/çalan
                                // satır primary, değişmedi).
                                color = if (entry.isCurrent) MaterialTheme.colorScheme.primary else Color.White,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                entry.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = com.ysiken.music.ui.components.GlassColors.White70,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // Beğen kalıcı izi: beğenme artık 3-nokta menüden
                        // (QueueOptionsSheet) yapılır; beğeniliyorsa satırda
                        // dolu kalp görünür (swipe'dan bağımsız).
                        if (liked) {
                            Icon(
                                Icons.Filled.Favorite,
                                contentDescription = "Beğenildi",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(15.dp),
                            )
                        }
                        // A1-5: bilinmeyen süre HİÇ çizilmez ("0:00" yasak)
                        if (formattedDuration.isNotEmpty()) {
                            Text(
                                formattedDuration,
                                style = MaterialTheme.typography.bodySmall,
                                color = com.ysiken.music.ui.components.GlassColors.White60,
                            )
                        }
                        // A1-6: indirme düğmesi menüye devroldu, satır ferahlatıldı
                        IconButton(
                            onClick = {
                                optionsRow = entry
                                optionsRowIndex = index
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = "Seçenekler",
                                tint = com.ysiken.music.ui.components.GlassColors.White70,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // LİSTEYİ UZAT HAPİ (REV11 Görev C): listenin SONUNDA gerçek tuş —
            // eski diben-zorlama/kuresinin yerine (kullanıcı kararı: "listenin
            // sonunda gelindiğinde uzat tuşu olmalı"). GlassKit cam hap dili
            // (GlassPill, sheet penceresinde backdrop=null tint-fallback).
            // Uzatma sürerken devre dışı + dönen gösterge. Guest'te yok
            // (kuyruk değiştirilemez — satır silme guest kuralıyla aynı).
            if (!isGuest) {
                item(key = "queueExtendRow") {
                    androidx.compose.foundation.layout.Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassPill(
                            backdrop = null,
                            onClick = if (isExtending) null else onExtend,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 20.dp,
                                vertical = 10.dp,
                            ),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isExtending) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF00F5D4),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Uzatılıyor…",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                } else {
                                    Icon(
                                        Icons.AutoMirrored.Filled.PlaylistAdd,
                                        contentDescription = null,
                                        tint = Color(0xFF00F5D4),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Uzat",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    // 3-nokta menüsü — kuyruk sheet'inin ÜSTünde ayrı dialog penceresi olarak
    // açılır; geri zinciri: menü → kuyruk → oynatıcı (her biri tek jest).
    val sheetContext = androidx.compose.ui.platform.LocalContext.current
    val optionsEntry = optionsRow
    if (optionsEntry != null && optionsRowIndex in visual.items.indices) {
        OptionsSheet(
            song = optionsEntry.toSong(),
            isLiked = likedIds.contains(optionsEntry.videoId),
            isDownloaded = downloadedIds.contains(optionsEntry.videoId),
            guestMode = isGuest,
            onDismiss = { optionsRow = null },
            canRemoveFromQueue = !isGuest && !optionsEntry.isCurrent,
            onRemoveFromQueue = {
                val targetIndex = optionsRowIndex
                optionsRow = null
                if (!isGuest && !optionsEntry.isCurrent && targetIndex in visual.items.indices) {
                    val ordinal = visual.items
                        .take(targetIndex)
                        .count { it.videoId == optionsEntry.videoId }
                    onRemove(optionsEntry.videoId, ordinal)
                    val mutable = visual.items.toMutableList()
                    if (targetIndex in mutable.indices) {
                        mutable.removeAt(targetIndex)
                        onSetVisualQueue(mutable)
                    }
                }
            },
            onToggleLike = {
                optionsRow = null
                onToggleLikeEntry(optionsEntry)
            },
            onRadio = {
                optionsRow = null
                if (!isGuest) onStartRadio(optionsEntry)
            },
            onAction = { option ->
                optionsRow = null
                when (option) {
                    is SongOption.PlayNext -> if (!isGuest) onPlayNext(optionsEntry)
                    is SongOption.Download -> if (!downloadedIds.contains(optionsEntry.videoId)) onDownload(optionsEntry)
                    is SongOption.JamSuggest -> {
                        onJamSuggest(optionsEntry)
                        android.widget.Toast.makeText(sheetContext, "Şarkı ev sahibine önerildi", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    is SongOption.JamAddToQueue -> {
                        onJamAddToQueue(optionsEntry)
                        android.widget.Toast.makeText(sheetContext, "Şarkı Jam sırasına eklendi", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    else -> {}
                }
            },
        )
    }
}


/**
 * Jam yönetim tuşu (Görev A2 revizyonu, 2026-10-06 — kullanıcı testi):
 *
 *  HAP HER ZAMAN KOMPAKT — alt aksiyon Row'unun düzenini ASLA bozmaz
 *  (eski akış HOST'ta Column'a genişleyip "sıradakiler tuşunu ekran dışına
 *  atıyordu"). HOST/GUEST yönetimi dokunuşla hapın ÜSTÜNDE açılan cam panelde;
 *  panel OVERLAY'dir (measure ölçümü 0x0 raporlar, içerik hapın üstüne taşar)
 *  → Row genişliği/yüksekliği panel açıkken bile değişmez.
 *
 *  - NONE:  "Jam" + Groups ikonu. Tek dokunuş = host başlat VE hapın üstündeki
 *           cam panel açılır (kullanıcı, 2026-10-21: "jam başlatılıp genişliyor,
 *           2 sn geniş dursun"). PAYLAŞIM YOK ("kullanıcı isteği olmadan davet
 *           linki paylaşıyor" şikayeti) — paylaşım yine yalnız paneldeki
 *           [Davet Linki] çipten.
 *  - HOST:  "Jam Aktif" + 8dp yeşil nokta (yeşil YALNIZ durum göstergesi;
 *           hap tint'i glassTint — yeşil hap rengi KALKTI, "rengi tema rengi
 *           olcak"). Dokunuş → panel: [Davet Linki][Devret][Ayrıl].
 *  - GUEST: "<host> ile Jam'desin" (maxLines=1 + Ellipsis). Dokunuş → panel:
 *           [Devir İste][Ayrıl].
 *
 *  Panel, yeni dokunuş gelmezse kendiliğinden kapanır ("genişledikten 3 sn sonra
 *  kendiliğinden küçülüp orijinal forma dönecek" — 2026-10-21 kullanıcı: "2 sn
 *  ise 3 sn olsun"; 3200ms sayaç = 200ms giriş animasyonu + 3000ms tam-geniş
 *  duruş); her yeni dokunuş zamanlayıcıyı tazeler. Giriş/çıkış:
 *  expandVertically+fadeIn / shrinkVertically+fadeOut (~200ms).
 */
@Composable
private fun JamControlPill(
    jamState: JamController.JamUiState,
    onStartHosting: () -> Unit,
    onShareInvite: () -> Unit,
    onTransfer: () -> Unit,
    onRequestTakeover: () -> Unit,
    onLeave: () -> Unit,
    backdrop: com.kyant.backdrop.Backdrop?,
    glassTint: () -> Color = { Color.Unspecified },
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    var isRequesting by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    // Zamanlayıcı yenileyici: her panel dokunuşunda artar → LaunchedEffect
    // yeniden başlar, 3.2 sn sayacı sıfırdan sayar.
    var panelTick by remember { mutableIntStateOf(0) }
    val isHost = jamState.role == JamController.Role.HOST
    val displayName = jamState.hostName?.ifBlank { "DJ" } ?: "DJ"

    // Rol değişimi: yalnız JAM'DAN ÇIKIŞTA (role NONE — ayrıl / oda koptu)
    // panel kapanır (bayat içerik kalmasın). İçeriğe GİRİŞ geçişleri (baştan
    // başlatan NONE→HOST dokunuşu, devir HOST→GUEST) paneli açık tutar —
    // aksi halde "jam başlatılıp genişliyor" akışında panel rol değişimiyle
    // anında söner (kullanıcının gördüğü ~1 sn erken sönmenin ana nedeni).
    // Misafirlik biterse "İsteniyor..." spinner'ı da sıfırlanır.
    LaunchedEffect(jamState.role) {
        if (jamState.role == JamController.Role.NONE) panelOpen = false
        if (jamState.role != JamController.Role.GUEST) isRequesting = false
    }
    // 3 SN GENİŞ DURMA + OTOMATİK KAPANMA (kullanıcı, 2026-10-21: "2 sn ise
    // 3 sn olsun"): 3200 = 200ms expandVertically giriş animasyonu +
    // 3000ms tam-geniş duruş. Yeni dokunuş (panelTick) zamanlayıcıyı tazeler.
    LaunchedEffect(panelOpen, panelTick) {
        if (panelOpen) {
            delay(8000)
            panelOpen = false
        }
    }

    val onTapPanel = {
        panelOpen = true
        panelTick++
    }

    Box {
        // Kompakt hap — Box'ın boyutunu TEK BELİRLEYEN çocuk (overlay payı yok).
        // P2-7 (REV9): hap GÖRSELİ korunur; tıklama, dikeyde min 48dp'lik dış
        // kutuda yakalanır (ripple hap şekliyle kırpılır — 20dp yarıçap).
        Box(
            modifier = Modifier
                // GUEST metni "<host> ile Jam'desin" uzarsa satırı zorlamasın —
                // alt aksiyon Row'u SpaceBetween; ellipsis devreye girer.
                .widthIn(max = 160.dp)
                .heightIn(min = 48.dp)
                .clip(Shape20Dp)
                .clickable {
                    when (jamState.role) {
                        // TEK DOKUNUŞ = BAŞLAT + GENİŞLE (kullanıcı, 2026-10-21:
                        // "jam başlatılıp genişliyor; 3 sn geniş dursun"). NONE
                        // dokunuşu host'u başlatır VE hapın üstündeki paneli
                        // açar; rol NONE→HOST değişse bile panel açık kalır
                        // (rol efekti yalnız NONE'a çıkışta kapatır). Paylaşım
                        // KENDİLİĞİNDEN DEĞİL — paneldeki [Davet Linki] çipten.
                        JamController.Role.NONE -> {
                            onStartHosting()
                            onTapPanel()
                        }
                        else -> onTapPanel()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            com.ysiken.music.ui.components.GlassSurface(
                backdrop = backdrop,
                shape = Shape20Dp,
                // RENK KURALI: hap tint'i daima tema rengi; yeşil yalnız HOST
                // durumundaki 8dp noktada (aşağıda).
                tintProducer = glassTint,
            ) {
                androidx.compose.animation.Crossfade(
                targetState = jamState.role,
                animationSpec = tween(250),
                label = "jamPillRole",
            ) { role ->
                when (role) {
                    JamController.Role.NONE -> Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Filled.Groups,
                            contentDescription = "Jam başlat",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Jam",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }

                    JamController.Role.HOST -> Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // 8dp yeşil nokta — yalnız DURUM göstergesi (misafir
                        // bağlıyken dolu, beklerken soluk).
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (jamState.guestConnected) Color(0xFF4CAF50)
                                    else Color(0xFF4CAF50).copy(alpha = 0.45f),
                                ),
                        )
                        Text(
                            text = "Jam Aktif",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }

                    else -> Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "$displayName ile Jam'desin",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                }
            }
        }

        // ÜSTTE AÇILAN CAM PANEL — SIFIR LAYOUT PAYLI overlay: ölçüm 0x0
        // raporlar, içerik hapın ÜSTÜNE taşar (alt aksiyon Row'unun üstünde
        // açılır). Row'daki diğer tuşlar (indirme/playlist/sıradakiler)
        // panel açıkken bile yerinde kalır.
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .layout { measurable, constraints ->
                    val gapPx = 8.dp.toPx() // hap tepesi ile panel dibi arası boşluk
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(0, 0) {
                        // Hapın üst-orta noktasına hizalı: yatayda hap merkezine
                        // ortala, dikeyde panelin dibi hapın tepesinin 8dp üstünde.
                        placeable.placeRelative(
                            x = -placeable.width / 2,
                            y = -(placeable.height + gapPx.roundToInt()),
                        )
                    }
                },
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = panelOpen && jamState.role != JamController.Role.NONE,
                enter = androidx.compose.animation.expandVertically(
                    animationSpec = tween(200),
                    expandFrom = Alignment.Bottom,
                ) + androidx.compose.animation.fadeIn(tween(200)),
                exit = androidx.compose.animation.shrinkVertically(
                    animationSpec = tween(200),
                    shrinkTowards = Alignment.Bottom,
                ) + androidx.compose.animation.fadeOut(tween(200)),
            ) {
                com.ysiken.music.ui.components.GlassSurface(
                    backdrop = backdrop,
                    shape = Shape16Dp,
                    tintProducer = glassTint,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isHost) {
                            val hostCode = jamState.roomCode ?: jamState.inviteLink.orEmpty()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (hostCode.isNotBlank()) "Kod: $hostCode" else "Jam Aktif",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                                    color = Color.White,
                                )
                                Text(
                                    text = if (jamState.guestConnected) "• Misafir bağlı" else "• Bekleniyor",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = if (jamState.guestConnected) 0.95f else 0.6f),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                JamChip(
                                    label = "Kopyala",
                                    background = Color.White.copy(alpha = 0.22f),
                                    onClick = {
                                        panelTick++
                                        if (hostCode.isNotBlank()) {
                                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(hostCode))
                                            Toast.makeText(context, "Jam kodu kopyalandı: $hostCode", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                )
                                JamChip(
                                    label = "Paylaş",
                                    background = Color.White.copy(alpha = 0.18f),
                                    onClick = {
                                        panelTick++
                                        onShareInvite()
                                    },
                                )
                                JamChip(
                                    label = "Devret",
                                    background = Color.White.copy(alpha = 0.18f),
                                    enabled = jamState.guestConnected,
                                    onClick = {
                                        panelTick++
                                        onTransfer()
                                    },
                                )
                                JamChip(
                                    label = "Odayı Kapat",
                                    background = Color(0xFFD32F2F).copy(alpha = 0.35f),
                                    onClick = {
                                        panelTick++
                                        onLeave()
                                    },
                                )
                            }
                        } else {
                            Text(
                                text = "$displayName ile Jam'desin",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Devir İste — spinner'lı çip (eski davranış korunur)
                                // P2-7 (REV9): dikey dokunma hedefi min 48dp (görsel korunur).
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clickable(enabled = !isRequesting) {
                                            panelTick++
                                            isRequesting = true
                                            onRequestTakeover()
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(Shape12Dp)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        if (isRequesting) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = Color.White,
                                                )
                                                Text(
                                                    text = "İsteniyor...",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = Color.White,
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = "Devir İste",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = Color.White,
                                            )
                                        }
                                    }
                                }
                                JamChip(
                                    label = "Jam'den Ayrıl",
                                    background = Color(0xFFD32F2F).copy(alpha = 0.35f),
                                    onClick = {
                                        panelTick++
                                        onLeave()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Jam panelindeki mini aksiyon çipi (eski JamStatusPill çip dilinin aynısı).
 *  enabled=false: çip soluklaşır ve tıklanamaz (Devret guard'ının UI katmanı).
 *  P2-7 (REV9): çip GÖRSELİ korunur (~26dp); tıklama dikeyde min 48dp'lik dış
 *  kutuda yakalanır (görsel içeride merkezlenir). */
@Composable
private fun JamChip(
    label: String,
    background: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(Shape12Dp)
                // Solukluk: arka plan ve metin ayrı ayrı alfa ile (katman hilesi yok).
                .background(if (enabled) background else background.copy(alpha = background.alpha * 0.35f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White.copy(alpha = if (enabled) 1f else 0.55f),
            )
        }
    }
}




@Composable
private fun QueueOverflowMenu(
    onClearQueue: () -> Unit,
    onSaveQueueAsPlaylist: () -> Unit,
    onShuffleUpcomingQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Kuyruk Seçenekleri",
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier
                .background(Color(0xFF0F0F10).copy(alpha = 0.96f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), remember { RoundedCornerShape(16.dp) }),
        ) {
            DropdownMenuItem(
                text = { Text("Kuyruğu Temizle", color = Color.White, style = MaterialTheme.typography.bodyMedium) },
                onClick = {
                    menuExpanded = false
                    onClearQueue()
                },
            )
            DropdownMenuItem(
                text = { Text("Listeye Kaydet", color = Color.White, style = MaterialTheme.typography.bodyMedium) },
                onClick = {
                    menuExpanded = false
                    onSaveQueueAsPlaylist()
                },
            )
            DropdownMenuItem(
                text = { Text("Kuyruğu Karıştır", color = Color.White, style = MaterialTheme.typography.bodyMedium) },
                onClick = {
                    menuExpanded = false
                    onShuffleUpcomingQueue()
                },
            )
        }
    }
}

