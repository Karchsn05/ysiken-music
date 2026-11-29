// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.search
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.model.DownloadStatus
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import com.ysiken.music.ui.components.LiquidMultiChoiceRow
import com.ysiken.music.ui.components.EmptyState
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassSurface
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.components.SectionTitle
import com.ysiken.music.ui.components.SongItem

private val SortMenuShape = RoundedCornerShape(16.dp)

@Composable
private fun SortLinesIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(18.dp)) {
        val stroke = 2.dp.toPx()
        val cap = StrokeCap.Round
        val y0 = 3.dp.toPx()
        val y1 = 9.dp.toPx()
        val y2 = 15.dp.toPx()
        // Uzundan kısaya çizgiler
        drawLine(tint, start = Offset(2.dp.toPx(), y0), end = Offset(16.dp.toPx(), y0), strokeWidth = stroke, cap = cap)
        drawLine(tint, start = Offset(2.dp.toPx(), y1), end = Offset(11.dp.toPx(), y1), strokeWidth = stroke, cap = cap)
        drawLine(tint, start = Offset(2.dp.toPx(), y2), end = Offset(6.dp.toPx(), y2), strokeWidth = stroke, cap = cap)
    }
}

/** SABİT ÜST BAR (kullanıcı kuralı 2026-10-03): arama kapsülü + Hi-Fi çemberi
 *  ekranın tepesinde sabit cam; sonuçlar bu camın ALTINDAN akar.
 *  REV11 A: filtre çipleri TAMAMEN KALKTI (kullanıcı kararı: "Tamamen kalksın") —
 *  sonuçlar TEK çatı listede akar, videolar normal satır, LRCLIB eşleşmeleri
 *  listenin altında küçük bölüm başlığıyla (L-R11-1). */
