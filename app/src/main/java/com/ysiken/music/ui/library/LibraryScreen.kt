package com.ysiken.music.ui.library

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.painterResource
import coil.compose.AsyncImage
import com.ysiken.music.R
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.emptyImmutableList
import com.ysiken.music.core.common.formatBytes
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.core.common.toSongEntity
import com.ysiken.music.core.database.FollowedArtistEntity
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.AppViewModel
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Restore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.ui.graphics.graphicsLayer
import com.ysiken.music.ui.components.AddToPlaylistDialog
import com.ysiken.music.ui.components.EmptyState
import com.ysiken.music.ui.components.SongItem
import com.ysiken.music.ui.components.keyedSongRows
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassConfirmDialog
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassDialogPanel
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassSurface
import com.ysiken.music.ui.components.GlassTextField
import com.ysiken.music.ui.components.GlassColors
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.cover.rememberBrandLogoCoverPainter
import com.ysiken.music.ui.components.MiniSwitch
import com.ysiken.music.ui.components.glassContentColor
import java.io.File

/** Kitaplık (2026-10-06 sadeleşme): BAŞLIK KAPSÜLÜ + AYARLAR ÇEMBERİ SİLİNDİ —
 *  üstte yalnız arama çubuğu kaldı (sabit cam), içerik boşalan alana kayar.
 *  Ayarlar erişimi Keşfet araç şeridine taşındı (HomeScreen ToolCard).
 *  Liste DÜZ DİL: cam kutucuklar, renkli ikon kutuları ve GlassCard çerçeveleri
 *  kaldırıldı — nötr tek ton ikon + isim + sağda öğe sayısı / 3-nokta; satırlar
 *  ayraçsız, yalnız boşlukla ayrılır (GlassRow dili); renk yalnız aksanda.
 *  Özel listelerde (İndirilenler/Geçmiş/Beğenilenler) geri = SİSTEM GERİSİ
 *  (BackHandler) + alt bar; "← Kitaplık" metin-linki YOK. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenPlaylist: (Long) -> Unit,
    onOpenOptions: (Song) -> Unit,
    // Görev F: "Takip Edilenler" satır dokunuşu → sanatçı sayfası (Browse).
    onOpenBrowse: (String) -> Unit,
    // 2026-10-06: Ayarlar çemberi kitaplık üst barından kalktı (Keşfet araç
    // şeridindeki Ayarlar ToolCard'ı açır). Parametre, MainActivity imzası
    // bozulmasın diye korundu — şimdilik burada kullanılmıyor.
    onOpenSettings: () -> Unit = {},
    glassTint: Color,
    backdrop: com.kyant.backdrop.Backdrop?,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    var searchQuery by remember { mutableStateOf("") }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

    // ═══ E1 (REV9/P1-1) — AppViewModel erişimi (ACTIVITY-KAPSAMLI TEK örnek) ═══
    // PlaylistDetailScreen'deki desenin aynısı: MainActivity `by viewModels()` ile
    // bir AppViewModel tutuyor; owner olarak Activity verilince ViewModelProvider
    // AYNI örneği döndürür (nav-destination başına İKİNCİ örnek yaratılmaz).
    // Geçmiş/Beğenilenler/Sesle Bulunanlar'daki ölü İndir tuşu artık gerçek
    // AppViewModel.download(song)'u çağırır (yalnız çağrı — AppViewModel'e
    // dokunulmaz; indirilmiş şarkıda SongItem durum ikonu göstermeye devam eder).
    val context = LocalContext.current
    val activity = remember(context) {
        var ctx: Context = context
        while (ctx !is ComponentActivity && ctx is ContextWrapper) ctx = ctx.baseContext
        ctx as ComponentActivity
    }
    val appViewModel: AppViewModel = hiltViewModel<AppViewModel>(viewModelStoreOwner = activity)

    // ═══ E6 (REV9/P2-2) — yıkım onayları ═══
    // "Geçmişi Temizle" ve "Listeyi Sil" tek dokunuşla silmez; küçük cam onay
    // penceresi (GlassConfirmDialog) araya girer. CacheScreen ile aynı desen.
    var confirmClearHistory by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<PlaylistEntity?>(null) }

    // ═══ DEVİR 14 Görev 8 — TÜM Özel Listeler için TOPLU SEÇİM & Stage Deletion ═══
    val specialSelectionState = viewModel.specialSelection.collectAsStateWithLifecycle()
    val specialSelectionCountState = viewModel.specialSelectionCount.collectAsStateWithLifecycle()
    val downloadRemovalCount by viewModel.downloadRemovalCount.collectAsStateWithLifecycle()
    var confirmBulkDeleteDownloads by remember { mutableStateOf(false) }
    var showBulkAddDialog by remember { mutableStateOf(false) }

    // ═══ REV11 Görev B — SAYFALI kitaplık listeleri ═══════════════════════════
    // Pencere (kaydırdıkça büyür) + GERÇEK toplam (başlık sayacı) + arama
    // snapshot'ları. Arama çubuğu tüm özel listelerle paylaşılır: arama
    // MODUNDA pencere yerine tam snapshot bağlanır (Görev D tam-eşleşme
    // davranışı korunur), mod kapanınca pencereye dönülür.
    val searchActive = searchQuery.trim().isNotEmpty()
    val historyWindow by viewModel.historyWindow.collectAsStateWithLifecycle()
    val historyTotal by viewModel.historyTotal.collectAsStateWithLifecycle()
    val likedWindow by viewModel.likedWindow.collectAsStateWithLifecycle()
    val likedTotal by viewModel.likedTotal.collectAsStateWithLifecycle()
    val downloadsWindow by viewModel.downloadsWindow.collectAsStateWithLifecycle()
    val downloadsTotal by viewModel.downloadsTotal.collectAsStateWithLifecycle()
    val searchSnapshots by viewModel.searchSnapshots.collectAsStateWithLifecycle()

    // "Arka Planda Sürdür": diyalog kapatıldı ama import akıyor — diyalogu
    // yeniden açma; terminal durumda (Done/Error) sonuç yine gösterilir.
    var importInBackground by remember { mutableStateOf(false) }
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(importProgress) {
        if (importProgress is com.ysiken.music.data.importer.ImportProgress.Done ||
            importProgress is com.ysiken.music.data.importer.ImportProgress.Error
        ) {
            importInBackground = false
        }
    }
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    // Özel liste detayı: "downloads" | "history" | "liked" | "recognized" |
    // "followed" | "device-audio" (MediaStore) | null (ana liste)
    var special by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(special) {
        viewModel.clearSpecialSelection()
        if (special == "device-audio") viewModel.startDeviceAudio() else viewModel.stopDeviceAudio()
    }
    val deviceAudioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> viewModel.onDeviceAudioPermissionResult(granted) }
    val deviceAudioSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { viewModel.startDeviceAudio() }
    val deviceAudioTitle = androidx.compose.ui.res.stringResource(R.string.device_audio_title)
    val deviceAudioState by viewModel.deviceAudioState.collectAsStateWithLifecycle()
    val openRecognizedTrigger by appViewModel.openRecognizedTrigger.collectAsStateWithLifecycle()
    val targetRecognizedVideoId by appViewModel.targetRecognizedVideoId.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(openRecognizedTrigger) {
        if (openRecognizedTrigger > 0) {
            special = "recognized"
            appViewModel.consumeOpenRecognizedTrigger()
        }
    }
    // Sistem geri tuşu: özel listedeyken ana kitaplığa döner (2026-10-06:
    // geri çemberi kalktı — sade yöntem sistem back).
    BackHandler(enabled = special != null) { special = null }
    // Playlist 3-nokta menüsü + yeniden adlandırma
    var menuPlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    // Görev P: menüdeki "Otomatik İndir" switch'inin AÇIK/KAPALI görünümü canlı
    // DB akışından okunur — menü açıkken yapılan değişiklik anında yansır.
    val playlistsForMenu by viewModel.playlists.collectAsStateWithLifecycle()
    var renameTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var renameText by remember { mutableStateOf("") }

    val bulkDownloadSpecialAction: () -> Unit = {
        viewModel.bulkDownloadSpecial(appViewModel) { n ->
            android.widget.Toast.makeText(
                context,
                if (n > 0) "$n şarkı indirmeye alındı" else "Seçili şarkılar zaten indirilmiş",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        // ---------- İÇERİK (arama çubuğunun ALTINDAN kesintisiz akar —
        // gerçek overlay: içerik tam ekran, üst contentPadding ile açılır) ----------
        Box(Modifier.fillMaxSize()) {
            // Geçiş kuralı: ana liste ↔ özel liste (İndirilenler/Geçmiş/Beğenilenler)
            // yumuşak çapraz geçiş.
            Crossfade(
                targetState = special,
                label = "library_special",
                animationSpec = tween(220),
                modifier = Modifier.fillMaxSize(),
            ) { current ->
                when (current) {
                    "downloads" -> SpecialListView(
                        title = "İndirilenler",
                        emptyText = "İndirilen şarkı yok",
                        // REV11 B: arama modunda tam snapshot, değilse pencere.
                        songs = if (searchActive) {
                            (searchSnapshots.downloads ?: downloadsWindow)
                        } else downloadsWindow,
                        searchQuery = searchQuery,
                        onPlay = { songs, index -> viewModel.playDownloadsPaged(songs, index) },
                        onShufflePlay = { viewModel.shuffleDownloads(it) },
                        onRemove = viewModel::deleteDownload,
                        onOpenOptions = onOpenOptions,
                        // E1 (REV9): gerçek indirme başlatır (indirilmişte SongItem
                        // zaten DownloadDone durum ikonu gösterir — tuş çizilmez).
                        onDownload = { appViewModel.download(it) },
                        clearLabel = null,
                        onClear = null,
                        // REV10 A3 — kullanıcı beklentisi A-1: depolama doluluğu
                        // hiçbir ekranda görünmüyordu (totalBytes ölü koddı);
                        // İndirilenler başlığına toplam satırı bağlandı.
                        headerInfo = formatBytes(
                            viewModel.totalBytes.collectAsStateWithLifecycle().value,
                        ),
                        // ═══ REV10 C (K2/K4/K8) & DEVİR 14 Görev 8 — İndirilenler toplu seçim & Undo: ═══
                        backdrop = backdrop,
                        glassTint = glassTint,
                        selectionState = specialSelectionState,
                        selectionCountState = specialSelectionCountState,
                        onToggleSelect = { viewModel.toggleSpecialSelection(it.videoId) },
                        onSelectAll = { matching ->
                            if (matching != null) viewModel.selectAllSpecial(matching)
                            else viewModel.selectAllDownloads()
                        },
                        onExitSelection = viewModel::clearSpecialSelection,
                        onBulkDelete = { confirmBulkDeleteDownloads = true },
                        onBulkAdd = { showBulkAddDialog = true },
                        removalCount = downloadRemovalCount,
                        onUndoRemoval = viewModel::undoLastDownloadRemoval,
                        onUndoAllRemoval = viewModel::undoAllDownloadRemovals,
                        // ═══ REV11 B — sayfalama kancaları ═══
                        hasMore = downloadsWindow.size < downloadsTotal,
                        onRequestMore = viewModel::requestMoreDownloads,
                        onSearchActiveChange = viewModel::setDownloadsSearch,
                        onBack = { special = null },
                    )
                    "history" -> {
                        val currentHistory = if (searchActive) {
                            (searchSnapshots.history ?: historyWindow)
                        } else historyWindow
                        SpecialListView(
                            title = "Geçmiş",
                            emptyText = "Geçmiş boş — dinledikçe buraya düşer",
                            songs = currentHistory,
                            searchQuery = searchQuery,
                            onPlay = { songs, index -> viewModel.playHistoryPaged(songs, index) },
                            onShufflePlay = { viewModel.shuffleHistory(it) },
                            onRemove = viewModel::removeFromHistory,
                            onOpenOptions = onOpenOptions,
                            onDownload = { appViewModel.download(it) },
                            // E6 (REV9): temizle tuşu önce cam onay penceresi açar.
                            clearLabel = "Geçmişi Temizle",
                            onClear = { confirmClearHistory = true },
                            backdrop = backdrop,
                            glassTint = glassTint,
                            selectionState = specialSelectionState,
                            selectionCountState = specialSelectionCountState,
                            onToggleSelect = { viewModel.toggleSpecialSelection(it.videoId) },
                            onSelectAll = { matching ->
                                if (matching != null) viewModel.selectAllSpecial(matching)
                                else viewModel.selectAllHistory()
                            },
                            onExitSelection = viewModel::clearSpecialSelection,
                            onBulkDelete = { viewModel.bulkRemoveFromHistory() },
                            onBulkAdd = { showBulkAddDialog = true },
                            onBulkDownload = bulkDownloadSpecialAction,
                            // ═══ REV11 B — sayfalama kancaları ═══
                            hasMore = historyWindow.size < historyTotal,
                            onRequestMore = viewModel::requestMoreHistory,
                            onSearchActiveChange = viewModel::setHistorySearch,
                            onBack = { special = null },
                        )
                    }
                    "liked" -> {
                        val currentLiked = if (searchActive) {
                            (searchSnapshots.liked ?: likedWindow)
                        } else likedWindow
                        SpecialListView(
                            title = "Beğenilenler",
                            emptyText = "Beğendiğin şarkılar burada toplanır",
                            songs = currentLiked,
                            searchQuery = searchQuery,
                            onPlay = { songs, index -> viewModel.playLikedPaged(songs, index) },
                            onShufflePlay = { viewModel.shuffleLiked(it) },
                            onRemove = viewModel::unlike,
                            onOpenOptions = onOpenOptions,
                            onDownload = { appViewModel.download(it) },
                            clearLabel = null,
                            onClear = null,
                            backdrop = backdrop,
                            glassTint = glassTint,
                            selectionState = specialSelectionState,
                            selectionCountState = specialSelectionCountState,
                            onToggleSelect = { viewModel.toggleSpecialSelection(it.videoId) },
                            onSelectAll = { matching ->
                                if (matching != null) viewModel.selectAllSpecial(matching)
                                else viewModel.selectAllLiked()
                            },
                            onExitSelection = viewModel::clearSpecialSelection,
                            onBulkDelete = { viewModel.bulkUnlike() },
                            onBulkAdd = { showBulkAddDialog = true },
                            onBulkDownload = bulkDownloadSpecialAction,
                            // ═══ REV11 B — sayfalama kancaları ═══
                            hasMore = likedWindow.size < likedTotal,
                            onRequestMore = viewModel::requestMoreLiked,
                            onSearchActiveChange = viewModel::setLikedSearch,
                            onBack = { special = null },
                        )
                    }
                    // Görev K: 4. kalıcı liste — yüzen baloncukla sesle tanınanlar
                    "recognized" -> {
                        val currentRecognized = viewModel.recognitionSongs.collectAsStateWithLifecycle().value
                        SpecialListView(
                            title = "Sesle Bulunanlar",
                            emptyText = "Henüz sesle bulunan şarkı yok — baloncuğa dokun",
                            songs = currentRecognized,
                            searchQuery = searchQuery,
                            onPlay = { songs, index -> viewModel.playRecognized(songs, index) },
                            onRemove = viewModel::removeRecognized,
                            onOpenOptions = onOpenOptions,
                            onDownload = { appViewModel.download(it) },
                            clearLabel = null,
                            onClear = null,
                            backdrop = backdrop,
                            glassTint = glassTint,
                            selectionState = specialSelectionState,
                            selectionCountState = specialSelectionCountState,
                            onToggleSelect = { viewModel.toggleSpecialSelection(it.videoId) },
                            onSelectAll = { matching ->
                                viewModel.selectAllSpecial(matching ?: currentRecognized)
                            },
                            onExitSelection = viewModel::clearSpecialSelection,
                            onBulkDelete = { viewModel.bulkRemoveRecognized() },
                            onBulkAdd = { showBulkAddDialog = true },
                            onBulkDownload = bulkDownloadSpecialAction,
                            highlightVideoId = targetRecognizedVideoId,
                            onHighlightConsumed = appViewModel::consumeTargetRecognizedVideoId,
                            onBack = { special = null },
                        )
                    }
                    // Görev F: 5. kalıcı liste — takip edilen sanatçılar
                    "followed" -> FollowedArtistsView(
                        artists = viewModel.followedArtists.collectAsStateWithLifecycle().value,
                        searchQuery = searchQuery,
                        onOpenArtist = onOpenBrowse,
                        onUnfollow = viewModel::unfollow,
                        backdrop = backdrop,
                        glassTint = glassTint,
                        onBack = { special = null },
                    )
                    "device-audio" -> {
                        val state = deviceAudioState
                        if (state is DeviceAudioLibraryState.Ready) {
                            SpecialListView(
                                title = deviceAudioTitle,
                                emptyText = stringResource(R.string.device_audio_empty),
                                songs = state.tracks.map { it.toSongEntity() },
                                searchQuery = searchQuery,
                                onPlay = { songs, index -> viewModel.play(songs, index, deviceAudioTitle) },
                                onShufflePlay = { viewModel.shufflePlaySpecial(it, deviceAudioTitle) },
                                onRemove = { },
                                onOpenOptions = onOpenOptions,
                                onDownload = { },
                                clearLabel = null,
                                onClear = null,
                                headerInfo = stringResource(R.string.device_audio_track_count, state.tracks.size),
                                backdrop = backdrop,
                                glassTint = glassTint,
                                onBack = { special = null },
                            )
                        } else {
                            DeviceAudioTracksView(
                                state = state,
                                title = deviceAudioTitle,
                                onBack = { special = null },
                                onRequestPermission = {
                                    deviceAudioPermissionLauncher.launch(viewModel.deviceAudioPermissionName())
                                },
                                onOpenSettings = {
                                    deviceAudioSettingsLauncher.launch(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                },
                                onRetry = viewModel::startDeviceAudio,
                                onPlay = { songs, index -> viewModel.play(songs, index, deviceAudioTitle) },
                            )
                        }
                    }
                    else -> PlaylistsContent(
                        viewModel = viewModel,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        backdrop = backdrop,
                        glassTint = glassTint,
                        onOpenPlaylist = onOpenPlaylist,
                        onCreatePlaylist = { showCreateDialog = true },
                        onImportPlaylist = {
                            showImportDialog = true
                            importInBackground = false
                        },
                        onOpenDownloads = { special = "downloads" },
                        onOpenHistory = { special = "history" },
                        onOpenLiked = { special = "liked" },
                        onOpenRecognized = { special = "recognized" },
                        onOpenFollowed = { special = "followed" },
                        onOpenDeviceAudio = { special = "device-audio" },
                        onOpenPlaylistMenu = { menuPlaylist = it },
                        onOpenOptions = onOpenOptions,
                        onDownload = { appViewModel.download(it) },
                    )
                }
            }
        }
    }

    val importDialogVisible = (showImportDialog || importProgress !is com.ysiken.music.data.importer.ImportProgress.Idle) &&
        !importInBackground
    if (importDialogVisible) {
        ImportPlaylistDialog(
            progress = importProgress,
            onImport = viewModel::startImport,
            onDismiss = {
                showImportDialog = false
                viewModel.resetImport()
            },
            onOpenPlaylist = onOpenPlaylist,
            // Diyalog kapanır, import DEVAM EDER (resetImport çağrılmaz — iptal değil).
            onContinueInBackground = {
                showImportDialog = false
                importInBackground = true
            },
            glassTint = glassTint,
        )
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        GlassDialog(onDismiss = { showCreateDialog = false }) { requestClose ->
            GlassDialogPanel(
                glassTint = glassTint,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(),
            ) {
                // ═══ A4-4 KAPATMA STANDARDI (2026-10-13 mutabakat) ═══
                GlassDialogHeader(
                    title = "Yeni Liste",
                    onClose = requestClose,
                )
                Spacer(Modifier.height(14.dp))
                GlassTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = "Liste adı",
                    modifier = Modifier.fillMaxWidth(),
                    onDone = {
                        if (name.isNotBlank()) {
                            viewModel.createPlaylist(name.trim()) { }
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
                    val enabled = name.isNotBlank()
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
                                        viewModel.createPlaylist(name.trim()) { }
                                        requestClose()
                                    }
                                } else Modifier,
                            )
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "Oluştur",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (enabled) primaryColor else Color.White.copy(alpha = 0.35f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    // Playlist 3-nokta menüsü: karışık oynat / oto-indir / yeniden adlandır / sil
    menuPlaylist?.let { target ->
        // Görev P: switch durumu ANLIK autoDownload değeriyle çizilir (canlı akış;
        // menü açılışındaki bayat entity değil).
        val current = playlistsForMenu.firstOrNull { it.id == target.id } ?: target
        ModalBottomSheet(
            onDismissRequest = { menuPlaylist = null },
            // E4d (REV9/P3-7): sheet alfa tek değere çekildi — OptionsSheet 0.92.
            containerColor = Color(0xFF0F0F10).copy(alpha = 0.92f),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            dragHandle = null,
        ) {
            // E4 (REV9/P1-4): OptionsSheet 2026-10-06 kenarlıksız-satır kararı —
            // satırlar kenarlıksız, aralık 8dp (kopya güncellendi).
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    target.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                MenuRow("Karışık Çal") {
                    viewModel.shufflePlaylist(target.id)
                    menuPlaylist = null
                }
                // Görev P — oto-güncelleme anahtarı: listeye SONRADAN eklenen
                // şarkıların otomatik indirilmesini açar/kapatır (import'un
                // peşinden toplu indirme YOK; o artık elle başlar).
                MenuRowSwitch(
                    label = "Otomatik İndir",
                    description = "Sonradan eklenen şarkılar otomatik indirilir",
                    checked = current.autoDownload,
                    onToggle = {
                        viewModel.setPlaylistAutoDownload(current.id, !current.autoDownload)
                    },
                )
                MenuRow("Yeniden Adlandır") {
                    renameTarget = target
                    renameText = target.name
                    menuPlaylist = null
                }
                // E6 (REV9): "Listeyi Sil" önce cam onay penceresi açar —
                // tek dokunuşla yıkım yok.
                MenuRow("Listeyi Sil", danger = true) {
                    deleteTarget = target
                    menuPlaylist = null
                }
            }
        }
    }

    if (renameTarget != null) {
        // ═══ REV11 Görev E (2026-10-07) — M3 AlertDialog → ORTAK CAM DİL ═══
        // Kullanıcı şikayeti: "mini dialog pencereleri berbat tasarlanmış —
        // yeniden adlandır vb." M3 AlertDialog'un gri kutusu + OutlinedTextField
        // cam dünyasında yabancıydı; artık AddToPlaylistDialog ile AYNI dil:
        // GlassDialog kabuğu (fadeIn+scaleIn açılış, fade çıkış) + 300dp
        // GlassDialogPanel + ORTAK GlassTextField kapsülü.
        GlassDialog(onDismiss = { renameTarget = null }) { requestClose ->
            GlassDialogPanel(
                glassTint = glassTint,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(),
            ) {
                // ═══ A4-4 KAPATMA STANDARDI (2026-10-13 mutabakat) ═══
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
                            viewModel.renamePlaylist(renameTarget!!.id, renameText)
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
                                        viewModel.renamePlaylist(renameTarget!!.id, renameText)
                                        requestClose()
                                    }
                                } else Modifier,
                            )
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "Kaydet",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (enabled) primaryColor else Color.White.copy(alpha = 0.35f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    // E6 (REV9): Geçmiş temizleme onayı — onay verilmeden geçmiş SİLİNMEZ.
    if (confirmClearHistory) {
        GlassConfirmDialog(
            title = "Geçmiş Temizlensin mi?",
            message = "Tüm dinleme geçmişi silinir. Bu işlem geri alınamaz.",
            confirmLabel = "Temizle",
            danger = true,
            glassTint = glassTint,
            onConfirm = { viewModel.clearHistory() },
            onDismiss = { confirmClearHistory = false },
        )
    }

    // E6 (REV9): Liste silme onayı — onay verilmeden liste SİLİNMEZ.
    deleteTarget?.let { target ->
        GlassConfirmDialog(
            title = "Liste Silinsin mi?",
            message = "\"${target.name}\" kalıcı olarak silinir. Bu işlem geri alınamaz.",
            confirmLabel = "Sil",
            danger = true,
            glassTint = glassTint,
            onConfirm = { viewModel.deletePlaylist(target.id) },
            onDismiss = { deleteTarget = null },
        )
    }

    // REV10 C (K4): İndirilenler TOPLU Disken-Sil onayı — UNDO YOKTUR (dosya
    // silme geri alınamaz; B raporu matrisi). Onay gelince seçili şarkılar
    // B12 fix'iyle (cancel → deleteDownloadedFiles) tek gövdeden silinir.
    // REV11 B: silme SEÇİM KÜMESİNDEN çalışır (pencereden değil) — "Tümünü
    // Seç" pencereye sığmayan satırları da seçer/siler (bulkDeleteSelectedDownloads).
    if (confirmBulkDeleteDownloads) {
        GlassConfirmDialog(
            title = "${specialSelectionCountState.value} şarkı diskten silinsin mi?",
            message = "Ses ve kapak dosyaları kalıcı olarak silinir. Bu işlem geri alınamaz.",
            confirmLabel = "Sil",
            danger = true,
            glassTint = glassTint,
            onConfirm = { viewModel.bulkDeleteSelectedDownloads() },
            onDismiss = { confirmBulkDeleteDownloads = false },
        )
    }

    if (showBulkAddDialog) {
        AddToPlaylistDialog(
            playlists = playlistsForMenu.toImmutableList(),
            onDismiss = { showBulkAddDialog = false },
            onCreateAndAdd = { name ->
                viewModel.bulkAddToNewPlaylist(name, appViewModel)
                showBulkAddDialog = false
            },
            onSelect = { playlist ->
                viewModel.bulkAddToExistingPlaylist(playlist, appViewModel)
                showBulkAddDialog = false
            },
            multiCount = specialSelectionCountState.value,
            onCreateAndAddMulti = { name ->
                viewModel.bulkAddToNewPlaylist(name, appViewModel)
                showBulkAddDialog = false
            },
            onSelectMulti = { playlist ->
                viewModel.bulkAddToExistingPlaylist(playlist, appViewModel)
                showBulkAddDialog = false
            },
        )
    }
}

@Composable
private fun DeviceAudioTracksView(
    state: DeviceAudioLibraryState,
    title: String,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (List<Song>, Int) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = Color.White,
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        when (state) {
            DeviceAudioLibraryState.Loading -> DeviceAudioMessage(
                message = stringResource(R.string.device_audio_loading),
                loading = true,
            )
            DeviceAudioLibraryState.PermissionRequired -> DeviceAudioMessage(
                message = stringResource(R.string.device_audio_permission_required),
                actionLabel = stringResource(R.string.device_audio_grant_permission),
                onAction = onRequestPermission,
            )
            DeviceAudioLibraryState.PermissionDenied -> DeviceAudioMessage(
                message = stringResource(R.string.device_audio_permission_denied),
                actionLabel = stringResource(R.string.device_audio_open_settings),
                onAction = onOpenSettings,
                secondaryActionLabel = stringResource(R.string.device_audio_grant_permission),
                onSecondaryAction = onRequestPermission,
            )
            DeviceAudioLibraryState.Empty -> DeviceAudioMessage(
                message = stringResource(R.string.device_audio_empty),
                actionLabel = stringResource(R.string.device_audio_retry),
                onAction = onRetry,
            )
            DeviceAudioLibraryState.Error -> DeviceAudioMessage(
                message = stringResource(R.string.device_audio_error),
                actionLabel = stringResource(R.string.device_audio_retry),
                onAction = onRetry,
            )
            is DeviceAudioLibraryState.Ready -> Unit
        }
    }
}

@Composable
private fun DeviceAudioMessage(
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    loading: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
        }
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.78f),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
        if (secondaryActionLabel != null && onSecondaryAction != null) {
            TextButton(onClick = onSecondaryAction) { Text(secondaryActionLabel) }
        }
    }
}

/** 3-nokta menü satırı: OptionsSheet ile aynı minimalist dil.
 *  E4 (REV9/P1-4): OptionsSheet 2026-10-06 kararı REFERANS — satır KENARLIKSIZ,
 *  zemin şeffaf, satırlar 8dp aralıkla ayrışır (beyaz 0.38 anahattın kaldırılışı).
 *  danger metni hata renginde kalır. */
