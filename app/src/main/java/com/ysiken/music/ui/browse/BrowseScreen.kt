// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.browse
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.ImmutableSet
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.core.common.toImmutableSet
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.components.EmptyState
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassRow
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.components.SongItem

@Composable
fun BrowseScreen(
    onBack: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenOptions: (Song) -> Unit,
    glassTint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: BrowseViewModel = hiltViewModel(),
) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
    val tasks by viewModel.downloadRepository.tasks.collectAsStateWithLifecycle()
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current

    // Cam üst bar ölçümü: içerik tam ekran akar, ilk içerik barın HeaderOffset
    // altında başlar (SearchScreen 130-140 / HomeScreen 106-125 overlay deseni).
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    // Üst bar kapsülü açılan sayfanın adını taşır
    val topBarTitle = when (val r = result) {
        is BrowseResult.AlbumDetail -> r.album.title
        is BrowseResult.ArtistDetail -> r.artist.name
        is BrowseResult.PlaylistDetail -> r.playlist.title
        else -> ""
    }

    // Ortak gradyan arka plan — diğer ekranlardaki desenle aynı (Theme.kt sözleşmesi)
    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        // Yükleniyor/hata/içerik arası ani kesme yerine yumuşak geçiş (tween 200 —
        // SearchScreen/HiFi ekran standartı). İlk karede load() init'te başladığından
        // "yüklü değil" durumu pratikte LOADING olarak yaşar.
        val browsePhase = when {
            loading -> "loading"
            error != null -> "error"
            result != null -> "content"
            else -> "loading"
        }
        Crossfade(
            targetState = browsePhase,
            animationSpec = tween(200),
            label = "browseContent",
        ) { phase ->
            when (phase) {
                "error" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error ?: "", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = viewModel::load) { Text(stringResource(R.string.action_retry)) }
                    }
                }
                "content" -> BrowseContent(
                    result = result!!,
                    downloadedIds = downloadedIds.toImmutableSet(),
                    tasks = tasks.toImmutableList(),
                    topPadding = headerSpacing,
                    backdrop = backdrop,
                    glassTint = glassTint,
                    onOpenAlbum = onOpenAlbum,
                    onOpenOptions = onOpenOptions,
                    viewModel = viewModel,
                )
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }

        // ---------- SABİT CAM ÜST BAR (overlay — içerik altından akar) ----------
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(horizontal = GlassTokens.PadScreenH, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircleButton(
                backdrop = backdrop,
                onClick = onBack,
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                tint = glassTint, // üst bar tintli (kullanıcı kararı 2026-10-06)
            )
            if (topBarTitle.isNotBlank()) {
                Spacer(Modifier.width(10.dp))
                GlassHeaderCapsule(
                    backdrop = backdrop,
                    title = topBarTitle,
                    modifier = Modifier.weight(1f, fill = false),
                    tint = glassTint,
                )
            }
        }
    }
}