@Composable
fun SearchScreen(
    onOpenOptions: (Song) -> Unit,
    // REV11 A: sanatçı/albüm özet bölümleri tek-çatı temizliğiyle kalktı; çağrı-yüzeyi
    // (MainActivity) bozulmasın diye parametre kalır — bu ekrandan beslenmez.
    onBrowse: (String) -> Unit,
    onOpenHiFi: () -> Unit,
    onNavigateHome: (() -> Unit)? = null,
    // glassTint bilinçli KULLANILMIYOR: arama yüzeyleri NÖTR cam (kullanıcı kararı —
    // dinamik tint bu ekranda asla yok); MainActivity named-arg uyumu için parametre kalır.
    glassTint: Color = Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val tasksState = viewModel.downloadRepository.tasks.collectAsStateWithLifecycle()
    val activeStatuses = remember { setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING) }
    val activeTasksByVideoId = remember(tasksState.value) {
        tasksState.value.asSequence()
            .filter { it.status in activeStatuses }
            .associateBy { it.videoId }
    }
    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
    // REV11 A: satır-altı dinlenme sayıları (videoId → YTM viewCount).
    val viewCountsState = viewModel.viewCounts.collectAsStateWithLifecycle()
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    val focusRequester = androidx.compose.runtime.remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current

    val context = LocalContext.current

    // ---------- SESLE ŞARKI BULMA kablolaması ----------
    // RECORD_AUDIO runtime izni istenir, onaylanınca cihaz mikrofonuyla
    // kayıt+parmak izi+Shazam tanıma akışı başlar. Doğrudan ortamı dinler,
    // ek izin/ekran paylaşımı ASLA istemez.
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.onMicPressed()
        } else {
            viewModel.onMicPermissionDenied()
        }
    }
    val headphoneCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onHeadphoneRecognitionPressed()
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == com.ysiken.music.ui.recognition.RecognitionCaptureActivity.ACTION_HEADPHONE_CAPTURE_READY) {
                    viewModel.onHeadphoneRecognitionPressed()
                }
            }
        }
        val filter = IntentFilter(com.ysiken.music.ui.recognition.RecognitionCaptureActivity.ACTION_HEADPHONE_CAPTURE_READY)
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Throwable) {}
        }
    }

    val onMicClick: () -> Unit = {
        keyboardController?.hide()
        focusManager.clearFocus()
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            micPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
        } else {
            viewModel.onMicPressed()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            focusManager.clearFocus()
        }
    }

    // REV14 Görev 3: Geri jesti önce sonuçları/sorguyu temizler, boşsa Keşfet'e döner
    BackHandler(enabled = true) {
        if (state.query.isNotEmpty() || state.result != null || state.filteredShelf != null) {
            if (state.query.isNotEmpty()) {
                viewModel.onQueryChange("")
            }
            viewModel.clearResults()
        } else {
            onNavigateHome?.invoke()
        }
    }

    // Cam üst barın ölçülen yüksekliği: sonuç listesi tam ekran akar,
    // ilk içerik bunun altına konumlanır (kaydırınca camın altından geçer).
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    // REV14/15 Bug 6: Hızlı çoklu tıklamaları filtreleyen 600ms throttled navigasyon
    val throttledBrowse = rememberThrottledCallback<String>(600L) { browseId ->
        onBrowse(browseId)
    }
    val throttledStartRadio = rememberThrottledCallback<Song>(600L) { song ->
        viewModel.startRadio(song)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        // ---------- İÇERİK KATMANI (camın altından akar) ----------
        Column(Modifier.fillMaxSize()) {
            if (state.result == null && state.filteredShelf == null && !state.loading && state.error == null) {
                if (state.suggestions.isNotEmpty()) {
                    val suggestions = remember(state.suggestions) { state.suggestions.distinct() }
                    // REV12 A: Anında arama önerileri (Suggestions API) listesi
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = headerSpacing, bottom = 240.dp),
                    ) {
                        items(
                            count = suggestions.size,
                            key = { suggestions[it] },
                            contentType = { "search_suggestion" },
                        ) { idx ->
                            val suggestion = suggestions[idx]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                        viewModel.selectSuggestion(suggestion)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.Search,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.5f),
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(16.dp))
                                Text(
                                    text = suggestion,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                } else {
                    val distinctHistory = remember(history) { history.distinctBy { it.query } }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = headerSpacing, bottom = 240.dp),
                    ) {
                        if (distinctHistory.isNotEmpty()) {
                            item(key = "search_history_header", contentType = "header") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 4.dp, end = 16.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SectionTitle("Son Aramalar")
                                    GlassPill(
                                        backdrop = backdrop,
                                        tint = glassTint,
                                        onClick = { viewModel.clearHistory() },
                                    ) {
                                        Text(
                                            "Tümünü Temizle",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = com.ysiken.music.ui.components.LocalGlassContentColor.current.copy(alpha = 0.85f),
                                        )
                                    }
                                }
                            }
                            items(
                                count = distinctHistory.size,
                                key = { distinctHistory[it].query },
                                contentType = { "search_history" },
                            ) { index ->
                                val entry = distinctHistory[index]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            focusManager.clearFocus()
                                            keyboardController?.hide()
                                            viewModel.onQueryChange(entry.query)
                                            viewModel.submit()
                                        }
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.Search,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.5f),
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(16.dp))
                                    Text(
                                        text = entry.query,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { viewModel.deleteHistory(entry.query) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Clear,
                                            contentDescription = "Sil",
                                            tint = Color.White.copy(alpha = 0.45f),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.loading) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = headerSpacing, bottom = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator() }
            }

            state.error?.let { error ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = headerSpacing)
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::submit) { Text(stringResource(R.string.action_retry)) }
                }
            }

            val result = state.result
            val filterContentAlpha by animateFloatAsState(
                targetValue = if (state.filterLoading) 0.45f else 1f,
                animationSpec = tween(220),
                label = "filter_content_alpha",
            )
            if (state.selectedFilter != null && state.filteredShelf != null) {
                val shelf = state.filteredShelf!!
                val currentFilter = state.selectedFilter!!
                var displayedFilter by remember { mutableStateOf(currentFilter) }
                LaunchedEffect(currentFilter, state.filterLoading) {
                    if (!state.filterLoading) {
                        displayedFilter = currentFilter
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = filterContentAlpha },
                ) {
                    Crossfade(
                        targetState = displayedFilter,
                        animationSpec = tween(220),
                        label = "search_filter_crossfade",
                    ) { filter ->
                        val listState = rememberLazyListState()
                        LaunchedEffect(state.sortOrder) {
                            listState.scrollToItem(0)
                        }
                        LaunchedEffect(listState.isScrollInProgress) {
                            if (listState.isScrollInProgress) {
                                focusManager.clearFocus()
                            }
                        }

                        when (filter) {
                            SearchFilter.SONGS, SearchFilter.VIDEOS -> {
                                val baseSongs = shelf.songs
                                val songs = remember(baseSongs, state.sortOrder) {
                                    val distinct = baseSongs.distinctBy { it.videoId }
                                    if (state.sortOrder == SearchSortOrder.POPULAR) {
                                        val counts = Snapshot.withoutReadObservation { viewCountsState.value }
                                        distinct.sortedByDescending { counts[it.videoId] ?: it.playCount }
                                    } else {
                                        distinct
                                    }
                                }
                                val visibleSongs = remember(songs, state.visibleCount) {
                                    songs.take(state.visibleCount.coerceAtLeast(0))
                                }
                                val hasMore = state.visibleCount < songs.size || shelf.continuation != null
                                val latestVisibleSongs by rememberUpdatedState(visibleSongs)
                                val latestLoading by rememberUpdatedState(state.loadingMore)
                                val latestHasMore by rememberUpdatedState(hasMore)
                                LaunchedEffect(listState) {
                                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                                        .distinctUntilChanged()
                                        .collect { lastVisible ->
                                            if (!latestLoading && latestHasMore &&
                                                lastVisible >= latestVisibleSongs.size - 5
                                            ) {
                                                viewModel.loadMore()
                                            }
                                        }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                                ) {
                                    if (!state.filterLoading && !state.loading && visibleSongs.isEmpty()) {
                                        item(key = "search_empty_songs", contentType = "empty") {
                                            EmptyState(
                                                text = if (filter == SearchFilter.VIDEOS) "Klip veya canlı kayıt bulunamadı" else "Şarkı bulunamadı",
                                                modifier = Modifier.padding(top = 40.dp),
                                            )
                                        }
                                    } else {
                                        items(
                                            count = visibleSongs.size,
                                            key = { visibleSongs[it].videoId },
                                            contentType = { "search_song_row" },
                                        ) { index ->
                                            val song = visibleSongs[index]
                                            val task = activeTasksByVideoId[song.videoId]
                                            val rawViewCount by remember(song.videoId) {
                                                derivedStateOf { viewCountsState.value[song.videoId] }
                                            }
                                            val formattedViewCount = remember(rawViewCount, song.playCount) {
                                                viewCountLine(rawViewCount, song.playCount)
                                            }
                                            val onRowVisible = remember(song.videoId, viewModel) {
                                                { viewModel.ensureViewCount(song.videoId) }
                                            }
                                            val onRowClick = remember(song, focusManager, throttledStartRadio) {
                                                {
                                                    focusManager.clearFocus()
                                                    throttledStartRadio(song)
                                                }
                                            }
                                            val onRowDownload = remember(song, focusManager, viewModel) {
                                                {
                                                    focusManager.clearFocus()
                                                    viewModel.downloadRepository.enqueue(com.ysiken.music.domain.model.DownloadRequest(song))
                                                }
                                            }
                                            val onRowOptions = remember(song, focusManager, onOpenOptions) {
                                                {
                                                    focusManager.clearFocus()
                                                    onOpenOptions(song)
                                                }
                                            }
                                            SearchResultRow(
                                                song = song,
                                                downloaded = downloadedIds.contains(song.videoId),
                                                isDownloading = task != null,
                                                downloadProgress = task?.progress ?: 0,
                                                viewCountText = formattedViewCount,
                                                onVisible = onRowVisible,
                                                onClick = onRowClick,
                                                onDownload = onRowDownload,
                                                onOptions = onRowOptions,
                                            )
                                        }
                                        if (state.loadingMore) {
                                            item(key = "search_songs_load_more", contentType = "load_more") {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(16.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(28.dp),
                                                        strokeWidth = 2.5.dp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            SearchFilter.ALBUMS -> {
                                val albums = remember(shelf.albums) { shelf.albums.distinctBy { it.browseId } }
                                val hasMore = shelf.continuation != null
                                val latestAlbums by rememberUpdatedState(albums)
                                val latestLoading by rememberUpdatedState(state.loadingMore)
                                val latestHasMore by rememberUpdatedState(hasMore)
                                LaunchedEffect(listState) {
                                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                                        .distinctUntilChanged()
                                        .collect { lastVisible ->
                                            if (!latestLoading && latestHasMore &&
                                                lastVisible >= latestAlbums.size - 4
                                            ) {
                                                viewModel.loadMore()
                                            }
                                        }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                                ) {
                                    if (!state.filterLoading && !state.loading && albums.isEmpty()) {
                                        item(key = "search_empty_albums", contentType = "empty") {
                                            EmptyState(
                                                text = "Albüm bulunamadı",
                                                modifier = Modifier.padding(top = 40.dp),
                                            )
                                        }
                                    } else {
                                        items(
                                            count = albums.size,
                                            key = { albums[it].browseId },
                                            contentType = { "search_album_row" },
                                        ) { index ->
                                            val album = albums[index]
                                            val onAlbumClick = remember(album.browseId, focusManager, throttledBrowse) {
                                                {
                                                    focusManager.clearFocus()
                                                    throttledBrowse(album.browseId)
                                                }
                                            }
                                            SearchAlbumRow(
                                                album = album,
                                                onClick = onAlbumClick,
                                            )
                                        }
                                        if (state.loadingMore) {
                                            item(key = "search_albums_load_more", contentType = "load_more") {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(16.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(28.dp),
                                                        strokeWidth = 2.5.dp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            SearchFilter.ARTISTS -> {
                                val artists = remember(shelf.artists) { shelf.artists.distinctBy { it.browseId } }
                                val hasMore = shelf.continuation != null
                                val latestArtists by rememberUpdatedState(artists)
                                val latestLoading by rememberUpdatedState(state.loadingMore)
                                val latestHasMore by rememberUpdatedState(hasMore)
                                LaunchedEffect(listState) {
                                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                                        .distinctUntilChanged()
                                        .collect { lastVisible ->
                                            if (!latestLoading && latestHasMore &&
                                                lastVisible >= latestArtists.size - 4
                                            ) {
                                                viewModel.loadMore()
                                            }
                                        }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                                ) {
                                    if (!state.filterLoading && !state.loading && artists.isEmpty()) {
                                        item(key = "search_empty_artists", contentType = "empty") {
                                            EmptyState(
                                                text = "Sanatçı bulunamadı",
                                                modifier = Modifier.padding(top = 40.dp),
                                            )
                                        }
                                    } else {
                                        items(
                                            count = artists.size,
                                            key = { artists[it].browseId },
                                            contentType = { "search_artist_row" },
                                        ) { index ->
                                            val artist = artists[index]
                                            val onArtistClick = remember(artist.browseId, focusManager, throttledBrowse) {
                                                {
                                                    focusManager.clearFocus()
                                                    throttledBrowse(artist.browseId)
                                                }
                                            }
                                            SearchArtistRow(
                                                artist = artist,
                                                onClick = onArtistClick,
                                            )
                                        }
                                        if (state.loadingMore) {
                                            item(key = "search_artists_load_more", contentType = "load_more") {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(16.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(28.dp),
                                                        strokeWidth = 2.5.dp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            SearchFilter.PLAYLISTS -> {
                                val playlists = remember(shelf.playlists) { shelf.playlists.distinctBy { it.playlistId } }
                                val hasMore = shelf.continuation != null
                                val latestPlaylists by rememberUpdatedState(playlists)
                                val latestLoading by rememberUpdatedState(state.loadingMore)
                                val latestHasMore by rememberUpdatedState(hasMore)
                                LaunchedEffect(listState) {
                                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                                        .distinctUntilChanged()
                                        .collect { lastVisible ->
                                            if (!latestLoading && latestHasMore &&
                                                lastVisible >= latestPlaylists.size - 4
                                            ) {
                                                viewModel.loadMore()
                                            }
                                        }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                                ) {
                                    if (!state.filterLoading && !state.loading && playlists.isEmpty()) {
                                        item(key = "search_empty_playlists", contentType = "empty") {
                                            EmptyState(
                                                text = "Çalma listesi bulunamadı",
                                                modifier = Modifier.padding(top = 40.dp),
                                            )
                                        }
                                    } else {
                                        items(
                                            count = playlists.size,
                                            key = { playlists[it].playlistId },
                                            contentType = { "search_playlist_row" },
                                        ) { index ->
                                            val playlist = playlists[index]
                                            val onPlaylistClick = remember(playlist.playlistId, focusManager, throttledBrowse) {
                                                {
                                                    focusManager.clearFocus()
                                                    val id = if (playlist.playlistId.startsWith("VL")) playlist.playlistId else "VL${playlist.playlistId}"
                                                    throttledBrowse(id)
                                                }
                                            }
                                            SearchPlaylistRow(
                                                playlist = playlist,
                                                onClick = onPlaylistClick,
                                            )
                                        }
                                        if (state.loadingMore) {
                                            item(key = "search_playlists_load_more", contentType = "load_more") {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(16.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(28.dp),
                                                        strokeWidth = 2.5.dp,
                                                        color = MaterialTheme.colorScheme.primary,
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
            } else if (state.filterLoading || (state.loading && state.selectedFilter != null)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = headerSpacing),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else if (result != null) {
                val shelves = result.shelves

                // REV12 A: Akıllı Sıralama ve Puanlama Motoru (SearchRanker)
                // ViewModel'de önceden hesaplanmış liste okunur (Composable içinde sıfır allocation & sort).
                val baseSongs: List<Song> = remember(state.precomputedSongs, shelves) {
                    if (state.precomputedSongs.isNotEmpty()) {
                        state.precomputedSongs.distinctBy { it.videoId }
                    } else {
                        shelves
                            .filter { it.title != SearchViewModel.LYRICS_SHELF_TITLE }
                            .flatMap { it.songs }
                            .distinctBy { it.videoId }
                    }
                }
                val songs: List<Song> = remember(baseSongs, state.sortOrder) {
                    if (state.sortOrder == SearchSortOrder.POPULAR) {
                        val counts = Snapshot.withoutReadObservation { viewCountsState.value }
                        baseSongs.sortedByDescending { counts[it.videoId] ?: it.playCount }
                    } else {
                        baseSongs
                    }
                }
                val lyricSongs: List<Song> = remember(state.precomputedLyricSongs, shelves) {
                    if (state.precomputedLyricSongs.isNotEmpty()) {
                        state.precomputedLyricSongs.distinctBy { it.videoId }
                    } else {
                        shelves
                            .filter { it.title == SearchViewModel.LYRICS_SHELF_TITLE }
                            .flatMap { it.songs }
                            .distinctBy { it.videoId }
                            .sortedWith(
                                compareByDescending<Song> { it.kind == "Şarkı" }
                                    .thenByDescending { it.playCount }
                            )
                    }
                }
                // İstemci-tarafı pencere: bir seferde 12 satır görünür; kaydırmada
                // pencere büyür, tükendiğinde YTM continuation çekilir.
                val visibleSongs = remember(songs, state.visibleCount) {
                    songs.take(state.visibleCount.coerceAtLeast(0))
                }
                val hasMore = state.visibleCount < songs.size || result.continuation != null

                val listState = rememberLazyListState()
                LaunchedEffect(state.sortOrder) {
                    listState.scrollToItem(0)
                }
                LaunchedEffect(listState.isScrollInProgress) {
                    if (listState.isScrollInProgress) {
                        focusManager.clearFocus()
                    }
                }

                val latestVisibleSongs by rememberUpdatedState(visibleSongs)
                val latestLoading by rememberUpdatedState(state.loadingMore)
                val latestHasMore by rememberUpdatedState(hasMore)
                // Satır öğelerinden ÖNCE tek sabit öğe "BULDUM" kartı olabilir
                // (sanatçı/albüm özet bölümleri REV11 A ile kalktı) → görünür son
                // öğe indeksi şarkı indeksine çevrilirken o kadar geri alınır.
                val headerCount = if (state.recognizedTrack != null) 1 else 0
                val latestHeaderCount by rememberUpdatedState(headerCount)
                LaunchedEffect(listState) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                        .distinctUntilChanged()
                        .collect { lastVisible ->
                            val lastSongIndex = lastVisible - latestHeaderCount
                            if (!latestLoading && latestHasMore &&
                                lastSongIndex >= latestVisibleSongs.size - 5
                            ) {
                                viewModel.loadMore()
                            }
                        }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                ) {
                    // "BULDUM" KARTI (sesle şarkı bulma): Shazam'ın tanıdığı
                    // parça + kendi aramamızdaki eşleşen şarkı; Çal / Kuyruğa
                    // Ekle / kapat. Tanıma akışı ilk öğe olarak buraya basılır.
                    state.recognizedTrack?.let { track ->
                        item(key = "recognized_card", contentType = "recognized_card") {
                            RecognizedTrackCard(
                                track = track,
                                song = state.recognizedSong,
                                backdrop = backdrop,
                                onPlay = viewModel::playRecognizedTrack,
                                onQueue = viewModel::queueRecognizedTrack,
                                onDismiss = viewModel::dismissRecognizedTrack,
                            )
                        }
                    }

                    // REV11 A — TEK ÇATI LİSTE: tüm YTM satırları (videolar dahil,
                    // ayrı filtre yok). Tembel istek: satır bileşime girince sayı
                    // istenir; pencere 10-15 ile ağ maliyeti REV2 sınırında kalır.
                    items(
                        count = visibleSongs.size,
                        key = { visibleSongs[it].videoId },
                        contentType = { "search_song_row" },
                    ) { index ->
                        val song = visibleSongs[index]
                        val task = activeTasksByVideoId[song.videoId]
                        val rawViewCount by remember(song.videoId) {
                            derivedStateOf { viewCountsState.value[song.videoId] }
                        }
                        val formattedViewCount = remember(rawViewCount, song.playCount) {
                            viewCountLine(rawViewCount, song.playCount)
                        }
                        val onRowVisible = remember(song.videoId, viewModel) {
                            { viewModel.ensureViewCount(song.videoId) }
                        }
                        val onRowClick = remember(song, focusManager, throttledStartRadio) {
                            {
                                focusManager.clearFocus()
                                // Görev H: arama listesi kuyruğa girmez — tek şarkı + radyosu.
                                throttledStartRadio(song)
                            }
                        }
                        val onRowDownload = remember(song, focusManager, viewModel) {
                            {
                                focusManager.clearFocus()
                                viewModel.downloadRepository.enqueue(com.ysiken.music.domain.model.DownloadRequest(song))
                            }
                        }
                        val onRowOptions = remember(song, focusManager, onOpenOptions) {
                            {
                                focusManager.clearFocus()
                                onOpenOptions(song)
                            }
                        }
                        SearchResultRow(
                            song = song,
                            downloaded = downloadedIds.contains(song.videoId),
                            isDownloading = task != null,
                            downloadProgress = task?.progress ?: 0,
                            viewCountText = formattedViewCount,
                            onVisible = onRowVisible,
                            onClick = onRowClick,
                            onDownload = onRowDownload,
                            onOptions = onRowOptions,
                        )
                    }

                    if (state.loadingMore) {
                        item(key = "main_search_load_more", contentType = "load_more") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    // L-R11-1: LRCLIB eşleşmeleri ÇİP DEĞİL — ana listenin ALTINDA
                    // küçük soluk bölüm başlığı + aynı satır dili. (Ana listeyle
                    // videoId çakışmasına karşı anahtar "lyrics_" önekli —
                    // continuation tekrarlarında key çakışması imkânsız kalır.)
                    if (lyricSongs.isNotEmpty()) {
                        item(key = "lyrics_section_header", contentType = "section_header") {
                            Text(
                                text = SearchViewModel.LYRICS_SHELF_TITLE,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                                modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 2.dp),
                            )
                        }
                        items(
                            count = lyricSongs.size,
                            key = { "lyrics_" + lyricSongs[it].videoId },
                            contentType = { "search_song_row" },
                        ) { index ->
                            val song = lyricSongs[index]
                            val task = activeTasksByVideoId[song.videoId]
                            val rawViewCount by remember(song.videoId) {
                            derivedStateOf { viewCountsState.value[song.videoId] }
                        }
                            val formattedViewCount = remember(rawViewCount, song.playCount) {
                                viewCountLine(rawViewCount, song.playCount)
                            }
                            val onRowVisible = remember(song.videoId, viewModel) {
                                { viewModel.ensureViewCount(song.videoId) }
                            }
                            val onRowClick = remember(song, focusManager, viewModel) {
                                {
                                    focusManager.clearFocus()
                                    viewModel.startRadio(song)
                                }
                            }
                            val onRowDownload = remember(song, focusManager, viewModel) {
                                {
                                    focusManager.clearFocus()
                                    viewModel.downloadRepository.enqueue(com.ysiken.music.domain.model.DownloadRequest(song))
                                }
                            }
                            val onRowOptions = remember(song, focusManager, onOpenOptions) {
                                {
                                    focusManager.clearFocus()
                                    onOpenOptions(song)
                                }
                            }
                            SearchResultRow(
                                song = song,
                                downloaded = downloadedIds.contains(song.videoId),
                                isDownloading = task != null,
                                downloadProgress = task?.progress ?: 0,
                                viewCountText = formattedViewCount,
                                onVisible = onRowVisible,
                                onClick = onRowClick,
                                onDownload = onRowDownload,
                                onOptions = onRowOptions,
                            )
                        }
                    }

                    if (songs.isEmpty() && lyricSongs.isEmpty()) {
                        item(key = "main_search_empty", contentType = "empty") { EmptyState("Sonuç bulunamadı") }
                    }
                }
            } else if (state.result == null && state.filteredShelf == null) {
                Spacer(Modifier.weight(1f))
            }
        }

        // ---------- SABİT CAM ÜST BAR (overlay) ----------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(top = 8.dp, bottom = 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 12.dp)
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = 0.72f,
                            stiffness = 380f,
                        ),
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val showBack = state.query.isEmpty() && (state.result != null || state.filteredShelf != null)
                AnimatedVisibility(
                    visible = showBack,
                    enter = slideInHorizontally(
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                    ) { -it } + expandHorizontally(
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                    ) + fadeIn(animationSpec = tween(220)),
                    exit = slideOutHorizontally(
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                    ) { -it } + shrinkHorizontally(
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                    ) + fadeOut(animationSpec = tween(180)),
                ) {
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { viewModel.clearResults() },
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Geri",
                        tint = glassTint,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }

                GlassSurface(
                    backdrop = backdrop,
                    shape = GlassTokens.ShapeCapsule,
                    useBlur = false,
                    tint = glassTint, // kullanıcı kararı 2026-10-06: üst bar TİNTLİ
                    modifier = Modifier.weight(1f),
                ) {
                    // İnce arama çubuğu: OutlinedTextField yerine BasicTextField
                    // (kalın M3 alanı — kullanıcı kararı 2026-10-03).
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = GlassTokens.PadCapsuleH, vertical = GlassTokens.PadCapsuleV),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            keyboardController?.hide()
                            focusManager.clearFocus()
                            viewModel.submit()
                        }, modifier = Modifier.size(22.dp)) {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = "Ara",
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f)) {
                            if (state.query.isEmpty()) {
                                Text(
                                    "Müzik veya sanatçı ara…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.45f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            androidx.compose.foundation.text.BasicTextField(
                                value = state.query,
                                onValueChange = viewModel::onQueryChange,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    viewModel.submit()
                                }),
                            )
                        }
                        AnimatedVisibility(
                            visible = state.query.isNotEmpty(),
                            enter = fadeIn(tween(180)) + expandHorizontally(animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f)),
                            exit = fadeOut(tween(150)) + shrinkHorizontally(animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f)),
                        ) {
                            IconButton(onClick = { viewModel.onQueryChange("") }, modifier = Modifier.size(22.dp)) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Temizle",
                                    tint = Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // App logosu çemberi: sesle şarkı bulma (DEVİR 14 Görev 3.5 — mikrofon yerine ic_logo)
                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onMicClick,
                    painter = painterResource(R.drawable.ic_logo),
                    contentDescription = "Sesle şarkı bul",
                    iconTint = Color.Unspecified,
                    tint = glassTint,
                    modifier = Modifier.padding(start = 8.dp),
                )

                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onOpenHiFi,
                    icon = Icons.Filled.GraphicEq,
                    contentDescription = "HD Ses (FLAC)",
                    iconTint = MaterialTheme.colorScheme.primary, // tema aksanı (dinamik tint değil)
                    tint = glassTint,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }

            // REV14 Görev 3: Filtrelerin Gizlenmesi (arama boşken gizli)
            // + Akıcı seçim animasyonu (LiquidMultiChoiceRow)
            val showFilters = state.query.isNotEmpty() || state.result != null || state.filteredShelf != null
            AnimatedVisibility(
                visible = showFilters,
                enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, start = 16.dp, end = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiquidMultiChoiceRow(
                        items = SearchFilter.entries,
                        selectedItem = state.selectedFilter,
                        onItemSelected = viewModel::selectFilter,
                        itemLabel = { it.title },
                        equalWidth = false,
                        allowReselect = true,
                        backdrop = backdrop,
                        tint = glassTint,
                        indicatorColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    var sortMenuExpanded by remember { mutableStateOf(false) }
                    val sortButtonTint = glassTint
                    val sortContentColor = com.ysiken.music.ui.components.glassContentColor(sortButtonTint)
                    Box {
                        GlassSurface(
                            backdrop = backdrop,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable { sortMenuExpanded = true },
                            shape = CircleShape,
                            tint = sortButtonTint,
                            useBlur = false,
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                SortLinesIcon(
                                    tint = sortContentColor,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                            containerColor = Color(0xFF141418).copy(alpha = 0.95f),
                            shape = SortMenuShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        ) {
                            SearchSortOrder.entries.forEach { order ->
                                val isSelected = state.sortOrder == order
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = order.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        viewModel.selectSortOrder(order)
                                    },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // SESLE ŞARKI BULMA uyarı kartı: izin reddi / tanınamadı / ağ hatası —
            // sabit camın altında, açılış-kapanış animasyonlu.
            AnimatedVisibility(
                visible = state.recognitionError != null,
                enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            ) {
                GlassSurface(
                    backdrop = backdrop,
                    shape = GlassTokens.ShapeCard,
                    useBlur = false,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.canRetryWithHeadphone) {
                            Icon(
                                painter = painterResource(R.drawable.ic_headphone),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(
                                Icons.Filled.MicOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            state.recognitionError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 4.dp),
                        )
                        if (state.canRetryWithHeadphone) {
                            GlassPill(
                                backdrop = backdrop,
                                selected = true,
                                onClick = {
                                    val intent = Intent(context, com.ysiken.music.ui.recognition.RecognitionCaptureActivity::class.java).apply {
                                        putExtra(
                                            com.ysiken.music.ui.recognition.RecognitionCaptureActivity.EXTRA_SOURCE,
                                            com.ysiken.music.ui.recognition.RecognitionCaptureActivity.SOURCE_SEARCH,
                                        )
                                    }
                                    headphoneCaptureLauncher.launch(intent)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.padding(end = 4.dp),
                            ) {
                                Text(
                                    "Dene",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                )
                            }
                        }
                        IconButton(
                            onClick = viewModel::dismissRecognitionError,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Kapat",
                                tint = Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }

        // ---------- YÜZEN MİKROFON KATMANI (sesle şarkı bulma) ----------
        // Kayıt+tanıma sürerken ekranı saran karartma: ortada nefes alan
        // (1.2 sn döngüde scale 1.0→1.12) nötr cam mikrofon çemberi; herhangi
        // bir dokunuş iptal eder. Giriş/çıkış animasyonlu (kullanıcı kuralı).
        AnimatedVisibility(
            visible = state.recognizing,
            enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.9f, animationSpec = tween(220)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.94f, animationSpec = tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            val pulse = rememberInfiniteTransition(label = "voice_pulse")
            val pulseScale by pulse.animateFloat(
                initialValue = 1f,
                targetValue = 1.12f,
                animationSpec = infiniteRepeatable(
                    animation = tween(600, easing = EaseInOutSine),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "voice_pulse_scale",
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { viewModel.cancelVoiceSearch() },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    GlassSurface(
                        backdrop = backdrop,
                        shape = CircleShape,
                        useBlur = false,
                        modifier = Modifier
                            .size(124.dp)
                            .graphicsLayer {
                                scaleX = pulseScale
                                scaleY = pulseScale
                            },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Filled.Mic,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(44.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "Dinliyorum…",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Çalan şarkıyı dinliyorum — müzik ne kadar netse tanıma o kadar iyi",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "İptal için ekrana dokun",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.45f),
                    )
                }
            }
        }
    }
}

/**
 * "BULDUM" kartı — sesle şarkı bulmanın sonucu: tanınan parça (Shazam) +
 * kendi aramamızda eşleşen şarkı. Şarkı bulunursa Çal/Kuyruğa Ekle aktif;
 * bulunamazsa kart yalnız bilgi gösterir (arama sonuçları zaten altta akar).
 */
@Composable
private fun RecognizedTrackCard(
    track: com.ysiken.music.data.recognition.RecognizedTrack,
    song: Song?,
    backdrop: com.kyant.backdrop.Backdrop?,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val artworkRequest = remember(track.artworkUrl, context, isLowSpec) {
        track.artworkUrl?.let { url ->
            val px = if (isLowSpec) 112 else 168
            coil.request.ImageRequest.Builder(context)
                .data(com.ysiken.music.core.network.parser.lowResThumbnail(url))
                .size(px, px)
                .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                .allowHardware(!isLowSpec)
                .crossfade(false)
                .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                .build()
        }
    }
    GlassSurface(
        backdrop = backdrop,
        shape = GlassTokens.ShapeCard,
        useBlur = false,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                com.ysiken.music.ui.cover.SongCover(
                    title = track.title,
                    artist = track.artist,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 10.dp,
                )
                if (artworkRequest != null) {
                    coil.compose.AsyncImage(
                        model = artworkRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "BULDUM",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    track.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = com.ysiken.music.ui.components.GlassColors.White70,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPillButton(
                        backdrop = backdrop,
                        label = "Çal",
                        icon = Icons.Filled.PlayArrow,
                        enabled = song != null,
                        primary = true,
                        onClick = onPlay,
                    )
                    GlassPillButton(
                        backdrop = backdrop,
                        label = "Kuyruğa Ekle",
                        icon = Icons.Filled.Queue,
                        enabled = song != null,
                        primary = false,
                        onClick = onQueue,
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Kapat",
                    tint = com.ysiken.music.ui.components.GlassColors.White60,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** Cam hap buton (Buldum kartının Çal / Kuyruğa Ekle aksiyonları) — GlassPill dili
 *  (eski el yapımı r12 kutu → ShapeChip 18dp token; primary aksanı GlassPill'in
 *  seçili dilini kullanır: primary@0.45 tint + primary@0.6 kenarlık). */
@Composable
private fun GlassPillButton(
    backdrop: com.kyant.backdrop.Backdrop?,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
) {
    GlassPill(
        backdrop = backdrop,
        selected = primary,
        onClick = if (enabled) onClick else null,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) {
                if (primary) MaterialTheme.colorScheme.primary else com.ysiken.music.ui.components.GlassColors.White85
            } else {
                com.ysiken.music.ui.components.GlassColors.White30
            },
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) {
                if (primary) MaterialTheme.colorScheme.primary else com.ysiken.music.ui.components.GlassColors.White85
            } else {
                com.ysiken.music.ui.components.GlassColors.White30
            },
        )
    }
}

private val activeStatuses = setOf(
    com.ysiken.music.domain.model.DownloadStatus.QUEUED,
    com.ysiken.music.domain.model.DownloadStatus.RUNNING,
)

/** REV11 A: satır-altı dinlenme metni — gerçek YTM viewCount varsa O; yoksa arama
 *  yanıtından parse edilen yaklaşık playCount; ikisi de yoksa null (satır çizilmez).
 *  Biçim oynatıcı satırıyla AYNI: formatPlayCount (Türkçe Mr/Mn/B) + " kez dinlendi". */
private fun viewCountLine(realCount: Long?, parsedCount: Long): String? {
    val count = realCount?.takeIf { it > 0 } ?: parsedCount.takeIf { it > 0 } ?: return null
    return "${com.ysiken.music.core.network.parser.formatPlayCount(count)} kez dinlendi"
}

/** REV11 A: arama sonucu satırı — ana liste ve "Sözlerinden Bulunanlar" bölümü
 *  AYNI satır bileşimini kullanır (tek çatı dili). Satır bileşime girdiğinde
 *  onVisible tetiklenir → ViewModel yalnız GÖRÜNEN satır için viewCount bakar. */
@Composable
private fun SearchResultRow(
    song: Song,
    downloaded: Boolean,
    isDownloading: Boolean,
    downloadProgress: Int,
    viewCountText: String?,
    onVisible: () -> Unit,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // FAZ 2: Fling sırasında ensureViewCount durdurulur, scroll durduğunda debounce ile arkaplana aktarılır
    LaunchedEffect(song.videoId) {
        kotlinx.coroutines.delay(200)
        onVisible()
    }
    SongItem(
        song = song,
        isDownloaded = downloaded,
        isDownloading = isDownloading,
        downloadProgress = downloadProgress,
        viewCountText = viewCountText,
        onClick = onClick,
        onDownload = onDownload,
        onOptions = onOptions,
        modifier = modifier,
    )
}

@Composable
private fun SearchAlbumRow(
    album: com.ysiken.music.domain.model.Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val imageRequest = remember(album.thumbnail, context, isLowSpec) {
        val px = if (isLowSpec) 104 else 156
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
    val sub = remember(album.artist, album.year) {
        buildString {
            append("Albüm")
            if (album.artist.isNotBlank()) append(" • ").append(album.artist)
            if (!album.year.isNullOrBlank()) append(" • ").append(album.year)
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            com.ysiken.music.ui.cover.SongCover(
                title = album.title,
                artist = album.artist,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 8.dp,
            )
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = album.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = com.ysiken.music.ui.components.GlassColors.White65,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SearchArtistRow(
    artist: com.ysiken.music.domain.model.Artist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val imageRequest = remember(artist.thumbnail, context, isLowSpec) {
        val px = if (isLowSpec) 104 else 156
        coil.request.ImageRequest.Builder(context)
            .data(com.ysiken.music.core.network.parser.lowResThumbnail(artist.thumbnail))
            .size(px, px)
            .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
            .allowHardware(!isLowSpec)
            .crossfade(false)
            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
            .build()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = imageRequest,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(com.ysiken.music.ui.components.GlassColors.White08),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Sanatçı",
                style = MaterialTheme.typography.bodySmall,
                color = com.ysiken.music.ui.components.GlassColors.White65,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SearchPlaylistRow(
    playlist: com.ysiken.music.domain.model.PlaylistSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val imageRequest = remember(playlist.thumbnail, context, isLowSpec) {
        val px = if (isLowSpec) 104 else 156
        coil.request.ImageRequest.Builder(context)
            .data(com.ysiken.music.core.network.parser.lowResThumbnail(playlist.thumbnail))
            .size(px, px)
            .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
            .allowHardware(!isLowSpec)
            .crossfade(false)
            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
            .build()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            com.ysiken.music.ui.cover.SongCover(
                title = playlist.title,
                artist = "",
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 8.dp,
            )
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = playlist.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Çalma Listesi",
                style = MaterialTheme.typography.bodySmall,
                color = com.ysiken.music.ui.components.GlassColors.White65,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun <T> rememberThrottledCallback(delayMs: Long = 600L, onClick: (T) -> Unit): (T) -> Unit {
    var lastClickTime by remember { mutableLongStateOf(0L) }
    return remember(onClick, delayMs) {
        { param: T ->
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastClickTime >= delayMs) {
                lastClickTime = now
                onClick(param)
            }
        }
    }
}