@Composable
private fun MenuRow(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else Color.White,
        )
    }
}

/** Görev P — 3-nokta menü switch satırı ("Otomatik İndir"): OptionsSheet'in
 *  minimalist satır dilinde (KENARLIKSIZ — E4/REV9); sağda M3 dev Switch yerine
 *  ORTAK MiniSwitch (ui/components/MiniSwitch.kt — Ayarlar ile aynı anahtar).
 *  AÇIK/KAPALI durumu canlı DB akışından gelen checked ile çizilir. Satırın
 *  kendisi de dokunulup açılıp kapanabilir (tek yol — çift tetikleme yok). */
@Composable
private fun MenuRowSwitch(
    label: String,
    description: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        MiniSwitch(checked = checked)
    }
}

/** Görev D: şarkı arama eşleşmesi — ad veya sanatçı, büyük/küçük harf duyarsız. */
private fun SongEntity.matchesQuery(q: String): Boolean {
    val cleanQ = com.ysiken.music.data.search.SearchRanker.normalize(q)
    if (cleanQ.isBlank()) return true
    val normTitle = com.ysiken.music.data.search.SearchRanker.normalize(title)
    val normArtist = com.ysiken.music.data.search.SearchRanker.normalize(artist)
    return normTitle.contains(cleanQ) || normArtist.contains(cleanQ)
}

