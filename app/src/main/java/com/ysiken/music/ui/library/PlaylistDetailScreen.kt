package com.ysiken.music.ui.library

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddToQueue
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import coil.compose.AsyncImage
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.ui.components.OptionsSheet
import com.ysiken.music.ui.components.keyedSongRows
import com.ysiken.music.ui.components.SongOption
import com.ysiken.music.ui.cover.rememberBrandLogoCoverPainter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ysiken.music.R
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.parser.lowResThumbnail
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.AppViewModel
import com.ysiken.music.ui.REMOVAL_UNDO_WINDOW_MS
import com.ysiken.music.ui.components.AddToPlaylistDialog
import com.ysiken.music.ui.components.EmptyState
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassDialogPanel
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassSurface
import com.ysiken.music.ui.components.GlassTextField
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.components.SongItem
import com.ysiken.music.ui.components.glassContentColor
import kotlinx.coroutines.delay
import java.io.File

/** Playlist detay (2026-10-03 redesign): Keşfet estetiği — SABİT cam üst bar
 *  (geri çemberi + liste adı kapsülü + çal/indir ikonları), içerik camın
 *  altından akar. "Tümünü İndir" yazılı hap yerine indirme İKONU (kullanıcı
 *  kararı); mini player ile çakışan FAB kaldırıldı.
 *  2026-10-06: üst bar TİNTLİ — glassTint tüm cam üst bar öğelerine geçilir
 *  (diğer üst bar ekranlarıyla tek dil; Unspecified = nötr cam).
 *  Görev R1 (2026-10-06): şarkı satırları SAĞA/SOLA swipe = playlistten çıkar
 *  (kuyruk swipe dili birebir — PlayerScreen.kt QueueSheetContent); altta 2 sn
 *  olay geçmeden kaybolan dinamik tintli "n şarkı çıkarıldı" kapsülü + METİNSİZ
 *  yuvarlak "geri al (↺ tümü) / sonuncuyu geri al (Restore)" tuşları. */