@Composable
private fun BrowseContent(
    result: BrowseResult,
    downloadedIds: ImmutableSet<String>,
    tasks: ImmutableList<com.ysiken.music.domain.model.DownloadTask>,
    topPadding: androidx.compose.ui.unit.Dp,
    backdrop: com.kyant.backdrop.Backdrop?,
    glassTint: androidx.compose.ui.graphics.Color,
    onOpenAlbum: (String) -> Unit,
    onOpenOptions: (Song) -> Unit,
    viewModel: BrowseViewModel,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val header = remember(result) {
        when (result) {
            is BrowseResult.AlbumDetail -> Triple(result.album.title, result.album.artist, result.album.thumbnail)
            is BrowseResult.ArtistDetail -> Triple(result.artist.name, "Sanatçı", result.artist.thumbnail)
            is BrowseResult.PlaylistDetail -> Triple(result.playlist.title, "Çalma Listesi", result.playlist.thumbnail)
        }
    }
    val headerImageRequest = remember(header.third, context, isLowSpec) {
        if (header.third.isBlank()) null else {
            val px = if (isLowSpec) 256 else 420
            coil.request.ImageRequest.Builder(context)
                .data(com.ysiken.music.core.network.parser.highResThumbnail(header.third))
                .size(px, px)
                .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                .allowHardware(!isLowSpec)
                .crossfade(false)
                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                .build()
        }
    }

    val activeTasksMap = remember(tasks) {
        tasks.filter { it.status in activeStatuses }.associateBy { it.videoId }
    }
    val songs = remember(result) { viewModel.songs().distinctBy { it.videoId } }
    val albums = remember(result) {
        if (result is BrowseResult.ArtistDetail) result.albums.distinctBy { it.browseId }
        else emptyList()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = GlassTokens.BottomListPad),
    ) {
        item(key = "browse_header", contentType = "browse_header") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (headerImageRequest != null) {
                    AsyncImage(
                        model = headerImageRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(180.dp)
                            .clip(GlassTokens.ShapeCard),
                    )
                } else {
                    Box(
                        Modifier
                            .size(180.dp)
                            .clip(GlassTokens.ShapeCard)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Album, contentDescription = null, modifier = Modifier.size(64.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    header.first,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    header.second,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Görev F: cam "Takip Et / Takipte" hapı — YALNIZ sanatçı
                // sayfasında; albüm/çalma listesi sayfalarında GÖRÜNMEZ. Tint
                // kontrast kuralı: içerik rengi LocalGlassContentColor'dan.
                if (followableArtistId(result) != null && result is BrowseResult.ArtistDetail) {
                    val followed by viewModel.isFollowed.collectAsStateWithLifecycle()
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        GlassPill(
                            backdrop = backdrop,
                            tint = glassTint,
                            onClick = viewModel::toggleFollow,
                        ) {
                            Icon(
                                if (followed) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd,
                                contentDescription = null,
                                tint = LocalGlassContentColor.current,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (followed) "Takipte" else "Takip Et",
                                style = MaterialTheme.typography.labelLarge,
                                color = LocalGlassContentColor.current,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        ArtistOverflowMenu(
                            onStartRadio = { viewModel.startArtistRadio() },
                            onShuffleAll = { viewModel.shufflePlayAll() },
                            onShare = {
                                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    val shareUrl = if (result.artist.browseId.isNotBlank()) {
                                        "https://music.youtube.com/channel/${result.artist.browseId}"
                                    } else {
                                        result.artist.name
                                    }
                                    putExtra(android.content.Intent.EXTRA_TEXT, "${result.artist.name} - $shareUrl")
                                }
                                context.startActivity(android.content.Intent.createChooser(sendIntent, null))
                            },
                            onDislikeArtist = {
                                viewModel.dislikeArtist(result.artist.name)
                            },
                        )
                    }
                }
                if (result is BrowseResult.AlbumDetail || result is BrowseResult.PlaylistDetail) {
                    val isSaved by viewModel.isSaved.collectAsStateWithLifecycle()
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        GlassPill(
                            backdrop = backdrop,
                            tint = glassTint,
                            onClick = viewModel::saveToLibrary,
                        ) {
                            Icon(
                                if (isSaved) Icons.Filled.BookmarkAdded else Icons.Filled.BookmarkAdd,
                                contentDescription = null,
                                tint = LocalGlassContentColor.current,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isSaved) "Kitaplıkta" else "Kitaplığa Kaydet",
                                style = MaterialTheme.typography.labelLarge,
                                color = LocalGlassContentColor.current,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        val (albumArtistName, albumArtistBrowseId) = when (result) {
                            is BrowseResult.AlbumDetail -> result.album.artist to null
                            else -> "" to null
                        }
                        val shareTitle = when (result) {
                            is BrowseResult.AlbumDetail -> result.album.title
                            is BrowseResult.PlaylistDetail -> result.playlist.title
                            else -> ""
                        }
                        AlbumOverflowMenu(
                            artistName = albumArtistName,
                            artistBrowseId = albumArtistBrowseId,
                            onDownloadAll = { viewModel.downloadAllSongs() },
                            onAddToQueue = { viewModel.addAllToQueue() },
                            onPlayNext = { viewModel.playNextAll() },
                            onGoToArtist = {
                                if (albumArtistBrowseId != null) onOpenAlbum(albumArtistBrowseId)
                                else if (albumArtistName.isNotBlank()) onOpenAlbum("artist:$albumArtistName")
                            },
                            onShare = {
                                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_TEXT, shareTitle)
                                }
                                context.startActivity(android.content.Intent.createChooser(sendIntent, null))
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        if (songs.isEmpty()) {
            item(key = "browse_empty", contentType = "browse_empty") { EmptyState("İçerik bulunamadı") }
        }
        itemsIndexed(
            items = songs,
            key = { _, song -> song.videoId },
            contentType = { _, _ -> "browse_song_row" },
        ) { index, song ->
            val task = activeTasksMap[song.videoId]
            val onSongClick = remember(songs, index, viewModel) {
                { viewModel.playAll(songs, index) }
            }
            val onSongDownload = remember(song, viewModel) {
                {
                    viewModel.downloadRepository.enqueue(
                        com.ysiken.music.domain.model.DownloadRequest(song),
                    )
                }
            }
            val onSongOptions = remember(song, onOpenOptions) {
                { onOpenOptions(song) }
            }
            SongItem(
                song = song,
                isDownloaded = downloadedIds.contains(song.videoId),
                isDownloading = task != null,
                downloadProgress = task?.progress ?: 0,
                onClick = onSongClick,
                onDownload = onSongDownload,
                onOptions = onSongOptions,
            )
        }

        if (result is BrowseResult.ArtistDetail && albums.isNotEmpty()) {
            item(key = "browse_albums_header", contentType = "browse_albums_header") {
                Text(
                    "Albümler",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(16.dp),
                )
            }
            items(albums, key = { "album_${it.browseId}" }, contentType = { "browse_album_row" }) { album ->
                val onAlbumClick = remember(album.browseId, onOpenAlbum) {
                    { onOpenAlbum(album.browseId) }
                }
                val albumThumbRequest = remember(album.thumbnail, context, isLowSpec) {
                    val px = if (isLowSpec) 96 else 144
                    coil.request.ImageRequest.Builder(context)
                        .data(com.ysiken.music.core.network.parser.lowResThumbnail(album.thumbnail))
                        .size(px, px)
                        .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                        .allowHardware(!isLowSpec)
                        .crossfade(false)
                        .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                        .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                        .build()
                }
                // GlassRow dili: token thumb kırpma + 15sp başlık + soluk alt metin
                GlassRow(
                    title = album.title,
                    subtitle = album.year ?: album.artist,
                    onClick = onAlbumClick,
                    thumb = {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            com.ysiken.music.ui.cover.SongCover(
                                title = album.title,
                                artist = album.artist,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 8.dp,
                            )
                            AsyncImage(
                                model = albumThumbRequest,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = com.ysiken.music.ui.components.GlassColors.White50,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

private val activeStatuses = setOf(
    com.ysiken.music.domain.model.DownloadStatus.QUEUED,
    com.ysiken.music.domain.model.DownloadStatus.RUNNING,
)

@Composable
private fun AlbumOverflowMenu(
    artistName: String,
    artistBrowseId: String?,
    onDownloadAll: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onGoToArtist: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier
                .size(36.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Diğer Seçenekler",
                tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.95f),
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            containerColor = androidx.compose.ui.graphics.Color(0xFF0F0F10).copy(alpha = 0.96f),
        ) {
            DropdownMenuItem(
                text = { Text("Tümünü İndir", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onDownloadAll()
                },
            )
            DropdownMenuItem(
                text = { Text("Kuyruğa Ekle", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onAddToQueue()
                },
            )
            DropdownMenuItem(
                text = { Text("Sırada Çal", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onPlayNext()
                },
            )
            if (artistName.isNotBlank() || !artistBrowseId.isNullOrBlank()) {
                DropdownMenuItem(
                    text = { Text("Sanatçıya Git", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                    onClick = {
                        menuExpanded = false
                        onGoToArtist()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Albümü Paylaş", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onShare()
                },
            )
        }
    }
}

@Composable
private fun ArtistOverflowMenu(
    onStartRadio: () -> Unit,
    onShuffleAll: () -> Unit,
    onShare: () -> Unit,
    onDislikeArtist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier
                .size(36.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Diğer Seçenekler",
                tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.95f),
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            containerColor = androidx.compose.ui.graphics.Color(0xFF0F0F10).copy(alpha = 0.96f),
        ) {
            DropdownMenuItem(
                text = { Text("Sanatçı Radyosunu Başlat", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onStartRadio()
                },
            )
            DropdownMenuItem(
                text = { Text("Tümünü Karışık Çal", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onShuffleAll()
                },
            )
            DropdownMenuItem(
                text = { Text("Sanatçıyı Paylaş", style = MaterialTheme.typography.bodyLarge, color = androidx.compose.ui.graphics.Color.White) },
                onClick = {
                    menuExpanded = false
                    onShare()
                },
            )
            DropdownMenuItem(
                text = { Text("Bu Sanatçıyı Önerme", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error) },
                onClick = {
                    menuExpanded = false
                    onDislikeArtist()
                },
            )
        }
    }
}