/** Tek birleşik DÜZ liste: 5 sistem playlisti (İndirilenler/Geçmiş/Beğenilenler/
 *  Sesle Bulunanlar/Takip Edilenler) + Oluştur/Aktar + kullanıcı çalma listeleri.
 *  Cam kutucuk, renkli ikon kutusu ve GlassCard çerçevesi YOK — nötr ikon + isim +
 *  sağda sayı/3-nokta; satırlar yalnız boşlukla ayrılır (GlassRow satır dili). */
@Composable
private fun PlaylistsContent(
    viewModel: LibraryViewModel,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    backdrop: com.kyant.backdrop.Backdrop?,
    glassTint: Color,
    onOpenPlaylist: (Long) -> Unit,
    onCreatePlaylist: () -> Unit,
    onImportPlaylist: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenLiked: () -> Unit,
    onOpenRecognized: () -> Unit,
    onOpenFollowed: () -> Unit,
    onOpenDeviceAudio: () -> Unit,
    onOpenPlaylistMenu: (PlaylistEntity) -> Unit,
    onOpenOptions: (Song) -> Unit,
    onDownload: (Song) -> Unit,
) {
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistCoverPreviews by viewModel.playlistCoverPreviews.collectAsStateWithLifecycle()
    val existingCoverPaths by viewModel.existingCoverPaths.collectAsStateWithLifecycle()
    // REV11 B — sayfa penceresi + GERÇEK toplamlar (sayaç pencereden bağımsız)
    // + arama snapshot'ları (tam-eşleşme davranışı korunur).
    val historyWindow by viewModel.historyWindow.collectAsStateWithLifecycle()
    val historyTotal by viewModel.historyTotal.collectAsStateWithLifecycle()
    val likedWindow by viewModel.likedWindow.collectAsStateWithLifecycle()
    val likedTotal by viewModel.likedTotal.collectAsStateWithLifecycle()
    val downloadedWindow by viewModel.downloadsWindow.collectAsStateWithLifecycle()
    val downloadedTotal by viewModel.downloadsTotal.collectAsStateWithLifecycle()
    val searchSnapshots by viewModel.searchSnapshots.collectAsStateWithLifecycle()
    val recognizedCount by viewModel.recognitionCount.collectAsStateWithLifecycle()
    // Görev D: "Sesle Bulunanlar" satırının İÇİNDEKİ şarkı adlarıyla da
    // eşleşebilmek için tam liste gerekli (recognitionCount yalnız sayı verir).
    val recognized by viewModel.recognitionSongs.collectAsStateWithLifecycle()
    // Görev F: 5. sistem satırı — takip edilen sanatçılar (arama adıyla eşleşir).
    val followedArtists by viewModel.followedArtists.collectAsStateWithLifecycle()
    val deviceAudioState by viewModel.deviceAudioState.collectAsStateWithLifecycle()
    val deviceAudioTitle = androidx.compose.ui.res.stringResource(R.string.device_audio_title)
    val deviceAudioCount = when (val state = deviceAudioState) {
        is DeviceAudioLibraryState.Ready -> state.tracks.size
        DeviceAudioLibraryState.Empty -> 0
        else -> null
    }

    // Görev D: arama TÜM satır kaynaklarına uygulanır. Sistem satırı, kendi adı
    // YA DA içindeki bir şarkının adı/sanatçısı eşleşirse listede kalır.
    // REV11 B: büyük listelerde eşleşme TAM veri kümesinde aranır (arama
    // modunda VM tam snapshot alır; snapshot gecikirse pencereye düşer —
    // birkaç ms'lik geçiş, B_RAPOR.md dürüst notu).
    val q = remember(searchQuery) { searchQuery.trim() }
    val searching = q.isNotEmpty()
    LaunchedEffect(q) {
        viewModel.onLibrarySearchQueryChange(q)
    }
    val rawSearchSongMatches by viewModel.librarySongResults.collectAsStateWithLifecycle()
    val searchSongMatches = remember(rawSearchSongMatches) {
        rawSearchSongMatches.distinctBy { it.song.videoId }
    }
    val downloadTasksState = viewModel.downloadRepository.tasks.collectAsStateWithLifecycle()

    val filteredPlaylists = remember(playlists, q) {
        val base = if (q.isEmpty()) playlists else playlists.filter { it.name.contains(q, ignoreCase = true) }
        base.distinctBy { it.id }
    }
    val deviceAudioMatches = !searching || deviceAudioTitle.contains(q, ignoreCase = true)
    val totalResults = if (searching) {
        searchSongMatches.size + filteredPlaylists.size + if (deviceAudioMatches) 1 else 0
    } else {
        filteredPlaylists.size + 6
    }

    Box(Modifier.fillMaxSize()) {
        if (searching && totalResults == 0) {
            // Sabit arama çubuğunun altında kalmasın: üst boşluğu contentPadding ile aç.
            Column(Modifier.fillMaxSize().padding(top = headerSpacing)) {
                EmptyState("\"$q\" ile eşleşen şarkı veya liste bulunamadı")
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
            ) {
        if (searching) {
            item(key = "search_count") {
                Text(
                    "$totalResults sonuç",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                )
            }
            if (searchSongMatches.isNotEmpty()) {
                items(
                    count = searchSongMatches.size,
                    key = { "search_song_" + searchSongMatches[it].song.videoId },
                    contentType = { "library_search_song" },
                ) { idx ->
                    val match = searchSongMatches[idx]
                    val song = remember(match.song) { match.song.toSong() }
                    val isDownloaded = match.song.downloaded
                    val task = downloadTasksState.value.firstOrNull { it.videoId == song.videoId }
                    val isDownloading = task?.status == DownloadStatus.RUNNING || task?.status == DownloadStatus.QUEUED
                    val progress = task?.progress ?: 0
                    val itemOnClick = remember(idx, searchSongMatches) { { viewModel.playLibrarySearchResults(searchSongMatches, idx) } }
                    val itemOnDownload = remember(song, onDownload) { { onDownload(song) } }
                    val itemOnOptions = remember(song, onOpenOptions) { { onOpenOptions(song) } }
                    SongItem(
                        song = song,
                        isDownloaded = isDownloaded,
                        isDownloading = isDownloading,
                        downloadProgress = progress,
                        onClick = itemOnClick,
                        onDownload = itemOnDownload,
                        onOptions = itemOnOptions,
                        viewCountText = match.locationsText,
                    )
                }
            }
            if (filteredPlaylists.isNotEmpty()) {
                item(key = "matching_playlists_header") {
                    Text(
                        "Çalma Listeleri (${filteredPlaylists.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.padding(horizontal = GlassTokens.PadScreenH, vertical = 6.dp),
                    )
                }
                items(
                    count = filteredPlaylists.size,
                    key = { "search_pl_" + filteredPlaylists[it].id },
                    contentType = { "playlist_row" },
                ) { index ->
                    val playlist = filteredPlaylists[index]
                    val isCustomCoverValid = playlist.customCoverPath != null &&
                        (playlist.customCoverPath.startsWith("content://") || playlist.customCoverPath in existingCoverPaths)
                    FlatListRow(
                        icon = Icons.Filled.PlaylistPlay,
                        coverPath = if (isCustomCoverValid) playlist.customCoverPath else null,
                        coverModels = playlistCoverPreviews[playlist.id] ?: emptyImmutableList(),
                        title = playlist.name,
                        onClick = { onOpenPlaylist(playlist.id) },
                        trailing = {
                            IconButton(onClick = { onOpenPlaylistMenu(playlist) }, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = "Seçenekler",
                                    tint = Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                    )
                }
            }
            if (deviceAudioMatches) {
                item(key = "search_device_audio") {
                    FlatListRow(
                        icon = Icons.Filled.MusicNote,
                        title = deviceAudioTitle,
                        count = deviceAudioCount,
                        onClick = onOpenDeviceAudio,
                    )
                }
            }
        } else {
            // Arama kapalıyken normal kitaplık görünümü:
            // "Çalma Listesi" / "Aktar" — ince 40dp aksiyon hapsi (MADDE 4 REV).
            item(key = "header_actions") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GlassTokens.PadScreenH, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompactGlassCapsuleButton(
                        icon = Icons.Filled.Add,
                        label = "Çalma Listesi",
                        modifier = Modifier.weight(1f),
                        onClick = onCreatePlaylist,
                    )
                    CompactGlassCapsuleButton(
                        icon = Icons.Filled.CloudDownload,
                        label = "Aktar",
                        modifier = Modifier.weight(1f),
                        onClick = onImportPlaylist,
                    )
                }
            }
            // SİSTEM PLAYLISTLERİ — düz satır: nötr tek ton ikon, renkli kutu YOK.
            item(key = "sys_downloads") {
                FlatListRow(
                    painter = painterResource(R.drawable.ic_brand_downloaded),
                    title = "İndirilenler",
                    count = downloadedTotal,
                    onClick = onOpenDownloads,
                )
            }
            item(key = "sys_device_audio") {
                FlatListRow(
                    icon = Icons.Filled.MusicNote,
                    title = deviceAudioTitle,
                    count = deviceAudioCount,
                    onClick = onOpenDeviceAudio,
                )
            }
            item(key = "sys_history") {
                FlatListRow(
                    icon = Icons.Filled.History,
                    title = "Geçmiş",
                    count = historyTotal,
                    onClick = onOpenHistory,
                )
            }
            item(key = "sys_liked") {
                FlatListRow(
                    icon = Icons.Filled.Favorite,
                    title = "Beğenilenler",
                    count = likedTotal,
                    onClick = onOpenLiked,
                )
            }
            item(key = "sys_recognized") {
                FlatListRow(
                    icon = Icons.Filled.Mic,
                    title = "Sesle Bulunanlar",
                    count = recognizedCount,
                    onClick = onOpenRecognized,
                )
            }
            item(key = "sys_followed") {
                FlatListRow(
                    icon = Icons.Filled.Person,
                    title = "Takip Edilenler",
                    count = followedArtists.size,
                    onClick = onOpenFollowed,
                )
            }
            if (filteredPlaylists.isEmpty()) {
                item(key = "empty_user_playlists") {
                    EmptyState(
                        text = "Henüz çalma listesi yok",
                    )
                }
            }
            items(
                count = filteredPlaylists.size,
                key = { filteredPlaylists[it].id },
                contentType = { "playlist_row" },
            ) { index ->
                val playlist = filteredPlaylists[index]
                val isCustomCoverValid = playlist.customCoverPath != null &&
                    (playlist.customCoverPath.startsWith("content://") || playlist.customCoverPath in existingCoverPaths)
                FlatListRow(
                    icon = Icons.Filled.PlaylistPlay,
                    coverPath = if (isCustomCoverValid) playlist.customCoverPath else null,
                    coverModels = playlistCoverPreviews[playlist.id] ?: emptyImmutableList(),
                    title = playlist.name,
                    onClick = { onOpenPlaylist(playlist.id) },
                    trailing = {
                        IconButton(onClick = { onOpenPlaylistMenu(playlist) }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = "Seçenekler",
                                tint = Color.White.copy(alpha = 0.7f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                )
            }
        }
    }
    }
    // Tam genişlik cam arama çubuğu — üst bar TİNTLİ
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { headerHeightPx = it.height }
            .statusBarsPadding()
            .padding(top = 4.dp, bottom = 4.dp),
    ) {
        GlassSurface(
            backdrop = backdrop,
            shape = GlassTokens.ShapeCapsule,
            useBlur = false,
            tint = glassTint,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadCapsuleH, vertical = GlassTokens.PadCapsuleV),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.60f),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            "Kitaplıkta ara…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.45f),
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }, modifier = Modifier.size(20.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Temizle",
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }
    }
}

/** MADDE 4 REV — Kitaplık aksiyon hapsi (Çalma Listesi / Aktar): eski 52dp slab
 *  kutu İNCELTİLDİ — 40dp hap ([GlassTokens.ActionPillHeight]), ShapeChip
 *  yarıçapı, hairline kenarlık (White14), küçültülmüş 16dp ikon + ince
 *  labelLarge (14sp) etiket. Basılı geri bildirimi RIPPLE DEĞİL: zemin
 *  White05 → White10'a 120ms'de yumuşakça aydınlanır (kibar dokunuş dili —
 *  indication = null; renk geçişi [animateColorAsState]). */
@Composable
private fun CompactGlassCapsuleButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) GlassColors.White10 else GlassColors.White05,
        animationSpec = tween(120),
        label = "actionPillBg",
    )
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = GlassTokens.ActionPillHeight)
            .clip(GlassTokens.ShapeChip)
            .background(bg)
            .border(GlassTokens.BorderWidth, GlassColors.White14, GlassTokens.ShapeChip)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.90f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** DÜZ liste satırı (2026-10-06): camsız, çerçevesiz — solda tek ton nötr ikon
 *  (renkli kutu YOK), isim; sağda öğe sayısı ya da özel trailing slot (3-nokta).
 *  Satır araları ayraçsız: yalnız boşluk (GlassTokens.PadPlainRowV) ile ayrılır.
 *
 *  B2 — [coverPath] dolu ve OKUNABLİR ise sol slot ~40-48dp arası (token:
 *  [GlassTokens.CircleSize] = 42dp) yuvarlak köşeli mini [AsyncImage] (Coil,
 *  dosya) olur; yol bozuksa/erişilemiyorsa GÜVENLİ FALLBACK olarak mevcut
 *  minimal ikon ([painter]/[icon]) AYNEN gösterilir (crash YOK). Köşe yarıçapı
 *  [GlassTokens.ShapeTile] (44dp ikon kutusu) — hardcoded şekil YOK. Satır
 *  yüksekliği (62dp) ve MoreVert hizası DEĞİŞMEZ. */