@Composable
fun PlaylistDetailScreen(
    onBack: () -> Unit,
    onOpenOptions: (Song) -> Unit,
    glassTint: Color = Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalCount.collectAsStateWithLifecycle()
    val activeTasksMap by viewModel.activeTasksMap.collectAsStateWithLifecycle()
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
    // Görev P — bu playlistin toplu indirmesi sürerken İndir tuşu çember-çarpıya döner.
    val isBatchDownloading by viewModel.isBatchDownloading.collectAsStateWithLifecycle()
    val stopNotice by viewModel.stopNotice.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(stopNotice) {
        stopNotice?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeStopNotice()
        }
    }
    // FAZ 3 — kapak geri bildirimi (stopNotice deseni: tek atımlık Toast).
    val coverNotice by viewModel.coverNotice.collectAsStateWithLifecycle()
    LaunchedEffect(coverNotice) {
        coverNotice?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeCoverNotice()
        }
    }
    // FAZ 3 — Photo Picker: dönen content:// URI'si GEÇİCİDİR → kalıcı kopya
    // ViewModel/CoverStorageHelper'da alınır (DB'ye yalnız dosya yolu yazılır).
    // API 30+ sistem foto seçicisi; minSdk 26'da belge seçiciye düşer — izin yok.
    var editingCoverUri by remember { mutableStateOf<Uri?>(null) }

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            // C-AJAN / B3 — seçilen URI doğrudan kaydedilmez; önce kırpma editörü açılır.
            if (uri != null) editingCoverUri = uri
        },
    )
    val launchCoverPicker: () -> Unit = {
        coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    // ═══ REV10 Görev C — toplu seçim (K8): State<Set<String>> + AYRI sayaç akışı.
    // Satırlar küme üyeliğini satır-başına derivedStateOf ile izole okur (aşağıda);
    // üst bar/şerit yalnız selectionCount'tan besler — toggle'da tüm liste
    // recompose OLMAZ (C raporu §5.1).
    val selectionState = viewModel.selection.collectAsStateWithLifecycle()
    val selectionCount by viewModel.selectionCount.collectAsStateWithLifecycle()
    val selecting = selectionCount > 0
    var isExiting by remember { mutableStateOf(false) }
    var optionsTarget by remember { mutableStateOf<SongEntity?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    val onHandleBack = {
        if (!isExiting) {
            isExiting = true
            onBack()
        }
    }
    // K5 — seçim modundayken geri tuşu ekranı terk etmez; seçimi kapatır.
    BackHandler(enabled = selecting) { viewModel.clearSelection() }
    BackHandler(enabled = !selecting && !isExiting) { onHandleBack() }
    // ═══ Görev R1 — AppViewModel erişimi (ACTIVITY-KAPSAMLI TEK örnek) ═══
    // MainActivity zaten `by viewModels()` ile bir AppViewModel tutuyor. Owner
    // olarak Activity verilince ViewModelProvider AYNI ViewModelStore'dan AYNI
    // örneği döndürür; owner verilmezse hiltViewModel bu nav destination için
    // İKİNCİ bir örnek yaratırdı (undo yığını ikiye bölünürdü — yanlış).
    // LocalContext bu projede her zaman MainActivity'dir; yine de
    // ContextWrapper zinciri güvenli çözülür.
    val activity = remember(context) {
        var ctx: Context = context
        while (ctx !is ComponentActivity && ctx is ContextWrapper) ctx = ctx.baseContext
        ctx as ComponentActivity
    }
    val appViewModel: AppViewModel = hiltViewModel<AppViewModel>(viewModelStoreOwner = activity)

    // ═══ Görev R1 — çıkarma penceresi (EKRAN-YERELİ state — lead kararı) ═══
    // AppViewModel yalnız gerçek çıkarma + disk kuralını işler (Unit döner);
    // "n şarkı çıkarıldı" sayacı ve 2 sn zamanlayıcı BURADA tutulur — paralel
    // ajanın AppViewModel pencere state'iyle sıfır çakışma:
    //  - kutu kapalıyken yeni çıkarım → sayaç 1'den başlar,
    //  - kutu açıkken yeni çıkarım   → sayaç artar (zamanlayıcı yenilenir),
    //  - "geri al"                   → pencere biter (sayaç 0 → kutu kapanır),
    //  - "sonuncuyu geri al"         → sayaç 1 azalır (0 → kutu kapanır).
    var removalCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(removalCount) {
        if (removalCount > 0) {
            delay(REMOVAL_UNDO_WINDOW_MS) // her yeni olay (çıkarım/geri-al) sayacı değiştirir → süre yenilenir
            removalCount = 0
            // REV9 F3 — pencere undo'suz kapandı: yığın temizliği. Kapanmış
            // pencerenin çıkarımları sonraki "Geri Al (tümü)"nde SÜRPRİZ olarak
            // geri gelmez. Ertelenmiş disk silmeleri bu noktada ÇALIŞMAYA
            // DEVAM eder (undo gelmedi → silme gerçekleşir — B4 sözleşmesi).
            appViewModel.discardPlaylistRemovalWindow(viewModel.playlistId)
        }
    }
    // REV9 F3 — ekran dispose (geri navigasyon vb.): açık pencere kapanır ve
    // yığın temizlenir; yoksa çıkarımlar sonraki pencereye sızardı.
    DisposableEffect(viewModel.playlistId) {
        onDispose {
            appViewModel.discardPlaylistRemovalWindow(viewModel.playlistId)
        }
    }

    /** Swipe onayından çağrılır: AppViewModel sözleşmesi
     *  removeSongFromPlaylist(playlistId, song) → DAO'dan çıkar + (başka
     *  playlistte yok ve indirilmişse) diskten silme kuralı; songs flow'u
     *  satırı listeden düşürür. Pencere sayacı burada artar. */
    fun removePlaylistSong(entity: SongEntity) {
        appViewModel.removeSongFromPlaylist(viewModel.playlistId, entity.toSong())
        removalCount += 1
    }

    // ═══ REV10 Görev C — toplu aksiyonlar (seçim şeridinden çağrılır) ═══

    var showBulkAddDialog by remember { mutableStateOf(false) }
    // "Listeye Ekle" diyalogunun liste kaynağı: activity-kapsamlı AppViewModel.
    val appPlaylists by appViewModel.playlists.collectAsStateWithLifecycle()

    /** Şerit [Çıkar]: seçili şarkılar TEK batchId ile çıkar (K3) → ↶ grubun
     *  tamamını geri koyar. Kapsül TEK olay sayar (removalCount += n). */
    fun bulkRemoveSelected() {
        val selectedIds = selectionState.value
        if (selectedIds.isEmpty()) return
        viewModel.clearSelection()
        viewModel.getSelectedSongs(selectedIds) { selectedSongs ->
            if (selectedSongs.isNotEmpty()) {
                appViewModel.bulkRemoveFromPlaylist(
                    viewModel.playlistId,
                    selectedSongs,
                )
                removalCount += selectedSongs.size
            }
        }
    }

    /** Şerit [İndir]: seçiliyi kuyruğa al (kuyrukta/aktif + indirilmiş koruması
     *  downloadSelected içinde aynen) + dürüst Toast. */
    fun bulkDownloadSelected() {
        val selectedIds = selectionState.value
        viewModel.clearSelection()
        viewModel.downloadSelected(selectedIds) { n ->
            Toast.makeText(
                context,
                if (n > 0) "$n şarkı indirmeye alındı" else "Seçili şarkılar zaten indirilmiş",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    val listState = rememberLazyListState()
    // ═══ FAZ 3 — KATLANMIŞ ÜST BAR durumu ═══
    // Liste tepesinde bar yalnız [← Geri] gösterir; kaydırma başlayınca küçük
    // başlık + kompakt aksiyonlar yumuşak fade/slide ile açılır. Eşik: başlık
    // tamamen tepenin dışına çıkınca VEYA ilk öğe içinde ~40dp kaydırılınca
    // (index sıçraması yerine offset tabanlı daha yumuşak geçiş).
    val collapseThresholdPx = with(density) { 40.dp.roundToPx() }
    val collapsed by remember(listState, collapseThresholdPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > collapseThresholdPx
        }
    }
    val barScrimAlpha by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "playlist_bar_scrim_alpha",
    )
    val hasMore = songs.size < totalCount
    LaunchedEffect(listState, hasMore) {
        if (!hasMore) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0 && lastVisible >= total - 8) {
                    viewModel.requestMore()
                }
            }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        val onPlayIndex = remember(viewModel, isExiting) {
            { idx: Int -> if (!isExiting) viewModel.playAll(idx) }
        }
        val onSongDownload = remember(viewModel) {
            { songEntity: SongEntity -> viewModel.downloadSong(songEntity) }
        }
        val onSongToggleSelect = remember(viewModel) {
            { videoId: String -> viewModel.toggleSelect(videoId) }
        }

        val playableIds = com.ysiken.music.ui.components.LocalPlayableOfflineIds.current
        val offlineReadyCount = remember(songs, downloadedIds, playableIds) {
            songs.count { downloadedIds.contains(it.videoId) || it.downloaded || playableIds.contains(it.videoId) }
        }
        // Satır anahtarları liste kopyasından türetilir; key lambda'sı ASLA dış
        // listeye indeksle erişmez (hızlı kaydırma + sayfalama/silme çökmesi).
        val keyedSongs = remember(songs) { keyedSongRows(songs) { it.videoId } }

        // ---------- İÇERİK (cam başlığın altından kesintisiz akar) ----------
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
        ) {
            // ═══ FAZ 3 — KATLANABİLİR BAŞLIK (listenin İLK öğesi) ═══
            // 140dp kapak kartı + büyük başlık + "N şarkı" + aksiyon satırı.
            // ⋮ menüsü kapağın hemen yanında: kapak/yeniden adlandır/karışık aksiyonlarını taşır.
            item(key = "playlist_header", contentType = "playlist_header") {
                PlaylistDetailHeader(
                    playlistName = playlist?.name ?: "Çalma Listesi",
                    totalCount = totalCount,
                    offlineReadyCount = offlineReadyCount,
                    customCoverPath = playlist?.customCoverPath,
                    coverSongs = songs.take(4).toImmutableList(),
                    isBatchDownloading = isBatchDownloading,
                    backdrop = backdrop,
                    glassTint = glassTint,
                    autoDownload = playlist?.autoDownload ?: false,
                    onPlay = { if (!isExiting) viewModel.playAll(0) },
                    onShuffle = { viewModel.shufflePlay() },
                    onDownloadAll = { viewModel.downloadAll() },
                    onStopDownload = { viewModel.stopBatchDownload() },
                    onAddAllToQueue = { viewModel.addAllToQueue() },
                    onToggleAutoDownload = { viewModel.toggleAutoDownload() },
                    onDeletePlaylist = { showDeleteConfirmDialog = true },
                    onPickCover = launchCoverPicker,
                    onRemoveCover = { viewModel.removeCustomCover() },
                    onRename = {
                        renameText = playlist?.name.orEmpty()
                        showRenameDialog = true
                    },
                )
            }
            if (songs.isEmpty()) {
                item(key = "empty_state", contentType = "empty_state") {
                    EmptyState("Listede şarkı yok")
                }
            } else {
                items(
                    items = keyedSongs,
                    key = { it.key },
                    contentType = { "playlist_song_row" },
                ) { row ->
                    val entity = row.item
                    val index = row.index
                    val currentTask = activeTasksMap[entity.videoId]
                    val isItemDownloaded = downloadedIds.contains(entity.videoId) || entity.downloaded
                    val isItemDownloading = currentTask != null
                    val itemProgress = currentTask?.progress ?: 0
                    // REV10 C (K8) — satır-başına seçim izolasyonu: türetilmiş Boolean
                    // YALNIZ bu satırın üyeliği değiştiğinde değişir; toggle'da diğer
                    // satırlar recompose olmaz (emsal: PlayerSheet.kt derivedStateOf).
                    val isSelected by remember(entity.videoId) {
                        derivedStateOf { selectionState.value.contains(entity.videoId) }
                    }
                    val song = remember(entity.videoId) { entity.toSong() }

                    val onRowClick = remember(index, onPlayIndex) { { onPlayIndex(index) } }
                    val onRowDownload = remember(entity, onSongDownload) { { onSongDownload(entity) } }
                    val onRowOptions = { optionsTarget = entity }
                    val onRowToggleSelect = remember(entity.videoId, onSongToggleSelect) { { onSongToggleSelect(entity.videoId) } }

                    SongItem(
                        song = song,
                        isDownloaded = isItemDownloaded,
                        isDownloading = isItemDownloading,
                        downloadProgress = itemProgress,
                        onClick = onRowClick,
                        onDownload = onRowDownload,
                        onOptions = onRowOptions,
                        selectionMode = selecting,
                        isSelected = isSelected,
                        onToggleSelect = onRowToggleSelect,
                    )
                }
            }
        }

        // ═══ FAZ 3 — KATLANMIŞ ÜST BAR ZEMİNİ ═══
        // Yarı saydam cam şerit: yalnız kaydırılmışken görünür (alpha animasyonlu),
        // üstten alta yumuşakça söner — liste tepesinde tamamen şeffaftır, mevcut
        // "çıplak cam" görünümü AYNEN korunur. Barın ARKASINDA, içeriğin ÖNÜNDE.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .height(with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset)
                .graphicsLayer { alpha = barScrimAlpha }
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.66f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        // ---------- SABİT CAM ÜST BAR (FAZ 3: katlanabilir) ----------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(top = 4.dp, bottom = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Satır yüksekliği SABİT: tepede yalnız [← Geri], kaydırınca
                    // kapsül + kompakt aksiyonlar — bar yüksekliği DEĞİŞMEZ,
                    // liste contentPadding'i (headerSpacing) katlanma anında oynamaz.
                    .height(PlaylistTopBarRowHeight)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // ═══ REV10 C — SEÇİM MODU üst barı (C raporu §3.2): Close-ikonlu
                // çember = İptal (seçimi temizler), kapsül = "n seçildi" sayacı.
                // Çal/Tümünü İndir ikonları gizlenir (satır dokunuşu artık toggle).
                if (selecting) {
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = viewModel::clearSelection,
                        icon = Icons.Filled.Close,
                        contentDescription = "Seçimi İptal",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(8.dp))
                    GlassHeaderCapsule(
                        backdrop = backdrop,
                        title = "$selectionCount",
                        modifier = Modifier.weight(1f),
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = viewModel::selectAll,
                        icon = Icons.Filled.SelectAll,
                        contentDescription = "Tümünü Seç",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { showBulkAddDialog = true },
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = "Listeye Ekle",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { bulkDownloadSelected() },
                        painter = painterResource(R.drawable.ic_brand_download),
                        contentDescription = "İndir",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { bulkRemoveSelected() },
                        icon = Icons.Filled.Delete,
                        contentDescription = "Çıkar",
                        iconTint = MaterialTheme.colorScheme.error,
                        tint = glassTint,
                    )
                } else {
                    // ═══ FAZ 3 — KATLANABİLİR CAM ÜST BAR ═══
                    // Tepede: yalnız [← Geri] (başlık + aksiyonlar liste
                    // başlığındadır). Kaydırılınca: sayaç/başlık kapsülü yerine
                    // KÜÇÜK başlık + kompakt [▶] [🔀] [⬇/durdur] [⋮] butonları
                    // yumuşak fade/slide ile açılır (AnimatedVisibility).
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = onHandleBack,
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Geri",
                        tint = glassTint,
                    )
                    AnimatedVisibility(
                        visible = collapsed,
                        modifier = Modifier.weight(1f),
                        enter = fadeIn(animationSpec = tween(200)) +
                            slideInHorizontally(
                                animationSpec = tween(240),
                                initialOffsetX = { width -> width / 3 },
                            ),
                        exit = fadeOut(animationSpec = tween(160)),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Küçük başlık kapsülü — kalan genişliği doldurur
                            // (GlassHeaderCapsule'ün kompakt tek-satır eşi).
                            Spacer(Modifier.width(10.dp))
                            CollapsedBarTitle(
                                title = playlist?.name ?: "Çalma Listesi",
                                backdrop = backdrop,
                                tint = glassTint,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            if (songs.isNotEmpty()) {
                                // ÇAL — mevcut akış (playAll(0))
                                GlassCircleButton(
                                    backdrop = backdrop,
                                    onClick = { if (!isExiting) viewModel.playAll(0) },
                                    icon = Icons.Filled.PlayArrow,
                                    contentDescription = "Çal",
                                    iconTint = MaterialTheme.colorScheme.primary,
                                    tint = glassTint,
                                )
                                Spacer(Modifier.width(6.dp))
                                // KARIŞIK ÇAL — FAZ 3: ViewModel.shufflePlay
                                // (PlayerConnection.shufflePlay: rastgele başlangıç
                                // + shuffle modu; LibraryViewModel ile aynı hat).
                                GlassCircleButton(
                                    backdrop = backdrop,
                                    onClick = { viewModel.shufflePlay() },
                                    icon = Icons.Filled.Shuffle,
                                    contentDescription = "Karışık Çal",
                                    tint = glassTint,
                                )
                                Spacer(Modifier.width(6.dp))
                                // Görev P — İndir tuşu FORM AYNEN KALIR; toplu
                                // indirme sürerken aynı boyutta durdurma tuşuna
                                // döner (mevcut sözleşme: indirilenler silinmez).
                                if (isBatchDownloading) {
                                    PlaylistStopButton(
                                        backdrop = backdrop,
                                        tint = glassTint,
                                        onClick = viewModel::stopBatchDownload,
                                    )
                                } else {
                                    GlassCircleButton(
                                        backdrop = backdrop,
                                        onClick = viewModel::downloadAll,
                                        painter = painterResource(R.drawable.ic_brand_download),
                                        contentDescription = "Tümünü İndir",
                                        tint = glassTint,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ═══ Görev R1 — "n şarkı çıkarıldı" bildirim kutusu ═══
        // Mini oynatıcının hemen üstünde SABİT kapsül; dinamik tint (glassTint)
        // YALNIZ burada — satırlar nötr (renk pornosu yok). Görünürlük =
        // pencere sayacı (>0); 2 sn olay geçmezse yukarıdaki zamanlayıcı
        // sayacı 0'a çeker ve kutu kaybolur. İKONLU yuvarlak tuşlar (METİN YOK):
        //   ↺ Undo    = bu pencerede çıkarılan TÜM şarkıları geri koy,
        //   ↶ Restore = yalnız SON çıkarılanı geri koy (saat kadranı: "son"
        //               çağrışımı; Redo tersine "ileri tekrar" okunur — seçilmedi).
        // İçerik rengi kural 33: LocalGlassContentColor (parlak tintte koyuya döner).
        AnimatedVisibility(
            visible = removalCount > 0,
            enter = expandVertically(expandFrom = Alignment.Bottom) +
                fadeIn(animationSpec = tween(200)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) +
                fadeOut(animationSpec = tween(200)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = RemovalNoticeBottomPad),
        ) {
            CompositionLocalProvider(
                LocalGlassContentColor provides glassContentColor(glassTint),
            ) {
                GlassSurface(
                    backdrop = backdrop,
                    shape = GlassTokens.ShapeCapsule,
                    tint = glassTint,
                    useBlur = false,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Row(
                        // REV9 L-11: 48dp dokunma kutuları (aşağıda) çemberleri
                        // 5er dp görünmez marjla sarar — kapsül dolgusu 6→1dp
                        // çekilerek KAPSÜL YÜKSEKLİĞİ ve görsel boşluklar korunur.
                        modifier = Modifier
                            .padding(start = 16.dp, end = 1.dp, top = 1.dp, bottom = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$removalCount şarkı çıkarıldı",
                            style = MaterialTheme.typography.titleSmall,
                            color = LocalGlassContentColor.current,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(5.dp))
                        // GERİ AL (tümü) — penceredeki yığın tamamı geri koyulur,
                        // pencere biter (kutu kapanır).
                        TouchExpandedCircleButton(
                            backdrop = backdrop,
                            onClick = {
                                appViewModel.undoLastPlaylistRemoval(viewModel.playlistId)
                                removalCount = 0
                            },
                            icon = Icons.AutoMirrored.Filled.Undo,
                            contentDescription =
                                "Geri Al — bu pencerede çıkarılanların tümünü geri koy",
                            tint = glassTint,
                        )
                        // SONUNCUYU GERİ AL — REV10 C (K3): artık SON OLAYIN
                        // batch'ini geri koyar (tekil swipe'ta tek giriş, toplu
                        // çıkarmada grubun TAMAMI); sayaç dönen adetle azalır,
                        // kutu AÇIK kalır (süre yenilenir); 0 → kapanır.
                        TouchExpandedCircleButton(
                            backdrop = backdrop,
                            onClick = {
                                val restored = appViewModel.undoSingleLastPlaylistRemoval(viewModel.playlistId)
                                removalCount = (removalCount - restored).coerceAtLeast(0)
                            },
                            icon = Icons.Filled.Restore,
                            contentDescription = "Son çıkarılanı geri al",
                            tint = glassTint,
                        )
                    }
                }
            }
        }
    }

    // ═══ REV10 C — ÇOKLU "Listeye Ekle" diyaloğu (K9 varyant; UI gövdesi ortak) ═══
    if (showBulkAddDialog) {
        AddToPlaylistDialog(
            playlists = appPlaylists.toImmutableList(),
            onDismiss = { showBulkAddDialog = false },
            onCreateAndAdd = {},
            onSelect = {},
            multiCount = selectionState.value.size,
            onCreateAndAddMulti = { name ->
                val selectedIds = selectionState.value
                showBulkAddDialog = false
                viewModel.clearSelection()
                viewModel.getSelectedSongs(selectedIds) { selectedSongs ->
                    if (selectedSongs.isNotEmpty()) {
                        appViewModel.bulkAddToNewPlaylist(name, selectedSongs)
                    }
                }
            },
            onSelectMulti = { target ->
                val selectedIds = selectionState.value
                showBulkAddDialog = false
                viewModel.clearSelection()
                viewModel.getSelectedSongs(selectedIds) { selectedSongs ->
                    if (selectedSongs.isNotEmpty()) {
                        appViewModel.bulkAddToExistingPlaylist(target, selectedSongs)
                    }
                }
            },
        )
    }

    optionsTarget?.let { target ->
        val song = target.toSong()
        val isJamGuest = appViewModel.jamController.state.value.role == com.ysiken.music.data.jam.JamController.Role.GUEST
        OptionsSheet(
            song = song,
            isDownloaded = downloadedIds.contains(target.videoId),
            isLiked = false,
            guestMode = isJamGuest,
            onRemoveFromPlaylist = {
                removePlaylistSong(target)
                optionsTarget = null
            },
            onDismiss = { optionsTarget = null },
            onAction = { option ->
                when (option) {
                    SongOption.AddToQueue -> {
                        appViewModel.addToQueue(song)
                        optionsTarget = null
                    }
                    SongOption.PlayNext -> {
                        appViewModel.playNext(song)
                        optionsTarget = null
                    }
                    SongOption.Download -> {
                        appViewModel.download(song)
                        optionsTarget = null
                    }
                    SongOption.DeleteDownload -> {
                        appViewModel.deleteDownload(song)
                        optionsTarget = null
                    }
                    SongOption.Share -> {
                        appViewModel.share(song)
                        optionsTarget = null
                    }
                    SongOption.Export -> {
                        appViewModel.export(song)
                        optionsTarget = null
                    }
                    SongOption.AddToPlaylist -> {
                        onOpenOptions(song)
                        optionsTarget = null
                    }
                    SongOption.GoToArtist -> {
                        onOpenOptions(song)
                        optionsTarget = null
                    }
                    SongOption.GoToAlbum -> {
                        onOpenOptions(song)
                        optionsTarget = null
                    }
                    SongOption.DislikeSong -> {
                        appViewModel.dislikeSong(song)
                        optionsTarget = null
                    }
                    SongOption.DislikeArtist -> {
                        appViewModel.dislikeArtist(song.artist)
                        optionsTarget = null
                    }
                    SongOption.JamSuggest -> {
                        appViewModel.jamController.requestPlay(song)
                        android.widget.Toast.makeText(context, "Şarkı ev sahibine önerildi", android.widget.Toast.LENGTH_SHORT).show()
                        optionsTarget = null
                    }
                    SongOption.JamAddToQueue -> {
                        appViewModel.jamController.addToHostQueue(song)
                        android.widget.Toast.makeText(context, "Şarkı Jam sırasına eklendi", android.widget.Toast.LENGTH_SHORT).show()
                        optionsTarget = null
                    }
                    else -> {
                        optionsTarget = null
                    }
                }
            },
            onToggleLike = {
                appViewModel.toggleLikeFromOptions(song)
            },
            onRadio = {
                appViewModel.startRadio(song)
            },
        )
    }

    if (showDeleteConfirmDialog) {
        GlassDialog(onDismiss = { showDeleteConfirmDialog = false }) { requestClose ->
            GlassDialogPanel(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 380.dp)
                    .fillMaxWidth(),
            ) {
                GlassDialogHeader(
                    title = "Listeyi Sil",
                    onClose = requestClose,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "\"${playlist?.name.orEmpty()}\" listesini silmek istediğine emin misin? Bu işlem geri alınamaz.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    androidx.compose.material3.TextButton(onClick = requestClose) {
                        Text("İptal", color = Color.White.copy(alpha = 0.75f))
                    }
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.material3.TextButton(
                        onClick = {
                            requestClose()
                            viewModel.deletePlaylist { onHandleBack() }
                        },
                    ) {
                        Text("Sil", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        GlassDialog(onDismiss = { showRenameDialog = false }) { requestClose ->
            GlassDialogPanel(
                glassTint = glassTint,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(),
            ) {
                GlassDialogHeader(
                    title = "Yeniden Adlandır",
                    onClose = requestClose,
                )
                Spacer(Modifier.height(14.dp))
                GlassTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    placeholder = "Yeni liste adı",
                    modifier = Modifier.fillMaxWidth(),
                    onDone = {
                        if (renameText.isNotBlank()) {
                            viewModel.renamePlaylist(renameText)
                            requestClose()
                        }
                    },
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(onClick = requestClose)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "İptal",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                        )
                    }
                    val enabled = renameText.isNotBlank()
                    val primaryColor = if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                        glassTint
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (enabled) primaryColor.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.05f))
                            .border(
                                1.dp,
                                if (enabled) primaryColor.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.12f),
                                RoundedCornerShape(14.dp),
                            )
                            .then(
                                if (enabled) {
                                    Modifier.clickable {
                                        viewModel.renamePlaylist(renameText)
                                        requestClose()
                                    }
                                } else Modifier,
                            )
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "Kaydet",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (enabled) Color.White else Color.White.copy(alpha = 0.35f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    if (isExiting) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )
    }

    // C-AJAN / B3 — kapak kırpma editörü: galeri seçimi sonrası tam ekran dialog
    // (pan + pinch-zoom + 90° döndür), ardından Kaydet/İptal.
    if (editingCoverUri != null) {
        Dialog(
            onDismissRequest = { editingCoverUri = null },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val selectedUri = editingCoverUri!!
            CoverCropEditor(
                uri = selectedUri,
                onSave = { transform ->
                    viewModel.setCustomCover(selectedUri, transform)
                    editingCoverUri = null
                },
                onCancel = { editingCoverUri = null },
            )
        }
    }
}

/** FAZ 3 — playlist detay büyük başlığı (listenin İLK öğesi): 140dp kapak
 *  kartı + yanında 3-nokta menüsü + büyük liste adı + "N şarkı" + aksiyon satırı.
 *  Kapak kartı özel kapak varsa onu, yoksa ilk 4 şarkının thumbnail mozaiğini gösterir.
 *  Kapağa dokunma pasiftir; kapak değiştirme ve yeniden adlandırma kapağın hemen
 *  sağındaki ⋮ menüsünden yapılır.
 *  Aksiyonlar: Oynat, Karışık Çal, Tümünü İndir (toplu indirmede Durdur). */
@Composable
private fun PlaylistDetailHeader(
    playlistName: String,
    totalCount: Int,
    offlineReadyCount: Int,
    customCoverPath: String?,
    coverSongs: ImmutableList<SongEntity>,
    isBatchDownloading: Boolean,
    backdrop: com.kyant.backdrop.Backdrop?,
    glassTint: Color,
    autoDownload: Boolean = false,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onDownloadAll: () -> Unit,
    onStopDownload: () -> Unit,
    onAddAllToQueue: () -> Unit = {},
    onToggleAutoDownload: () -> Unit = {},
    onDeletePlaylist: () -> Unit = {},
    onPickCover: () -> Unit,
    onRemoveCover: () -> Unit,
    onRename: () -> Unit,
) {
    val hasCustomCover = !customCoverPath.isNullOrBlank()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Ortalanmış ve büyütülmüş kapak kartı, 3-nokta menüsü resmin içinde sol köşede
        Box(
            modifier = Modifier.size(180.dp),
            contentAlignment = Alignment.Center,
        ) {
            PlaylistCoverCard(
                customCoverPath = customCoverPath,
                coverSongs = coverSongs,
                modifier = Modifier.fillMaxSize(),
            )
            PlaylistOverflowButton(
                backdrop = backdrop,
                tint = glassTint,
                hasCustomCover = hasCustomCover,
                songsAvailable = coverSongs.isNotEmpty() || totalCount > 0,
                autoDownload = autoDownload,
                onDownloadAll = onDownloadAll,
                onAddAllToQueue = onAddAllToQueue,
                onToggleAutoDownload = onToggleAutoDownload,
                onDeletePlaylist = onDeletePlaylist,
                onPickCover = onPickCover,
                onRemoveCover = onRemoveCover,
                onShuffle = onShuffle,
                onRename = onRename,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = playlistName,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp),
        )
        Spacer(Modifier.height(4.dp))
        val subtitleText = if (totalCount > 0 && offlineReadyCount > 0) {
            "$totalCount şarkı · $offlineReadyCount / $totalCount çevrimdışı"
        } else {
            "$totalCount şarkı"
        }
        Text(
            text = subtitleText,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.65f),
            maxLines = 1,
        )
        Spacer(Modifier.height(14.dp))
        // Aksiyon satırı — 3 ana buton: Oynat, Karışık Çal, Tümünü İndir (sabit, kaydırma kapalı)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = GlassTokens.PadScreenH),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (coverSongs.isNotEmpty() || totalCount > 0) {
                PlaylistActionCapsule(
                    label = "Oynat",
                    icon = Icons.Filled.PlayArrow,
                    onClick = onPlay,
                )
                PlaylistActionCapsule(
                    label = "Karışık Çal",
                    icon = Icons.Filled.Shuffle,
                    onClick = onShuffle,
                )
                if (isBatchDownloading) {
                    // Toplu indirme sürerken form aynı kalır, işlev DURDUR olur
                    // (üst bardaki PlaylistStopButton ile aynı sözleşme).
                    PlaylistActionCapsule(
                        label = "Durdur",
                        icon = Icons.Filled.Stop,
                        onClick = onStopDownload,
                    )
                } else {
                    PlaylistActionCapsule(
                        label = "Tümünü İndir",
                        painter = painterResource(R.drawable.ic_brand_download),
                        onClick = onDownloadAll,
                    )
                }
            }
        }
    }
}

