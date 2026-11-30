// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import android.widget.Toast
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ysiken.music.R
import com.ysiken.music.core.common.toSong
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.cover.SongCover
import com.ysiken.music.ui.components.AppBrandLogo
import com.ysiken.music.ui.components.EmptyState
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.keyedSongRows
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassRow
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.components.LocalOfflineMode
import com.ysiken.music.ui.components.SectionTitle
import com.ysiken.music.ui.components.SongItem

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenOptions: (Song) -> Unit,
    // Nötr cam (2026-10-05 mülakat): Keşfet'in 4 yapısal yüzeyi artık dinamik tint ALMIYOR;
    // parametre, MainActivity imzası bozulmasın diye korundu. Geri dönüş: aşağıdaki
    // işaretli 4 yerde GlassPill/GlassSurface'e tint = glassTint vermek.
    glassTint: Color = Color.Unspecified,
    glassTintProducer: () -> Color = { glassTint },
    backdrop: com.kyant.backdrop.Backdrop?,
    onOpenLibrary: () -> Unit = {},
    onOpenHiFi: () -> Unit = {},
    onStartJam: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onBrowse: (String) -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val recent by viewModel.recentSnapshot.collectAsStateWithLifecycle()
    val appSettings by viewModel.settings.collectAsStateWithLifecycle()
    val liked by viewModel.likedSongs.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloaded by viewModel.downloadedSongs.collectAsStateWithLifecycle(initialValue = emptyList())
    val feedState by viewModel.feedState.collectAsStateWithLifecycle()
    val refreshingShelfId by viewModel.refreshingShelfId.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
    val likedIds by viewModel.likedIds.collectAsStateWithLifecycle()
    val jamState by viewModel.jamController.state.collectAsStateWithLifecycle()
    // Jam host listeleri misafir tarafında canlı güncellenir; satırlar anahtar
    // taşıyan modelle beslenir (key lambda'sı delege listeye indeksle erişmez).
    val hostLikedRows = remember(jamState.hostLikedSongs) {
        keyedSongRows(jamState.hostLikedSongs) { it.videoId }
    }
    val hostRecentRows = remember(jamState.hostRecentSongs) {
        keyedSongRows(jamState.hostRecentSongs) { it.videoId }
    }
    val isGuest = jamState.role == com.ysiken.music.data.jam.JamController.Role.GUEST
    val hostDisplayName = jamState.hostName?.ifBlank { "DJ" } ?: "DJ"
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    var selectedHomeTab by remember { mutableIntStateOf(0) }
    var hostLikedExpanded by remember { mutableStateOf(false) }
    var expandedPlaylistIds by remember { mutableStateOf(setOf<String>()) }

    // Cam üst bar (başlık kapsülü + Ayarlar çemberi) ölçülür; liste içeriği onun
    // GlassTokens.HeaderOffset kadar altından başlar (SearchScreen onSizeChanged deseni —
    // sabit 80dp kalktı: kapsül yüksekliği değişince içerik kendini hizalar).
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset
    val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    val peekCardWidth = remember(screenWidth) {
        val availableWidth = screenWidth - (GlassTokens.PadScreenH * 2) - (12.dp * 3)
        (availableWidth / 3.5f).coerceAtLeast(88.dp)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        val recentTop6 = remember(recent) { recent.distinctBy { it.videoId }.take(6) }
        val downloadedSongs = remember(downloaded) {
            downloaded.distinctBy { it.videoId }.take(10).map { it.toSong() }
        }
        val downloadedTop10Count = downloadedSongs.size

    val importToast by viewModel.importToast.collectAsStateWithLifecycle()
    val homeContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(importToast) {
        importToast?.let {
            Toast.makeText(homeContext, it, Toast.LENGTH_SHORT).show()
            viewModel.clearImportToast()
        }
    }

        val pullRefreshState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = feedState.isRefreshing,
            onRefresh = { viewModel.loadFeed(true); viewModel.refreshRecentSnapshot() },
            modifier = Modifier.fillMaxSize(),
            // Görev C (2026-10-06): pull-to-refresh göstergesi artık albüm tinti
            // alır (kullanıcı: "keşfetteki o yukardan gelen yuvarlağı tint yapmayı
            // unutmuşsun"). Kapsül = glassTint; spinner rengi kontrast kuralından
            // (glassContentColor — kural 33) gelir.
            indicator = {
                val hasTint = glassTint != Color.Unspecified && glassTint != Color.Transparent
                val container = if (hasTint) glassTint else MaterialTheme.colorScheme.surfaceContainerHigh
                val content = if (hasTint) com.ysiken.music.ui.components.glassContentColor(glassTint) else MaterialTheme.colorScheme.primary
                androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = feedState.isRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = container,
                    color = content,
                )
            },
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
            ) {
                // Misafir modunda iki sekmeli şık cam geçiş: [Benim Keşfetim] | [${hostDisplayName}'ın Dünyası]
                if (isGuest) {
                    item(key = "guest_tabs", contentType = "guest_tabs") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = GlassTokens.PadScreenH, vertical = 6.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            // DİNAMİK TINT GERİ GELDİ (2026-10-06 kullanıcı kararı:
                            // "keşfette ayarlamıştım, silme") — nötr kuraldan dönüş tek satır.
                            GlassPill(
                                backdrop = backdrop,
                                tint = glassTint,
                                contentPadding = PaddingValues(4.dp),
                            ) {
                                val tab1Selected = selectedHomeTab == 0
                                val tab1Bg by animateColorAsState(
                                    targetValue = if (tab1Selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    label = "guestTab1Bg",
                                )
                                Box(
                                    modifier = Modifier
                                        // eski r16 iç sekme kutusu → token: ShapeChip(18) kapsülün
                                        // 4dp iç boşluğuyla eş merkezli iç kutu (18-4=14)
                                        .clip(GlassTokens.ShapeCard)
                                        .background(tab1Bg)
                                        .clickable { selectedHomeTab = 0 }
                                        .padding(
                                            horizontal = GlassTokens.PadCapsuleH,
                                            vertical = GlassTokens.PadCapsuleV,
                                        ),
                                ) {
                                    Text(
                                        "Benim Keşfetim",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = com.ysiken.music.ui.components.LocalGlassContentColor.current,
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                val tab2Selected = selectedHomeTab == 1
                                val tab2Bg by animateColorAsState(
                                    targetValue = if (tab2Selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    label = "guestTab2Bg",
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(GlassTokens.ShapeCard)
                                        .background(tab2Bg)
                                        .clickable { selectedHomeTab = 1 }
                                        .padding(
                                            horizontal = GlassTokens.PadCapsuleH,
                                            vertical = GlassTokens.PadCapsuleV,
                                        ),
                                ) {
                                    Text(
                                        "${hostDisplayName}'ın Dünyası",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = com.ysiken.music.ui.components.LocalGlassContentColor.current,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }

                if (isGuest && selectedHomeTab == 1) {
                    val hasAnyHostData = jamState.hostLikedSongs.isNotEmpty() ||
                        jamState.hostPlaylists.isNotEmpty() ||
                        jamState.hostRecentSongs.isNotEmpty()

                    if (hasAnyHostData) {
                        // 1. Sırada: Host'un Beğenilenleri (Kalp ikonlu kart, kaç şarkı olduğunu belirten, tıklanınca açılan)
                        item(key = "host_liked_title", contentType = "header") {
                            SectionTitle("${hostDisplayName}'ın Beğenilenleri")
                        }
                        item(key = "host_liked_header", contentType = "host_expandable_card") {
                            // Host satırı: camsız STATİK kutucuk (eski el yapımı White@0.05 + padding 12 → GlassCard static)
                            GlassCard(
                                backdrop = backdrop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                                onClick = { hostLikedExpanded = !hostLikedExpanded },
                                static = true,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(GlassTokens.ShapeTile) // eski 10dp ikon kutusu → token
                                        .background(Color(0xFFE91E63).copy(alpha = 0.25f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Favorite,
                                        contentDescription = null,
                                        tint = Color(0xFFE91E63),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Beğenilen Şarkılar",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                    )
                                    Text(
                                        text = "${jamState.hostLikedSongs.size} şarkı",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.importHostLikedSongs(hostDisplayName, jamState.hostLikedSongs)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.BookmarkAdd,
                                        contentDescription = "Kitaplığıma Kaydet",
                                        tint = Color(0xFFE91E63),
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                val chevronRotation by animateFloatAsState(
                                    targetValue = if (hostLikedExpanded) 180f else 0f,
                                    label = "hostLikedChevron",
                                )
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                                    modifier = Modifier.graphicsLayer {
                                        rotationZ = chevronRotation
                                    },
                                )
                            }
                        }
                        if (hostLikedExpanded) {
                            if (jamState.hostLikedSongs.isEmpty()) {
                                item(key = "host_liked_empty", contentType = "empty_hint") {
                                    Text(
                                        text = "Henüz beğenilen şarkı yok",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .padding(start = 32.dp, top = 4.dp, bottom = 8.dp),
                                    )
                                }
                            } else {
                                items(
                                    items = hostLikedRows,
                                    key = { it.key },
                                    contentType = { "host_liked_row" },
                                ) { row ->
                                    val item = row.item
                                    val song = remember(item.videoId) {
                                        Song(
                                            videoId = item.videoId,
                                            title = item.title,
                                            artist = item.artist,
                                            thumbnail = item.thumbnail,
                                            durationSec = item.durationSec,
                                        )
                                    }
                                    RecentSongRow(
                                        song = song,
                                        onClick = { viewModel.jamController.openSongSuggestion(song) },
                                        onOptions = { onOpenOptions(song) },
                                        downloadedIds = downloadedIds,
                                    )
                                }
                            }
                        }

                        // 2. Sırada: Host'un Çalma Listeleri (Tıklanınca şarkıları açılan)
                        if (jamState.hostPlaylists.isNotEmpty()) {
                            item(key = "host_playlists_title", contentType = "header") {
                                Spacer(Modifier.height(16.dp))
                                SectionTitle("${hostDisplayName}'ın Çalma Listeleri")
                            }
                            jamState.hostPlaylists.distinctBy { it.id }.forEach { playlist ->
                                val isExpanded = expandedPlaylistIds.contains(playlist.id)
                                item(key = "host_playlist_${playlist.id}", contentType = "host_expandable_card") {
                                    // Host satırı: camsız STATİK kutucuk (GlassCard static)
                                    GlassCard(
                                        backdrop = backdrop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                                        onClick = {
                                            expandedPlaylistIds = if (isExpanded) {
                                                expandedPlaylistIds - playlist.id
                                            } else {
                                                expandedPlaylistIds + playlist.id
                                            }
                                        },
                                        static = true,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(GlassTokens.ShapeTile) // eski 10dp ikon kutusu → token
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                // P3-12 (REV9): host liste SATIR ikonu —
                                                // "liste aç" anlamı PlaylistPlay (PlaylistAdd
                                                // "listeye ekle" aksiyonunun ikonu; çakışma giderildi).
                                                Icons.Filled.PlaylistPlay,
                                                contentDescription = null,
                                                tint = Color.White,
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                playlist.name,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                                color = Color.White,
                                            )
                                            Text(
                                                "${playlist.songCount.coerceAtLeast(playlist.songs.size)} şarkı",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                viewModel.importHostPlaylist(playlist)
                                            },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                                contentDescription = "Listeyi Kitaplığıma Kopyala",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        val chevronRotation by animateFloatAsState(
                                            targetValue = if (isExpanded) 180f else 0f,
                                            label = "hostPlChevron_${playlist.id}",
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                                            modifier = Modifier.graphicsLayer {
                                                rotationZ = chevronRotation
                                            },
                                        )
                                    }
                                }
                                if (isExpanded) {
                                    if (playlist.songs.isEmpty()) {
                                        item(key = "host_pl_empty_${playlist.id}", contentType = "empty_hint") {
                                            Text(
                                                text = "Bu listede henüz şarkı yok",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White.copy(alpha = 0.5f),
                                                modifier = Modifier
                                                    .padding(start = 32.dp, top = 4.dp, bottom = 8.dp),
                                            )
                                        }
                                    } else {
                                        items(
                                            count = playlist.songs.size,
                                            key = { "host_pl_${playlist.id}_${playlist.songs[it].videoId}_$it" },
                                            contentType = { "host_playlist_row" },
                                        ) { sIndex ->
                                            val item = playlist.songs[sIndex]
                                            val song = remember(item.videoId) {
                                                Song(
                                                    videoId = item.videoId,
                                                    title = item.title,
                                                    artist = item.artist,
                                                    thumbnail = item.thumbnail,
                                                    durationSec = item.durationSec,
                                                )
                                            }
                                            RecentSongRow(
                                                song = song,
                                                onClick = { viewModel.jamController.openSongSuggestion(song) },
                                                onOptions = { onOpenOptions(song) },
                                                modifier = Modifier,
                                                downloadedIds = downloadedIds,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 3. Sırada: Host'un Son Dinlenenleri (Beğenilenler ve Çalma Listeleri'nin altında)
                        if (jamState.hostRecentSongs.isNotEmpty()) {
                            item(key = "host_recent_title", contentType = "header") {
                                Spacer(Modifier.height(16.dp))
                                SectionTitle("${hostDisplayName}'ın Son Dinledikleri")
                            }
                            items(
                                items = hostRecentRows,
                                key = { it.key },
                                contentType = { "host_recent_row" },
                            ) { row ->
                                val item = row.item
                                val song = remember(item.videoId) {
                                    Song(
                                        videoId = item.videoId,
                                        title = item.title,
                                        artist = item.artist,
                                        thumbnail = item.thumbnail,
                                        durationSec = item.durationSec,
                                    )
                                }
                                RecentSongRow(
                                    song = song,
                                    onClick = { viewModel.jamController.openSongSuggestion(song) },
                                    onOptions = { onOpenOptions(song) },
                                    downloadedIds = downloadedIds,
                                )
                            }
                        }
                    } else {
                        item(key = "host_empty_state", contentType = "empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "${hostDisplayName} henüz kütüphane paylaşmadı",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                } else {
                    // 1. Kişiselleştirilmiş öneri rafları — Keşfet'in ana içeriği en üstte
                    if (feedState.isLoading && feedState.shelves.isEmpty()) {
                        item(key = "feed_loading", contentType = "loading") {
                            androidx.compose.foundation.layout.Box(
                                Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    // Öneriler yüklenemedi + raf boş: küçük nötr cam retry hapı.
                    // Raf doluysa gösterilmez (sessiz toparlanma).
                    val feedError = feedState.error
                    if (feedError != null && !feedState.isLoading && feedState.shelves.isEmpty()) {
                        item(key = "feed_error", contentType = "feed_error") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                // DİNAMİK TINT GERİ GELDİ (2026-10-06 kullanıcı kararı).
                                GlassPill(
                                    backdrop = backdrop,
                                    tint = glassTint,
                                    contentPadding = PaddingValues(
                                        start = GlassTokens.PadCapsuleH,
                                        end = 8.dp,
                                        top = 6.dp,
                                        bottom = 6.dp,
                                    ),
                                ) {
                                    Text(
                                        text = feedError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.65f),
                                    )
                                    Text(
                                        text = "Tekrar Dene",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                        modifier = Modifier
                                            .clip(GlassTokens.ShapeCard) // eski r14 → token
                                            .background(MaterialTheme.colorScheme.primary)
                                            .clickable(role = Role.Button) { viewModel.retryFeed() }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                            .heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                    }
                    // Boş raf çıkmazı: yükleme bitti, hata yok ama gösterilecek raf da yok.
                    // Kullanıcıya bembeyaz/boş bir ekran yerine bilgilendirici kart +
                    // "Tekrar Dene" sunulur (snapshot da yoksa buraya düşülür).
                    val feedEmpty = !feedState.isLoading &&
                        !feedState.isRefreshing &&
                        feedState.error == null &&
                        feedState.shelves.isEmpty()
                    if (feedEmpty) {
                        item(key = "feed_empty", contentType = "feed_empty") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                EmptyState(
                                    text = if (feedState.isOfflineFeed) {
                                        "Çevrimdışı modda gösterilecek içerik yok.\nİnternete bağlanınca öneriler gelecek."
                                    } else {
                                        "Şu an için öneri bulunamadı."
                                    },
                                )
                                GlassPill(
                                    backdrop = backdrop,
                                    tint = glassTint,
                                    contentPadding = PaddingValues(
                                        horizontal = GlassTokens.PadCapsuleH,
                                        vertical = 6.dp,
                                    ),
                                ) {
                                    Text(
                                        text = "Tekrar Dene",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                        modifier = Modifier
                                            .clip(GlassTokens.ShapeCard)
                                            .background(MaterialTheme.colorScheme.primary)
                                            .clickable(role = Role.Button) { viewModel.retryFeed() }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                            .heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                    }
                    feedState.shelves.distinctBy { it.id }.forEachIndexed { index, shelf ->
                        item(
                            key = shelf.id,
                            contentType = if (shelf.id == "quick_picks") "shelf_quick_picks" else "shelf_row",
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = GlassTokens.PadScreenH),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SectionTitle(shelf.title, modifier = Modifier.weight(1f, fill = false))
                                val isRefreshingThis = refreshingShelfId == shelf.id
                                ShelfRefreshButton(
                                    title = shelf.title,
                                    isRefreshing = isRefreshingThis,
                                    onClick = { viewModel.refreshShelf(shelf.id) },
                                )
                            }

                            if (shelf.id == "quick_picks") {
                                val qpSongs = remember(shelf.songs) { shelf.songs.distinctBy { it.videoId } }
                                // A3-1 (2026-10-13 mutabakat): 3 satır + %82 genişlik — sağdan 60-70dp
                                // sonraki kart kabası görünsün (scroll affordance). 320dp sabiti YASAK.
                                val qpCardWidth = screenWidth * 0.82f
                                LazyHorizontalGrid(
                                    rows = GridCells.Fixed(3),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    contentPadding = PaddingValues(horizontal = GlassTokens.PadScreenH),
                                    modifier = Modifier.fillMaxWidth().height(224.dp),
                                ) {
                                    items(
                                        count = qpSongs.size,
                                        key = { "qp_${qpSongs[it].videoId}" },
                                        contentType = { "song_row" },
                                    ) { i ->
                                        val song = qpSongs[i]
                                        val onQpClick = remember(song, viewModel) {
                                            { viewModel.startRadio(song) }
                                        }
                                        val onQpOptions = remember(song, onOpenOptions) {
                                            { onOpenOptions(song) }
                                        }
                                        Box(Modifier.width(qpCardWidth)) {
                                            RecentSongRow(
                                                song = song,
                                                onClick = onQpClick,
                                                onOptions = onQpOptions,
                                                downloadedIds = downloadedIds,
                                            )
                                        }
                                    }
                                }
                            } else {
                                val shelfSongs = remember(shelf.songs) { shelf.songs.distinctBy { it.videoId } }
                                val shelfRowState = androidx.compose.runtime.saveable.rememberSaveable(shelf.id, saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
                                    androidx.compose.foundation.lazy.LazyListState()
                                }
                                LazyRow(
                                    state = shelfRowState,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(horizontal = GlassTokens.PadScreenH),
                                ) {
                                    items(
                                        count = shelfSongs.size,
                                        key = { "shelf_${shelf.id}_${shelfSongs[it].videoId}" },
                                        contentType = { "shelf_card" },
                                    ) { i ->
                                        val song = shelfSongs[i]
                                        val context = androidx.compose.ui.platform.LocalContext.current
                                        val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
                                        val localArtPath = song.localThumbPath ?: song.localCoverPath
                                        val thumbModel: Any = remember(localArtPath, song.thumbnail, song.videoId, isLowSpec) {
                                            val modelData: Any = when {
                                                !localArtPath.isNullOrBlank() -> localArtPath
                                                song.thumbnail.isNotBlank() -> if (isLowSpec) com.ysiken.music.core.network.parser.lowResThumbnail(song.thumbnail) else com.ysiken.music.core.network.parser.highResThumbnail(song.thumbnail)
                                                song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:") -> "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg"
                                                else -> ""
                                            }
                                            coil.request.ImageRequest.Builder(context)
                                                .data(modelData)
                                                .size(if (isLowSpec) 120 else 264)
                                                .bitmapConfig(if (com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps) android.graphics.Bitmap.Config.HARDWARE else android.graphics.Bitmap.Config.RGB_565)
                                                .allowHardware(com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps)
                                                .crossfade(false)
                                                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                                                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                                                .build()
                                        }
                                        val onShelfCardClick = remember(song, viewModel) {
                                            { viewModel.startRadio(song) }
                                        }
                                        GlassMediaCard(
                                            song = song,
                                            width = peekCardWidth,
                                            thumbModel = thumbModel,
                                            onClick = onShelfCardClick,
                                            modifier = Modifier,
                                            downloadedIds = downloadedIds,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Son Dinlenenler — RAF ALTTA, dinleme geçmişi gibi çalışır
                    if (appSettings.showListenHistory && recentTop6.isNotEmpty()) {
                        item(key = "title_recent", contentType = "header") {
                            Spacer(Modifier.height(12.dp))
                            SectionTitle("Son Dinlenenler")
                        }
                        items(
                            count = recentTop6.size,
                            key = { "recent_${recentTop6[it].videoId}" },
                            contentType = { "song_row" },
                        ) { index ->
                            val entity = recentTop6[index]
                            val song = remember(entity.videoId, entity.localThumbPath) { entity.toSong() }
                            val onRecentClick = remember(song.videoId, viewModel) {
                                { viewModel.playRecentFromHome(song.videoId) }
                            }
                            val onRecentOptions = remember(song, onOpenOptions) {
                                { onOpenOptions(song) }
                            }
                            RecentSongRow(
                                song = song,
                                onClick = onRecentClick,
                                onOptions = onRecentOptions,
                                downloadedIds = downloadedIds,
                            )
                        }
                    }

                    // 3. Beğenilen Şarkılar — Minimal Yatay Liste
                    if (liked.isNotEmpty()) {
                        item(key = "title_liked", contentType = "header") {
                            Spacer(Modifier.height(12.dp))
                            SectionTitle("Beğenilen Şarkılar")
                        }
                        item(key = "row_liked", contentType = "shelf_row") {
                            val likedRowState = androidx.compose.runtime.saveable.rememberSaveable("liked_row", saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
                                androidx.compose.foundation.lazy.LazyListState()
                            }
                            val displayedLiked = remember(liked) { liked.distinctBy { it.videoId }.take(15) }
                            LazyRow(
                                state = likedRowState,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                contentPadding = PaddingValues(horizontal = GlassTokens.PadScreenH),
                            ) {
                                items(
                                    count = displayedLiked.size,
                                    key = { "liked_${displayedLiked[it].videoId}" },
                                    contentType = { "shelf_card" },
                                ) { index ->
                                    val entity = displayedLiked[index]
                                    val song = remember(entity.videoId, entity.localThumbPath) { entity.toSong() }
                                    val context = androidx.compose.ui.platform.LocalContext.current
                                    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
                                    val localArtPath = song.localThumbPath ?: song.localCoverPath
                                    val thumbModel: Any = remember(localArtPath, song.thumbnail, song.videoId, isLowSpec) {
                                        val modelData: Any = when {
                                            !localArtPath.isNullOrBlank() -> localArtPath
                                            song.thumbnail.isNotBlank() -> com.ysiken.music.core.network.parser.lowResThumbnail(song.thumbnail)
                                            song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:") -> "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg"
                                            else -> ""
                                        }
                                        coil.request.ImageRequest.Builder(context)
                                            .data(modelData)
                                            .size(96)
                                            .bitmapConfig(if (com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps) android.graphics.Bitmap.Config.HARDWARE else android.graphics.Bitmap.Config.RGB_565)
                                            .allowHardware(com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps)
                                            .crossfade(false)
                                            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                                            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                                            .build()
                                    }
                                    val onLikedClick = remember(song.videoId, viewModel) {
                                        { viewModel.playLikedFromHome(song.videoId) }
                                    }
                                    GlassMediaCard(
                                        song = song,
                                        width = peekCardWidth,
                                        thumbModel = thumbModel,
                                        onClick = onLikedClick,
                                        downloadedIds = downloadedIds,
                                    )
                                }
                            }
                        }
                    }

                    // 4. Son İndirilenler — Minimal Satırlar (Sanallaştırılmış)
                    if (downloadedTop10Count > 0) {
                        item(key = "title_downloaded", contentType = "header") {
                            Spacer(Modifier.height(12.dp))
                            SectionTitle("Son İndirilenler")
                        }
                        items(
                            count = downloadedTop10Count,
                            key = { "downloaded_${downloadedSongs[it].videoId}" },
                            contentType = { "song_row" },
                        ) { index ->
                            val song = downloadedSongs[index]
                            val onDownloadedClick = remember(song.videoId, viewModel) {
                                { viewModel.playDownloadedFromHome(song.videoId) }
                            }
                            val onDownloadedOptions = remember(song, onOpenOptions) {
                                { onOpenOptions(song) }
                            }
                            SongItem(
                                song = song,
                                isDownloaded = true,
                                isDownloading = false,
                                downloadProgress = 0,
                                onClick = onDownloadedClick,
                                onDownload = NoOpLambda,
                                onOptions = onDownloadedOptions,
                            )
                        }
                    }
                }
            }
        }

        // Floating cam üst bar: nötr başlık kapsülü + dairesel Ayarlar butonu.
        // Ölçüm: onSizeChanged → LazyColumn içerik açığı (headerSpacing = ölçüm + HeaderOffset).
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(horizontal = GlassTokens.PadScreenH, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // DİNAMİK TINT GERİ GELDİ (2026-10-06 kullanıcı kararı: mini bardaki
            // albüm rengi kapsülü de kaplasın — GlassHeaderCapsule(tint=)).
            GlassHeaderCapsule(
                backdrop = backdrop,
                // Başlık logosu (2026-10-06, kullanıcı kararı): marka ikonu
                // (el + üçgen) — Görev E ile programatik boyamada (ic_logo_hand
                // + aksan tint). Boyut eski logonunkiyle aynı (24dp).
                leading = {
                    AppBrandLogo(size = 24.dp)
                },
                title = "Ysiken Music",
                tint = glassTint,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (jamState.role != com.ysiken.music.data.jam.JamController.Role.NONE) {
                    val isHost = jamState.role == com.ysiken.music.data.jam.JamController.Role.HOST
                    GlassPill(
                        backdrop = backdrop,
                        tint = if (isHost) Color(0xFFD32F2F).copy(alpha = 0.25f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                        modifier = Modifier.clickable {
                            viewModel.jamController.leave()
                            Toast.makeText(
                                homeContext,
                                if (isHost) "Jam oturumu kapatıldı" else "Jam oturumundan ayrıldınız",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = if (isHost) Icons.Filled.Close else Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = if (isHost) "Jam'i Kapat" else "Ayrıl",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (isHost) "Jam Kapat" else "Ayrıl",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                        )
                    }
                }

                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onOpenSettings,
                    icon = Icons.Filled.Settings,
                    contentDescription = "Ayarlar",
                    tint = glassTint,
                )
            }
        }
    }
}


/**
 * Keşfet şarkı satırı — artık GlassKit.GlassRow'a delege eder (2026-10-05):
 * 15sp başlık / 13sp alt / 62dp min yükseklik / 50dp ShapeThumb token'larda.
 * Kapak çözümleme (yerel dosya → düşük çözünürlüklü URL) burada kalır.
 */
@Composable
private fun RecentSongRow(
    song: Song,
    onClick: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
    downloadedIds: Set<String> = emptySet(),
) {
    val isOffline = LocalOfflineMode.current
    val playableIds = com.ysiken.music.ui.components.LocalPlayableOfflineIds.current
    val isDimmed = isOffline && !downloadedIds.contains(song.videoId) && !playableIds.contains(song.videoId)
    val context = androidx.compose.ui.platform.LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val localArtPath = song.localThumbPath ?: song.localCoverPath
    val hasThumb = !localArtPath.isNullOrBlank() || song.thumbnail.isNotBlank() || (song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:"))
    val thumbModel: Any = remember(localArtPath, song.thumbnail, song.videoId, isLowSpec) {
        val modelData: Any = when {
            !localArtPath.isNullOrBlank() -> localArtPath
            song.thumbnail.isNotBlank() -> com.ysiken.music.core.network.parser.lowResThumbnail(song.thumbnail)
            song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:") -> "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg"
            else -> ""
        }
        coil.request.ImageRequest.Builder(context)
            .data(modelData)
            .size(96)
            .bitmapConfig(if (com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps) android.graphics.Bitmap.Config.HARDWARE else android.graphics.Bitmap.Config.RGB_565)
            .allowHardware(com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps)
            .crossfade(false)
            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
            .build()
    }
    GlassRow(
        modifier = if (isDimmed) modifier.graphicsLayer { alpha = 0.38f } else modifier,
        title = song.title,
        subtitle = song.artist.ifBlank { "Bilinmeyen sanatçı" },
        onClick = onClick,
        thumb = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!hasThumb) {
                    SongCover(
                        title = song.title,
                        artist = song.artist,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 8.dp,
                    )
                }
                if (hasThumb) {
                    AsyncImage(
                        model = thumbModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        },
        trailing = {
            IconButton(
                onClick = onOptions,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Seçenekler",
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

@Composable
private fun ShelfRefreshButton(
    title: String,
    isRefreshing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        enabled = !isRefreshing,
        modifier = modifier.size(48.dp),
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isRefreshing) {
                val infiniteTransition = rememberInfiniteTransition(label = "shelf_spin")
                val rotation by infiniteTransition.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 750, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                    label = "spin_angle",
                )
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "$title Yenileniyor",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = rotation },
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "$title Yenile",
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private val NoOpLambda: () -> Unit = {}

/** A3-3 (2026-10-13 mutabakat): tek yatay medya kartı — ShapeCard yarıçapı,
 *  mat zemin (K2), LocalGlassContentColor, hardcoded beyaz yok. */
@Composable
private fun GlassMediaCard(
    song: Song,
    width: androidx.compose.ui.unit.Dp,
    thumbModel: Any,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloadedIds: Set<String> = emptySet(),
) {
    val isOffline = LocalOfflineMode.current
    val playableIds = com.ysiken.music.ui.components.LocalPlayableOfflineIds.current
    val isDimmed = isOffline && !downloadedIds.contains(song.videoId) && !playableIds.contains(song.videoId)
    val contentColor = LocalGlassContentColor.current
    val subtitleColor = remember(contentColor) { contentColor.copy(alpha = GlassTokens.RowSubAlpha) }
    Column(
        modifier
            .then(
                if (isDimmed) {
                    Modifier.graphicsLayer { alpha = 0.38f }
                } else {
                    Modifier
                },
            )
            .width(width)
            .clip(GlassTokens.ShapeCard)
            .clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(GlassTokens.ShapeCard),
            contentAlignment = Alignment.Center,
        ) {
            // Görsel modeli doluysa marka logosu + gradyan fallback'i çizme
            // (kart başına ekstra vektör + shader overdraw).
            val hasThumb = remember(thumbModel) {
                when (thumbModel) {
                    is coil.request.ImageRequest -> thumbModel.data.toString().isNotBlank()
                    is String -> thumbModel.isNotBlank()
                    else -> true
                }
            }
            if (!hasThumb) {
                SongCover(
                    title = song.title,
                    artist = song.artist,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 14.dp,
                )
            } else {
                AsyncImage(
                model = thumbModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            song.title,
            style = MaterialTheme.typography.titleMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            song.artist,
            style = MaterialTheme.typography.bodySmall,
            color = subtitleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