@Composable
private fun FlatListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    painter: androidx.compose.ui.graphics.painter.Painter? = null,
    count: Int? = null,
    enabled: Boolean = true,
    coverPath: String? = null,
    coverModels: ImmutableList<Any?> = emptyImmutableList(),
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    // FAZ 2 — P99 64.27 ms jank çözüldü: UI Main thread üzerinde senkron File.exists()
    // çağrısı kaldırıldı. Kapak doğrulaması asenkron StateFlow<Set<String>> üzerinden O(1) yapılır.
    val coverModel: Any? = remember(coverPath) {
        coverPath?.takeIf { it.isNotBlank() }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled && onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .defaultMinSize(minHeight = GlassTokens.RowMinHeight)
            .padding(horizontal = GlassTokens.PadScreenH, vertical = GlassTokens.PadPlainRowV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (coverModel != null) {
            val brandLogoPainter = rememberBrandLogoCoverPainter()
            AsyncImage(
                model = coverModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                error = brandLogoPainter,
                fallback = brandLogoPainter,
                modifier = Modifier
                    .size(GlassTokens.CircleSize)
                    .clip(GlassTokens.ShapeTile),
            )
        } else if (coverModels.isNotEmpty()) {
            PlaylistCoverMosaic(
                models = coverModels,
                modifier = Modifier
                    .size(GlassTokens.CircleSize)
                    .clip(GlassTokens.ShapeTile),
            )
        } else if (painter != null) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = if (enabled) Color.White else Color.White.copy(alpha = 0.30f),
                modifier = Modifier.size(24.dp),
            )
        } else if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (enabled) GlassTokens.IconAlpha else 0.30f),
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = GlassTokens.RowTitleSize,
            ),
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.45f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (count != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                "$count",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        trailing?.invoke()
    }
}