/** FAZ 3 — 140x140 yuvarlak köşeli kapak kartı: özel kapak dosyası varsa
 *  onu (Coil [AsyncImage] — dosya yolu), yoksa ilk 4 şarkının 2x2 mozaiğini gösterir.
 *  Dokunma pasiftir; kapak değiştirme 3-nokta menüsünden yapılır. */
private val PlaylistCoverShape = RoundedCornerShape(24.dp)

@Composable
private fun PlaylistCoverCard(
    customCoverPath: String?,
    coverSongs: ImmutableList<SongEntity>,
    modifier: Modifier = Modifier,
) {
    val customFile = remember(customCoverPath) {
        customCoverPath?.takeIf { it.isNotBlank() }
    }
    Box(
        modifier = modifier
            .clip(PlaylistCoverShape)
            .background(Color(0xFF1E1E1E)),
        contentAlignment = Alignment.Center,
    ) {
        if (customFile != null) {
            val brandLogoPainter = rememberBrandLogoCoverPainter()
            AsyncImage(
                model = customFile,
                contentDescription = "Çalma listesi kapağı",
                contentScale = ContentScale.Crop,
                error = brandLogoPainter,
                fallback = brandLogoPainter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val coverModels = remember(coverSongs) { coverSongs.take(4).map { it.coverThumbModel() }.toImmutableList() }
            PlaylistCoverMosaic(models = coverModels, modifier = Modifier.fillMaxSize())
        }
    }
}

/** FAZ 3 — başlık aksiyon kapsülü ([▶ Oynat] [🔀 Karışık Çal] [⬇ Tümünü İndir]):
 *  LibraryScreen'in CompactGlassCapsuleButton dili (cam hap + kenarlık + 16dp
 *  ikon) — bu ekranda metinli aksiyon satırı için aynı tokenlarla çizilir. */
@Composable
private fun PlaylistActionCapsule(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    painter: Painter? = null,
) {
    Row(
        modifier = Modifier
            .clip(GlassTokens.ShapeCapsule)
            .background(Color.White.copy(alpha = GlassTokens.RowBgAlpha))
            .border(
                GlassTokens.BorderWidth,
                Color.White.copy(alpha = GlassTokens.BorderAlpha),
                GlassTokens.ShapeCapsule,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.95f),
                modifier = Modifier.size(16.dp),
            )
        } else if (painter != null) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** FAZ 3 — katlanmış üst bar başlık kapsülü: GlassHeaderCapsule'ün KOMPAKT
 *  tek-satır eşi (taşma koruması: maxLines=1 + ellipsis; kapsül yüksekliği
 *  [GlassTokens.CapsuleMinHeight]'ta sabit — bar sıçramaz). */
@Composable
private fun CollapsedBarTitle(
    title: String,
    backdrop: com.kyant.backdrop.Backdrop?,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier.clip(GlassTokens.ShapeCapsule),
        shape = GlassTokens.ShapeCapsule,
        tint = tint,
        useBlur = false,
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = GlassTokens.CapsuleMinHeight)
                .padding(horizontal = GlassTokens.PadCapsuleH, vertical = GlassTokens.PadCapsuleV),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = glassContentColor(tint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** FAZ 3 — playlist ⋮ menüsü (M3 DropdownMenu): "Yeniden Adlandır" /
 *  "Kapak Resmini Değiştir" / "Kapağı Kaldır" (özel kapak YOKSA gizlenir) /
 *  "Karışık Çal" (liste boşsa pasif). Kapak kartının hemen sağında yer alır. */
@Composable
private fun PlaylistOverflowButton(
    backdrop: com.kyant.backdrop.Backdrop?,
    tint: Color,
    hasCustomCover: Boolean,
    songsAvailable: Boolean,
    autoDownload: Boolean = false,
    onDownloadAll: () -> Unit = {},
    onAddAllToQueue: () -> Unit = {},
    onToggleAutoDownload: () -> Unit = {},
    onDeletePlaylist: () -> Unit = {},
    onPickCover: () -> Unit,
    onRemoveCover: () -> Unit,
    onShuffle: () -> Unit,
    onRename: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier
                .size(36.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "Diğer Seçenekler",
                tint = Color.White.copy(alpha = 0.95f),
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            // Sheet diline yakın koyu cam zemin (OptionsSheet 0.92 ailesi).
            containerColor = Color(0xFF0F0F10).copy(alpha = 0.96f),
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        "Tümünü İndir",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onDownloadAll()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        "Kuyruğa Ekle",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onAddAllToQueue()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        "Yeniden Adlandır",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        "Kapak Resmini Değiştir",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onPickCover()
                },
            )
            if (hasCustomCover) {
                DropdownMenuItem(
                    text = {
                        Text(
                            "Kapağı Kaldır",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onRemoveCover()
                    },
                )
            }
            DropdownMenuItem(
                text = {
                    Text(
                        "Karışık Çal",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (songsAvailable) Color.White else Color.White.copy(alpha = 0.40f),
                    )
                },
                enabled = songsAvailable,
                onClick = {
                    menuExpanded = false
                    onShuffle()
                },
            )
            DropdownMenuItem(
                text = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Otomatik İndir",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White,
                        )
                        Switch(
                            checked = autoDownload,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }
                },
                onClick = {
                    menuExpanded = false
                    onToggleAutoDownload()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        "Listeyi Sil",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onDeletePlaylist()
                },
            )
        }
    }
}