/** Özel liste detay görünümü (2026-10-06 sadeleşme): geri çemberi + başlık
 *  kapsülü İMHA EDİLDİ — geri çıkış SİSTEM GERİSİYLE (yukarıdaki BackHandler)
 *  + alt bardan; "← Kitaplık" metin-linki YOK. Solda yalnız düz başlık yazısı,
 *  sağda (varsa) düz temizle yazısı; satırlar SongItem düz dili + X ile çıkar.
 *
 *  REV10 C — TOPLU SEÇİM (yalnız İndirilenler bağlar; diğer özel listeler
 *  default'larla seçimsiz kalır — ikinci dalga aynı iskelete bağlanır, C raporu
 *  §3.4): uzun-bas ile girilir (K1), başlık "n seçildi" + İptal'e döner, satır
 *  X'leri gizlenir, altta [Tümünü Seç] [Disken Sil] şeridi (R1 kapsül yerleşimi,
 *  ORTAK RemovalNoticeBottomPad + SelectionStripAction bileşenleri). */
@Composable
private fun SpecialListView(
    title: String,
    emptyText: String,
    songs: List<SongEntity>,
    searchQuery: String,
    onPlay: (List<Song>, Int) -> Unit,
    /** FAZ1 — başlıktaki "Karıştır" tuşu: verilirse PlayerConnection.shufflePlay
     *  hattına gider (rastgele başlangıç + shuffle modu); null ise eski davranış
     *  (kopyayı karıştır, 0. index) korunur. */
    onShufflePlay: ((List<Song>) -> Unit)? = null,
    onRemove: (Song) -> Unit,
    onOpenOptions: (Song) -> Unit,
    // E1 (REV9/P1-1): satırdaki İndir tuşu GERÇEK indirme başlatır
    // (AppViewModel.download) — ölü onDownload = { } kaldırıldı.
    onDownload: (Song) -> Unit,
    clearLabel: String?,
    onClear: (() -> Unit)?,
    topPadding: Dp = 0.dp,
    // REV10 A3 — başlıkta ek bilgi (İndirilenler: toplam disk boyutu).
    headerInfo: String? = null,
    // REV10 C — seçim parametreleri (default'lar kapalı → diğer listeler
    // hiçbir davranış değişikliği yaşamaz).
    backdrop: com.kyant.backdrop.Backdrop? = null,
    glassTint: Color = Color.Unspecified,
    selectionState: androidx.compose.runtime.State<Set<String>> = remember { mutableStateOf(emptySet()) },
    selectionCountState: androidx.compose.runtime.State<Int> = remember { mutableIntStateOf(0) },
    onToggleSelect: (SongEntity) -> Unit = {},
    onSelectAll: (List<SongEntity>?) -> Unit = {},
    onExitSelection: () -> Unit = {},
    onBulkDelete: () -> Unit = {},
    onBulkAdd: (() -> Unit)? = null,
    onBulkDownload: (() -> Unit)? = null,
    removalCount: Int = 0,
    onUndoRemoval: (() -> Unit)? = null,
    onUndoAllRemoval: (() -> Unit)? = null,
    // ═══ REV11 Görev B — SAYFALAMA kancaları (default'lar: sayfasız davranış —
    // Sesle Bulunanlar/Takip Edilenler gibi küçük listeler değişmez) ═══
    // hasMore: pencere listenin tamamını kapsamıyor mu? onRequestMore: sonraki
    // sayfa isteği. onSearchActiveChange: arama modu girildi/çıktı (VM tam
    // snapshot kurar/boşaltır — Görev D tam-eşleşme davranışı korunur).
    hasMore: Boolean = false,
    onRequestMore: (() -> Unit)? = null,
    onSearchActiveChange: ((Boolean) -> Unit)? = null,
    highlightVideoId: String? = null,
    onHighlightConsumed: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    // Görev D: özel liste şarkıları da aramayla süzülür (ad veya sanatçı).
    // Çalma FİLTRELİ listeden yapılır — görünen liste = çalınan liste, index doğru.
    val q = remember(searchQuery) { searchQuery.trim() }
    val searching = q.isNotEmpty()
    val filteredSongs by androidx.compose.runtime.produceState(
        initialValue = songs,
        key1 = songs,
        key2 = q,
    ) {
        if (!searching) {
            value = songs
        } else {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                com.ysiken.music.core.native.NativeBridge.rankSongEntities(q, songs)
            }
        }
    }
    val selectionMode by remember { derivedStateOf { selectionState.value.isNotEmpty() } }
    // K5 uyumu (İndirilenler'de swipe YOK): seçim modunda sistem geri tuşu
    // listeyi terk etmez, seçimi kapatır (PlaylistDetail BackHandler'ı ile aynı dil).
    BackHandler(enabled = selectionMode) { onExitSelection() }
    // REV11 B — arama modu bildirimi: VM tam-eşleşme snapshot'ını kurar/boşaltır.
    LaunchedEffect(searching) { onSearchActiveChange?.invoke(searching) }
    // REV11 B — pencere büyütme tetiği (SearchScreen emsali): görünür son öğe
    // liste sonuna ~8 satır yaklaşınca sonraki 60'lık sayfa istenir. Arama
    // modunda tetik KAPALI (liste zaten tam snapshot). Kaydırdıkça gelir —
    // ekranda görünmeyen uzak satırlar baştan yüklenmez (kullanıcı isteği).
    val listState = rememberLazyListState()
    LaunchedEffect(highlightVideoId, filteredSongs) {
        val targetId = highlightVideoId ?: return@LaunchedEffect
        val targetIndex = filteredSongs.indexOfFirst { it.videoId == targetId }
        if (targetIndex >= 0) {
            listState.animateScrollToItem((targetIndex + 1).coerceAtMost(filteredSongs.size))
        }
    }
    LaunchedEffect(listState, hasMore, onRequestMore, searching) {
        val request = onRequestMore ?: return@LaunchedEffect
        if (!hasMore || searching) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0 && lastVisible >= total - 8) request()
            }
    }
    val mappedSongs = remember(filteredSongs) { filteredSongs.map { it.toSong() } }
    // Satırlar anahtar taşıyan modelle beslenir: `key` lambda'sı dış listeye
    // indeksle ERİŞMEZ. Sistem listelerinde (İndirilenler/Geçmiş/Beğenilenler)
    // silme veya sayfalama listeyi küçültünce eski indeksle çöküyordu.
    val keyedRows = remember(filteredSongs) { keyedSongRows(filteredSongs) { it.videoId } }
    val onPlayIndex: (Int) -> Unit = remember(mappedSongs) { { idx -> onPlay(mappedSongs, idx) } }
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = headerSpacing,
                bottom = GlassTokens.BottomListPad,
            ),
        ) {
            if (songs.isEmpty()) {
                item(key = "special_empty") { EmptyState(emptyText) }
            } else if (filteredSongs.isEmpty()) {
                // Görev D: liste dolu ama aramayla eşleşen şarkı yok.
                item(key = "special_search_empty") { EmptyState("\"$q\" ile eşleşen şarkı yok") }
            } else {
                items(
                    items = keyedRows,
                    key = { it.key },
                    contentType = { "special_list_row" },
                ) { row ->
                    val index = row.index
                    val entity = row.item
                    val song = remember(row.key) { entity.toSong() }
                    val rowKey = row.key
                    val isSelected by remember(entity.videoId) {
                        derivedStateOf { selectionState.value.contains(entity.videoId) }
                    }
                    val isHighlighted = highlightVideoId != null && entity.videoId == highlightVideoId
                    if (isHighlighted) {
                        LaunchedEffect(Unit) {
                            delay(500L)
                            onHighlightConsumed()
                        }
                    }

                    val rowOnClick = remember(rowKey, index, onPlayIndex, mappedSongs.size) { { onPlayIndex(index) } }
                    val rowOnDownload = remember(rowKey, song, onDownload) { { onDownload(song) } }
                    val rowOnOptions = remember(rowKey, song, onOpenOptions) { { onOpenOptions(song) } }
                    val rowOnToggleSelect = remember(rowKey, entity, onToggleSelect) { { onToggleSelect(entity) } }
                    val rowOnRemove = remember(rowKey, song, onRemove) { { onRemove(song) } }

                    val removeFired = remember { mutableStateOf(false) }
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            when (value) {
                                SwipeToDismissBoxValue.StartToEnd,
                                SwipeToDismissBoxValue.EndToStart,
                                -> {
                                    // Çift-tetik kilidi (kuyruk emsalı): tek çağrı = tek silme
                                    if (!removeFired.value) {
                                        removeFired.value = true
                                        rowOnRemove()          // removalCount → undo kapsülü zaten bağlı
                                    }
                                    true
                                }
                                SwipeToDismissBoxValue.Settled -> false
                            }
                        },
                        positionalThreshold = { totalDistance -> totalDistance * 0.45f },
                    )
                    // ATILMIŞ HOLDER REUSE KURTARMASI (emsal: PlayerScreen.kt:1810-1812):
                    LaunchedEffect(rowKey) {
                        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                        }
                    }
                    SwipeToDismissBox(
                        state = dismissState,
                        enableDismissFromStartToEnd = !selectionMode,
                        enableDismissFromEndToStart = !selectionMode,
                        backgroundContent = {},
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    alpha = if (dismissState.targetValue == SwipeToDismissBoxValue.Settled) {
                                        1f
                                    } else {
                                        (1f - (dismissState.progress / 0.45f)).coerceIn(0f, 1f)
                                    }
                                }
                                .then(
                                    if (isHighlighted) {
                                        Modifier
                                            .padding(horizontal = 8.dp)
                                            .background(
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                                                RoundedCornerShape(12.dp),
                                            )
                                            .border(
                                                1.5.dp,
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                                RoundedCornerShape(12.dp),
                                            )
                                            .padding(horizontal = 4.dp)
                                    } else Modifier
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            com.ysiken.music.ui.components.SongItem(
                                song = song,
                                isDownloaded = entity.downloaded,
                                isDownloading = false,
                                downloadProgress = 0,
                                onClick = rowOnClick,
                                // E1 (REV9): ölü tuş düzeltildi — İndir gerçekten indirir.
                                onDownload = rowOnDownload,
                                onOptions = rowOnOptions,
                                // REV10 C — seçim kancası: uzun-bas = seçime giriş,
                                // modda dokunuş = toggle, sağ ikonlar gizli.
                                selectionMode = selectionMode,
                                isSelected = isSelected,
                                onToggleSelect = rowOnToggleSelect,
                                modifier = Modifier.weight(1f),
                            )
                            // ═══ A2-1: X butonu KALDIRILDI. Silme: swipe (bu kutu) + 3-nokta menü
                            // ("İndirileni Sil" — OptionsSheet.kt:237). A2-2: undo kapsülü ağdır. ═══
                        }
                    }
                }
            }
        }

        // ═══ MADDE 3 / DEVİR 29: Özel Listeler Standart Üst Bar (PlaylistDetailScreen standardı) ═══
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
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectionMode) {
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = onExitSelection,
                        icon = Icons.Filled.Close,
                        contentDescription = "Seçimi İptal",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(8.dp))
                    GlassHeaderCapsule(
                        backdrop = backdrop,
                        title = "${selectionCountState.value}",
                        modifier = Modifier.weight(1f),
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { onSelectAll(if (searching) filteredSongs else null) },
                        icon = Icons.Filled.SelectAll,
                        contentDescription = "Tümünü Seç",
                        tint = glassTint,
                    )
                    if (onBulkAdd != null) {
                        Spacer(Modifier.width(6.dp))
                        GlassCircleButton(
                            backdrop = backdrop,
                            onClick = onBulkAdd,
                            icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = "Listeye Ekle",
                            tint = glassTint,
                        )
                    }
                    if (onBulkDownload != null) {
                        Spacer(Modifier.width(6.dp))
                        GlassCircleButton(
                            backdrop = backdrop,
                            onClick = onBulkDownload,
                            painter = painterResource(R.drawable.ic_brand_download),
                            contentDescription = "İndir",
                            tint = glassTint,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = onBulkDelete,
                        icon = Icons.Filled.Delete,
                        contentDescription = "Sil",
                        iconTint = MaterialTheme.colorScheme.error,
                        tint = glassTint,
                    )
                } else {
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = onBack,
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Geri",
                        tint = glassTint,
                    )
                    Spacer(Modifier.width(10.dp))
                    val capsuleSubtitle = when {
                        searching -> "${filteredSongs.size} sonuç"
                        headerInfo != null && songs.isNotEmpty() -> headerInfo
                        else -> null
                    }
                    GlassHeaderCapsule(
                        backdrop = backdrop,
                        title = title,
                        modifier = Modifier.weight(1f),
                        tint = glassTint,
                        trailing = if (capsuleSubtitle != null) {
                            {
                                Text(
                                    capsuleSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LocalGlassContentColor.current.copy(alpha = 0.70f),
                                    maxLines = 1,
                                )
                            }
                        } else null,
                    )
                    if (songs.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        GlassCircleButton(
                            backdrop = backdrop,
                            onClick = { if (mappedSongs.isNotEmpty()) onPlay(mappedSongs, 0) },
                            icon = Icons.Filled.PlayArrow,
                            contentDescription = "Çal",
                            iconTint = MaterialTheme.colorScheme.primary,
                            tint = glassTint,
                        )
                        Spacer(Modifier.width(8.dp))
                        GlassCircleButton(
                            backdrop = backdrop,
                            onClick = {
                                if (mappedSongs.isNotEmpty()) {
                                    val shufflePlay = onShufflePlay
                                    if (shufflePlay != null) {
                                        shufflePlay(mappedSongs)
                                    } else {
                                        onPlay(mappedSongs.shuffled(), 0)
                                    }
                                }
                            },
                            painter = painterResource(R.drawable.ic_brand_shuffle),
                            contentDescription = "Karıştır",
                            tint = glassTint,
                        )
                    }
                    if (clearLabel != null && onClear != null && songs.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        GlassCircleButton(
                            backdrop = backdrop,
                            onClick = onClear,
                            icon = Icons.Filled.DeleteSweep,
                            contentDescription = clearLabel,
                            iconTint = MaterialTheme.colorScheme.error,
                            tint = glassTint,
                        )
                    }
                }
            }
        }

        // ═══ DEVİR 14 Görev 8: "n şarkı çıkarıldı" kapsülü + Geri Al (Undo) ═══
        // Mini oynatıcı olsa da olmasa da sabit 152.dp yükseklik (RemovalNoticeBottomPad)
        AnimatedVisibility(
            visible = removalCount > 0,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(tween(200)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(tween(200)),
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
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$removalCount şarkı çıkarıldı",
                            style = MaterialTheme.typography.titleSmall,
                            color = LocalGlassContentColor.current,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        if (onUndoAllRemoval != null) {
                            IconButton(onClick = onUndoAllRemoval) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Undo,
                                    contentDescription = "Tümünü Geri Al",
                                    tint = LocalGlassContentColor.current,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        if (onUndoRemoval != null) {
                            IconButton(onClick = onUndoRemoval) {
                                Icon(
                                    imageVector = Icons.Filled.Restore,
                                    contentDescription = "Sonuncuyu Geri Al",
                                    tint = LocalGlassContentColor.current,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Görev F: "Takip Edilenler" özel listesi — SpecialListView dilinde AMA şarkı
 *  yerine SANATÇI satırları: küçük daire thumbnail + ad + "Sanatçı" alt yazı.
 *  Satıra dokunma → sanatçı sayfası (Browse, onOpenBrowse ile); sağdaki X
 *  takipten çıkarır (sanatçının kitaplıktaki şarkıları etkilenmez). Arama
 *  (Görev D çubuğu) sanatçı adına göre süzülür. */
@Composable
private fun FollowedArtistsView(
    artists: List<FollowedArtistEntity>,
    searchQuery: String,
    topPadding: Dp = 0.dp,
    onOpenArtist: (String) -> Unit,
    onUnfollow: (String) -> Unit,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    glassTint: Color = Color.Unspecified,
    onBack: () -> Unit = {},
) {
    val q = remember(searchQuery) { searchQuery.trim() }
    val searching = q.isNotEmpty()
    val filtered = remember(artists, searching, q) {
        val base = if (searching) artists.filter { it.name.contains(q, ignoreCase = true) } else artists
        base.distinctBy { it.artistId }
    }
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
        ) {
            if (artists.isEmpty()) {
                item(key = "followed_empty") {
                    EmptyState("Henüz kimseyi takip etmiyorsun — sanatçı sayfasından \"Takip Et\"e dokun")
                }
            } else if (filtered.isEmpty()) {
                // Görev D uyumu: liste dolu ama aramayla eşleşen sanatçı yok.
                item(key = "followed_search_empty") { EmptyState("\"$q\" ile eşleşen sanatçı yok") }
            } else {
                items(
                    count = filtered.size,
                    key = { filtered[it].artistId },
                    contentType = { "artist_row" },
                ) { index ->
                    val artist = filtered[index]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenArtist(artist.artistId) }
                            .defaultMinSize(minHeight = GlassTokens.RowMinHeight)
                            .padding(horizontal = GlassTokens.PadScreenH, vertical = GlassTokens.PadPlainRowV),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (artist.thumbnail != null) {
                            AsyncImage(
                                model = artist.thumbnail,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape),
                            )
                        } else {
                            Box(
                                Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = GlassTokens.RowBgAlpha)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = GlassTokens.IconAlpha),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                artist.name,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = GlassTokens.RowTitleSize,
                                ),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Sanatçı",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                            )
                        }
                        IconButton(onClick = { onUnfollow(artist.artistId) }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Takipten çıkar",
                                tint = Color.White.copy(alpha = 0.55f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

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
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onBack,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Geri",
                    tint = glassTint,
                )
                Spacer(Modifier.width(10.dp))
                GlassHeaderCapsule(
                    backdrop = backdrop,
                    title = "Takip Edilenler",
                    modifier = Modifier.weight(1f),
                    tint = glassTint,
                    trailing = if (searching) {
                        {
                            Text(
                                "${filtered.size} sonuç",
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalGlassContentColor.current.copy(alpha = 0.70f),
                                maxLines = 1,
                            )
                        }
                    } else null,
                )
            }
        }
    }
}