/** Üst bar satır yüksekliği SABİT tutulur: tepede (yalnız geri) ve katlanmış
 *  hâlde (kapsül + kompakt aksiyonlar) AYNI yükseklik → headerSpacing sabit,
 *  katlanma geçişinde liste içeriği zıplamaz. (4+44+4 = mevcut bar yüksekliği.) */
private val PlaylistTopBarRowHeight = 52.dp

/** Görev P — toplu indirme DURDURMA tuşu: İndir çemberiyle AYNI boyut ve
 *  pozisyonda (GlassTokens.CircleSize, aynı üst-bar sırası); merkezde çarpı,
 *  çevresinde dönen yay (1000ms/tur, lineer — Compose infiniteTransition).
 *  Aksan mevcut ikon dilinde (beyaz/cam) — renk süsü yok. Dokunuş: playlistin
 *  bekleyen + aktif indirme görevlerini keser; indirilenler korunur. */
@Composable
private fun PlaylistStopButton(
    backdrop: com.kyant.backdrop.Backdrop?,
    tint: Color,
    onClick: () -> Unit,
) {
    val spin = rememberInfiniteTransition(label = "playlist_stop_spin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
        ),
        label = "playlist_stop_spin_angle",
    )
    GlassSurface(
        backdrop = backdrop,
        shape = CircleShape,
        tint = tint,
        useBlur = false,
        modifier = Modifier
            .size(GlassTokens.CircleSize)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // REV10 P3-8 — çarpı yerine STOP ikonu: "İndirmeyi Durdur" anlamı
            // DownloadQueueChip'in STOPPING ikonuyla aynı dile bağlandı.
            Icon(
                Icons.Filled.Stop,
                contentDescription = "İndirmeyi Durdur",
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
            // Çember — çevrede dönen yay (çarpının etrafında).
            Canvas(
                Modifier
                    .fillMaxSize()
                    .padding(2.dp),
            ) {
                rotate(angle) {
                    drawArc(
                        color = Color.White.copy(alpha = 0.90f),
                        startAngle = -90f,
                        sweepAngle = 300f,
                        useCenter = false,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}

// =====================================================================================
// Görev R1 — swipe-ile-şarkı-çıkarma (2026-10-06)
// =====================================================================================

/** REV9 L-11 — 38dp görsel çemberin DOKUNMA alanı 48dp'ye genişletilir
 *  (Material minimum touch target). Görsel DEĞİŞMEZ: GlassCircleButton 38dp
 *  çizilmeye devam eder, 48dp kutunun içinde ortalanır; kutunun kendisi de
 *  tıklanabilirdir. Çift-tetik YOK: Compose pointer input'ta dokunuşu en içteki
 *  tüketici alır — çembere dokunmak iç butonu, 10dp'lik halkaya dokunmak dış
 *  kutuyu tetikler; ikisi de AYNI aksiyonu çalıştırır. */
@Composable
private fun TouchExpandedCircleButton(
    backdrop: com.kyant.backdrop.Backdrop?,
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        GlassCircleButton(
            backdrop = backdrop,
            onClick = onClick,
            icon = icon,
            contentDescription = contentDescription,
            size = 38.dp,
            tint = tint,
        )
    }
}

/** Bildirim kutusunun alt clearance'ı: navigationBarsPadding() ÜSTÜNDE
 *  MainActivity bottomBar yığını = padding(bottom 6) + alt bar (3+64+3) +
 *  mini oynatıcı (4+64+4) = 148dp; +4dp nefes → kutu mini barın hemen üstünde
 *  sabit durur. (Kütüphane alt-padding dili: liste GlassTokens.BottomListPad
 *  ile taşar, SABİT öğe bu net clearance'la durur.)
 *  REV10 C: İndirilenler seçim şeridi AYNI yığın üstünde durduğundan ORTAK
 *  token yapıldı (private→internal; kopya sabit kalmasın). */
internal val RemovalNoticeBottomPad = 152.dp

/** REV10 C — seçim şeridi metin-düğmesi: R1 kapsül dilinde metinsiz-çember
 *  yerine METİN satırı (C raporu §3.2: "[İndir] [Listeye Ekle] [Çıkar/Sil] +
 *  [Tümünü Seç]"). İçerik rengi LocalGlassContentColor'dan (parlak tintte koyu).
 *  PlaylistDetail + İndirilenler şeritleri ORTAK bileşeni kullanır (kopya yok). */
@Composable
internal fun SelectionStripAction(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        color = LocalGlassContentColor.current,
        maxLines = 1,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(GlassTokens.ShapeCapsule)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 13.dp),
    )
}
