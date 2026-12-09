package com.ysiken.music.ui

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.database.FollowedArtistEntity
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.downloader.DownloadEngine
import com.ysiken.music.data.downloader.DownloadQueueState
import com.ysiken.music.data.downloader.PendingDownload
import com.ysiken.music.data.downloader.StorageExporter
import com.ysiken.music.data.follow.FollowRepository
import com.ysiken.music.data.jam.JamController
import com.ysiken.music.data.settings.AppSettings
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import com.ysiken.music.di.ApplicationScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val exporter: StorageExporter,
    val settingsRepository: SettingsRepository,
    private val musicRepository: com.ysiken.music.domain.repository.MusicRepository,
    val playerConnection: PlayerConnection,
    val jamController: JamController,
    // Görev J: kuyruk yönetimi doğrudan DownloadEngine'den (queueSnapshot/geri al)
    private val downloadEngine: DownloadEngine,
    // Görev F2: sanatçı takibi — 3-nokta menü + büyük oynatıcı ortak hattı
    private val followRepository: FollowRepository,
    // REV9 B4 — ertelenmiş disk-silme job'ları app-lifetime scope'ta çalışır:
    // ViewModel/ekran yok olsa bile undo'suz kapanan pencerenin silmesi tamamlanır.
    @ApplicationScope private val appScope: CoroutineScope,
    private val feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository,
    private val networkMonitor: com.ysiken.music.core.network.NetworkMonitor,
    val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,
    val playableIndex: com.ysiken.music.core.player.PlayableIndex,
    private val cacheManager: com.ysiken.music.core.player.CacheManager,
    @Suppress("unused") private val coverRepairManager: com.ysiken.music.data.downloader.CoverRepairManager,
    private val smartDownloadManager: com.ysiken.music.data.downloader.SmartDownloadManager,
    private val offlineRadioEngine: com.ysiken.music.core.player.OfflineRadioEngine,
) : ViewModel() {

    sealed interface NetworkBannerState {
        data object Hidden : NetworkBannerState
        data object OfflineAuto : NetworkBannerState
        data object OfflineForced : NetworkBannerState
        data object Connected : NetworkBannerState

        companion object {
            val Offline: NetworkBannerState get() = OfflineForced
        }
    }

    val isEffectiveOffline: StateFlow<Boolean> = connectivityPolicy.isEffectiveOffline
    val playableOfflineIds: StateFlow<Set<String>> = playableIndex.playableIds
    val totalDownloadedBytes: StateFlow<Long> = libraryRepository.totalDownloadedBytes()
        .stateIn(viewModelScope, SharingStarted.Lazily, 0L)
    val cachedBytes: Long get() = runCatching { cacheManager.usedBytes }.getOrDefault(0L)

    private val _networkBannerState = MutableStateFlow<NetworkBannerState>(NetworkBannerState.Hidden)
    val networkBannerState: StateFlow<NetworkBannerState> = _networkBannerState.asStateFlow()

    private var bannerJob: Job? = null

    private fun showBanner(state: NetworkBannerState) {
        bannerJob?.cancel()
        _networkBannerState.value = state
        bannerJob = viewModelScope.launch {
            delay(3_000)
            _networkBannerState.value = NetworkBannerState.Hidden
        }
    }

    fun setOfflineMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOfflineMode(enabled)
        }
    }

    fun setConnectivityMode(mode: com.ysiken.music.data.settings.ConnectivityMode) {
        settingsRepository.setConnectivityMode(mode)
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        settingsRepository.setWifiOnlyDownloads(enabled)
    }

    fun setAutoDownloadLiked(enabled: Boolean) {
        settingsRepository.setAutoDownloadLiked(enabled)
    }

    fun setSmartOfflineMixEnabled(enabled: Boolean) {
        settingsRepository.setSmartOfflineMixEnabled(enabled)
    }

    fun setSmartOfflineMixQuotaMb(quotaMb: Int) {
        settingsRepository.setSmartOfflineMixQuotaMb(quotaMb)
    }

    fun saveCachedSongsOffline() {
        ioScope.launch {
            val count = smartDownloadManager.saveAllCachedToDownloads()
            _toast.value = if (count > 0) {
                "$count önbellek şarkısı indirilenlere kaydediliyor"
            } else {
                "Kaydedilecek yeni önbellek şarkısı bulunamadı"
            }
        }
    }

    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val incomingJamRequest = jamController.incomingRequest

    private var jamOriginalTheme: String? = null

    private val _playerExpanded = MutableStateFlow(false)
    val playerExpanded: StateFlow<Boolean> = _playerExpanded.asStateFlow()

    private val _optionsSong = MutableStateFlow<Song?>(null)
    val optionsSong: StateFlow<Song?> = _optionsSong.asStateFlow()

    private val _optionsDownloaded = MutableStateFlow(false)
    val optionsDownloaded: StateFlow<Boolean> = _optionsDownloaded.asStateFlow()

    val playlists: StateFlow<List<PlaylistEntity>> = libraryRepository.playlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Beğenilen videoId'leri — 3-nokta menüsündeki beğen ikonu için. */
    val likedIds: StateFlow<Set<String>> = libraryRepository.likedVideoIds()
        .map { it.toSet() }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** İndirilmiş videoId'ler — playliste-ekleme yolundaki otomatik indirme
     *  kuralı için. */
    private val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()
        .map { it.toSet() }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    // ——— REV13 Görev 11: Sesle bulunan şarkıya tıklama & kancalama ——————————
    private val _targetRecognizedVideoId = MutableStateFlow<String?>(null)
    val targetRecognizedVideoId: StateFlow<String?> = _targetRecognizedVideoId.asStateFlow()

    private val _openRecognizedTrigger = MutableStateFlow(0)
    val openRecognizedTrigger: StateFlow<Int> = _openRecognizedTrigger.asStateFlow()

    fun openRecognizedTrack(videoId: String?) {
        _targetRecognizedVideoId.value = videoId
        _openRecognizedTrigger.value += 1
    }

    fun consumeTargetRecognizedVideoId() {
        _targetRecognizedVideoId.value = null
    }

    fun consumeOpenRecognizedTrigger() {
        _openRecognizedTrigger.value = 0
    }

    // ——— Görev F2: sanatçı takibi ————————————————————————————————————————

    /** Takip edilen sanatçıların TAM listesi (FollowRepository'nin reaktif
     *  kopyası) — hem 3-nokta menü satırı hem oynatıcı tuşu bunlardan türer. */
    val followedArtists: StateFlow<List<FollowedArtistEntity>> = followRepository.followedAll
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 3-nokta menüsünün sanatçı takip satırı: açık şarkının sanatçısı takipte mi?
     *  null = sanatçı kimliği ÇÖZÜMLENEMEDİ → satır GİZLİ (kibar devre-dışı).
     *  ═══ REV11 Görev E (2026-10-07) — artistBrowseId NULL DALI DARALTILDI ═══
     *  Kullanıcı şikayeti: "Sanatçıyı takip satırı bazı şarkılarda var bazılarında
     *  yok." Eski kod yalnız şarkının KENDİSİNDEKİ artistBrowseId'ye bakardı;
     *  Geçmiş/oyun-içi yazılan satırlarda (recordPlay o anki nowPlaying'ten yazar)
     *  ve VK/Hi-Fi kaynaklı şarkılarda alan null → satır kaybolurdu.
     *  Şimdi üç basamaklı best-effort çözümleme ([resolveArtistBrowseId]):
     *  şarkının alanı → yerel kitaplık satırı → sanatçı adıyla YT Music araması.
     *  Hiçbiri çıkmıyorsa satır yine gizli kalır (boşa seçim yok — dürüst davranış). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val isOptionsArtistFollowed: StateFlow<Boolean?> = combine(
        _optionsSong, followedArtists,
    ) { song, follows -> song?.let { it to follows } }
        .mapLatest { target ->
            if (target == null) return@mapLatest null
            val (song, follows) = target
            val artistName = song.artist.trim()
            if (artistName.isEmpty()) return@mapLatest null
            val direct = song.artistBrowseId?.trim().orEmpty()
            val browseId = direct.ifEmpty { resolveArtistBrowseId(song.videoId, artistName).orEmpty() }
            if (browseId.isEmpty()) null else follows.any { it.artistId == browseId }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Sanatçı adı → browseId notu: pozitif kalıcı, negatif TTL'li (10 dk).
     *  Negatif TTL olmadan aynı sanatçı için her şarkı değişiminde ağ araması
     *  tekrarlanıyordu; TTL dolunca satır kendiliğinden yeniden denenir. */
    private val artistBrowseIdMemo = ArtistBrowseIdMemo()

    private fun cleanArtistName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val splitRegex = Regex("""(?i)\s+(feat\.?|ft\.?|&)\s+|,""")
        val primary = trimmed.split(splitRegex).firstOrNull()?.trim()
        return if (!primary.isNullOrBlank()) primary else trimmed
    }

    /** Best-effort artistBrowseId çözümleyici (Görev 1 REV14):
     *  1) sanatçı adı temizlenir ("feat", "ft", "&", virgül elenir);
     *  2) pozitif önbellekte varsa doğrudan döndürülür; taze NEGATİF varsa
     *     ağa hiç çıkılmaz (10 dk TTL — performans düzeltmesi);
     *  3) yerel şarkı kaydında varsa kullanılır;
     *  4) musicRepository.searchFiltered ile SearchFilter.ARTISTS filtresi denenir;
     *  5) genel aramaya fallback yapılır — İLK yanıt tek kez kullanılır,
     *     aynı sorgu ikinci kez aranmaz. */
    private suspend fun resolveArtistBrowseId(videoId: String, artistName: String): String? {
        val cleaned = cleanArtistName(artistName)
        val searchTarget = if (cleaned.isNotEmpty()) cleaned else artistName.trim()
        val key = searchTarget.lowercase()
        if (key.isEmpty()) return null
        artistBrowseIdMemo.positive(key)?.let { return it }
        runCatching { libraryRepository.songById(videoId)?.artistBrowseId }
            .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal ağ çözümlemesine düşmez
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { fromLibrary ->
                artistBrowseIdMemo.recordPositive(key, fromLibrary)
                return fromLibrary
            }
        // Yerel kayıt da yoksa taze negatif, aynı hedef için ağ denemesini 10 dk keser.
        if (artistBrowseIdMemo.hasFreshNegative(key)) return null
        val found = runCatching {
            withTimeoutOrNull(8_000) {
                resolveArtistBrowseIdFromSearch(
                    searchTarget = searchTarget,
                    searchFiltered = { query, params -> musicRepository.searchFiltered(query, params) },
                    search = { query -> musicRepository.search(query) },
                )
            }
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal negatif önbelleğe yazılmaz
            .getOrNull()
        if (!found.isNullOrBlank()) {
            artistBrowseIdMemo.recordPositive(key, found)
        } else {
            // Ağ/ayrıştırma boş döndü: 10 dk boyunca aynı hedef için tekrar denemeyi kes.
            artistBrowseIdMemo.recordNegative(key)
        }
        return found
    }

    /** Aynı-isim takip çakışması diyaloğunun durumu (root'ta gösterilir).
     *  null = diyalo kapalı. "Mevcutta Kal" → hiçbir şey yapılmaz;
     *  "Bunu Takip Et (Birleştir)" → eskiler unfollow + yeni tek kayıt follow. */
    private val _followConflict = MutableStateFlow<FollowConflict?>(null)
    val followConflict: StateFlow<FollowConflict?> = _followConflict.asStateFlow()

    /** Büyük oynatıcı takip tuşunun durumu (aktif şarkının sanatçısı).
     *  MİMARİ NOT: NowPlaying (PlayerConnection) artistBrowseId TAŞIMAZ —
     *  oynatıcı hattındaki kimlik SANATÇI ADI'dır. Bu yüzden türetme:
     *  1) çalan sanatçı adı takip listesinde VAR → true (isim eşleşmesi);
     *  2) yoksa şarkı yerel kitaplıkta artistBrowseId ile kayıtlı mı bakılır
     *     (recordPlay her çalmada satır yazar) → VARSA false;
     *  3) kimlik hiç çıkmıyorsa null → tuş GİZLİ (boşa tık yok). */
    private val _isCurrentSongArtistFollowed = MutableStateFlow<Boolean?>(null)
    val isCurrentSongArtistFollowed: StateFlow<Boolean?> = _isCurrentSongArtistFollowed.asStateFlow()

    /** Görev J — indirme kuyruğu durumu: mini oynatıcı kutucuğu BUNU toplar;
     *  gerçek DownloadEngine kuyruğundan türetilir (sahte veri yok). */
    val downloadQueue: StateFlow<DownloadQueueState> = downloadEngine.queueSnapshot

    /** Görev J — aşağı kaydırarak durdurmada kesilen görevler (1 sn Geri Al kaynağı). */
    private val _stoppedForUndo = MutableStateFlow<List<PendingDownload>>(emptyList())

    /** Liquid glass tint derived from the playing artwork (dominant palette color). */
    private val _glassTint = MutableStateFlow<androidx.compose.ui.graphics.Color>(androidx.compose.ui.graphics.Color.Unspecified)
    val glassTint: StateFlow<androidx.compose.ui.graphics.Color> = _glassTint.asStateFlow()

    fun updateGlassTint(color: androidx.compose.ui.graphics.Color) {
        _glassTint.value = color
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // Startup reconciliation: a "downloaded" row without its file on disk
        // (user/system deleted it) must not keep showing as available offline.
        ioScope.launch {
            val stale = runCatching { libraryRepository.reconcileDownloads() }
                .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal yutulmaz
                .getOrDefault(0)
            if (stale > 0) android.util.Log.i("AppViewModel", "Reconciled $stale stale downloads")
        }

        // Geçici tema senkronu: Misafir bağlandığında host'un temasına geç, ayrılınca orijinal temaya dön
        ioScope.launch {
            jamController.state.collect { state ->
                if (state.role == JamController.Role.GUEST && !state.hostTheme.isNullOrBlank()) {
                    if (jamOriginalTheme == null) {
                        jamOriginalTheme = settings.value.themeMode
                    }
                    if (settings.value.themeMode != state.hostTheme) {
                        settingsRepository.setThemeMode(state.hostTheme)
                    }
                } else if (state.role == JamController.Role.NONE) {
                    jamOriginalTheme?.let { original ->
                        settingsRepository.setThemeMode(original)
                        jamOriginalTheme = null
                    }
                }
            }
        }

        // Görev F2 — aktif şarkının sanatçı takip durumu (yukarıdaki mimari not:
        // kimlik = sanatçı ADI; followable kimlik = yerel kitaplıktaki browseId).
        viewModelScope.launch {
            combine(playerConnection.nowPlaying, followedArtists) { np, follows ->
                np to follows
            }.collect { (np, follows) ->
                val artist = np?.artist?.trim().orEmpty()
                if (np == null || artist.isEmpty()) {
                    _isCurrentSongArtistFollowed.value = null
                } else {
                    val followedByName = follows.any { it.name.trim().equals(artist, ignoreCase = true) }
                    if (followedByName) {
                        _isCurrentSongArtistFollowed.value = true
                    } else {
                        // Takipte değil → follow aksiyonu için browseId şart:
                        // Yerel kitaplıktan veya resolveArtistBrowseId üzerinden best-effort çözümle.
                        val direct = runCatching {
                            libraryRepository.songById(np.videoId)?.artistBrowseId
                        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal çözümlemeyi sürdürmez
                            .getOrNull()?.trim().orEmpty()
                        val browseId = direct.ifEmpty {
                            resolveArtistBrowseId(np.videoId, artist).orEmpty()
                        }
                        _isCurrentSongArtistFollowed.value = if (browseId.isEmpty()) null else false
                    }
                }
            }
        }

        // Çevrimdışıyken çalınamayan şarkıya doğrudan tıklandığında sade Toast göster
        viewModelScope.launch {
            playerConnection.offlineBlockedSongEvent.collect { song ->
                _toast.value = "\"${song.title}\" çevrimdışı modda çalınamıyor"
            }
        }

        // Ağ banner geçişleri: yalnız gerçek çevrimdışı <-> çevrimiçi geçişinde 2.5 sn gösterilir ve kaybolur.
        viewModelScope.launch {
            var previousOffline: Boolean? = null
            isEffectiveOffline.collect { offline ->
                val prev = previousOffline
                previousOffline = offline
                if (offline) {
                    if (prev != true) {
                        val forced = settingsRepository.settings.value.offlineMode
                        showBanner(if (forced) NetworkBannerState.OfflineForced else NetworkBannerState.OfflineAuto)
                    }
                } else if (prev == true) {
                    showBanner(NetworkBannerState.Connected)
                }
            }
        }
    }

    fun expandPlayer() { _playerExpanded.value = true }
    fun collapsePlayer() { _playerExpanded.value = false }

    fun openArtist(videoId: String, artistName: String, onResolved: (String) -> Unit) {
        viewModelScope.launch {
            val browseId = resolveArtistBrowseId(videoId, artistName)
            if (!browseId.isNullOrBlank()) {
                onResolved(browseId)
            } else {
                val cleaned = cleanArtistName(artistName).ifBlank { artistName.trim() }
                if (cleaned.isNotBlank()) {
                    onResolved("artist:$cleaned")
                } else {
                    _toast.value = "Sanatçı sayfası bulunamadı"
                }
            }
        }
    }

    fun openOptions(song: Song) {
        _optionsSong.value = song
        ioScope.launch {
            _optionsDownloaded.value = libraryRepository.songById(song.videoId)?.downloaded == true
        }
    }

    fun closeOptions() { _optionsSong.value = null }

    fun addToQueue(song: Song) {
        // REV10 F4 — misafirde kuyruk host yansımasıdır: kendi kuyruğuna eklenen
        // parça bir sonraki aynalamada ezilir + "eklendi" yanıltıcı olur. Dürüst
        // uyarıyla çıkar (OptionsSheet satırı da soluk gösterilir).
        if (jamController.state.value.role == JamController.Role.GUEST) {
            closeOptions()
            _toast.value = GUEST_PLAYBACK_BLOCKED_TOAST
            return
        }
        playerConnection.addToQueue(song)
        closeOptions()
    }

    /** FAZ1 — "Sıradaki Çal" (3-nokta): parça çalanın hemen ardına eklenir.
     *  Misafirde kuyruk host yansımasıdır → addToQueue ile aynı dürüst guard. */
    fun playNext(song: Song) {
        if (jamController.state.value.role == JamController.Role.GUEST) {
            closeOptions()
            _toast.value = GUEST_PLAYBACK_BLOCKED_TOAST
            return
        }
        playerConnection.playNext(song)
        closeOptions()
    }

    fun download(song: Song) {
        downloadRepository.enqueue(DownloadRequest(song))
        closeOptions()
    }

    /** Görev J — TÜM indirmeleri keser (bekleyen + aktif); kesilen liste mini
     *  oynatıcı kutucuğunun 1 sn'lik Geri Al penceresi için saklanır. */
    fun stopDownloads() {
        viewModelScope.launch {
            // Yeni pencere: önceki döngüden kalan (geri alınmamış) kayıt geçersizdir.
            _stoppedForUndo.value = emptyList()
            _stoppedForUndo.value = downloadEngine.cancelPendingAll()
        }
    }

    /** Görev J — Geri Al: kesilen görevleri kuyruğa geri ekler. Çok hızlı
     *  dokunuşta cancelPendingAll henüz bitmemiş olabilir → kısa bekleme. */
    fun restoreStoppedDownloads() {
        viewModelScope.launch {
            val items = withTimeoutOrNull(250) { _stoppedForUndo.first { it.isNotEmpty() } }.orEmpty()
            if (items.isNotEmpty()) {
                downloadEngine.restorePending(items)
                _stoppedForUndo.value = emptyList()
            }
        }
    }

    fun deleteDownload(song: Song) {
        ioScope.launch {
            // REV10 B12 — silme yolu in-flight indirmeyi de KESER: dosya silinirken
            // indirme hâlâ yazıyorsa yarım dosya + "İndirildi" çipi çelişkisi doğar.
            // cancelPendingFor yalnız bu videoId'ye dokunur (başka görevler güvende).
            downloadEngine.cancelPendingFor(setOf(song.videoId))
            // REV9 B2 — "İndirileni Sil" TEK kaynak hattı: ses + thumb + cover
            // dosyaları ve DB işaretleri LibraryRepository.deleteDownloadedFiles
            // içinden temizlenir (eski kopya gövde kaldırıldı — kapak dosyaları
            // artık bu yolda da yetim bırakılmaz).
            libraryRepository.deleteDownloadedFiles(song.videoId)
        }
        closeOptions()
    }

    fun export(song: Song) {
        ioScope.launch {
            // REV10 A4/G5 — API<29'da WRITE_EXTERNAL_STORAGE runtime izni hiç
            // istenmediğinden "Cihaz Hafızasına Aktar" DAIMA başarısızdı (A raporu).
            // Legacy dal + manifest izni kaldırıldı; eski sürümlerde dürüst uyarı.
            if (android.os.Build.VERSION.SDK_INT < 29) {
                _toast.value = EXPORT_LEGACY_UNSUPPORTED_TOAST
                return@launch
            }
            val entity = libraryRepository.songById(song.videoId)
            val file = entity?.filePath?.let(::File)
            val ok = file != null && file.exists() &&
                exporter.export(file, song.artist, song.title).isSuccess
            _toast.value = if (ok) "Müzik klasörüne kopyalandı" else "Aktarma başarısız"
        }
        closeOptions()
    }

    fun share(song: Song) {
        // REV9 D3: Hi-Fi kaynaklı şarkıların id'leri şemalıdır (vk:/archive:)
        // — bu id'lerle YTM linki üretmek bozuk bağlantı verir ("watch?v=vk:audio:...").
        // Dürüst yol: link üretmeden kullanıcıyı uyar ve çık. closeOptions ŞART:
        // uygulama uyarısı Compose SnackbarHost'udur ve modal OptionsSheet'in
        // ARKASINDA kalır — sheet kapanmadan uyarı kullanıcıya görünmez.
        if (isHiFiSchemaId(song.videoId)) {
            closeOptions()
            _toast.value = HIFI_SHARE_BLOCKED_TOAST
            return
        }
        val link = "https://music.youtube.com/watch?v=${song.videoId}"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, link)
        }
        appContext.startActivity(
            Intent.createChooser(send, "Paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        closeOptions()
    }

    /** 3-nokta menüsü: beğeniyi anında çevirir (sheet açık kalır). */
    fun toggleLikeFromOptions(song: Song) {
        ioScope.launch { libraryRepository.toggleLike(song) }
    }

    // ——— Görev F2: sanatçı takip aksiyonları (3-nokta menü + oynatıcı) ———

    /** 3-nokta menü: sanatçıyı takip et / takipten çıkar (beğen satırı deseni —
     *  sheet açık kalır, satır metni reaktif döner). Kimlik YOKSA best-effort
     *  çözümleme denenir ([resolveArtistBrowseId] — REV11 E 2026-10-07); o da
     *  çıkmazsa sessiz çıkar (satır zaten gizli — isOptionsArtistFollowed = null). */
    fun toggleArtistFollow(song: Song) {
        ioScope.launch {
            val browseId = song.artistBrowseId?.trim().orEmpty()
                .ifEmpty { resolveArtistBrowseId(song.videoId, song.artist).orEmpty() }
            if (browseId.isEmpty()) return@launch
            val follows = runCatching { followRepository.followedAll.first() }
                .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal takip yazımına düşmez
                .getOrDefault(emptyList())
            if (follows.any { it.artistId == browseId }) {
                followRepository.unfollow(browseId)
                _toast.value = "«${song.artist}» takipten çıkarıldı"
            } else {
                requestArtistFollow(song, browseId)
            }
        }
    }

    /** Büyük oynatıcı: AKTİF şarkının sanatçısı için takip aç/kapa. Takipteyse
     *  (AD eşleşmesi) eşleşen kayıtların TÜMÜNÜ çıkarır — tuş, duyulan sanatçı
     *  adını tek kimlik olarak temsil eder; değilse yerel kitaplıktaki
     *  artistBrowseId ile ORTAK takip hattına girer (çakışma diyaloğu dahil).
     *  Kimlik hiç çıkmıyorsa StateFlow null ürettiğinden tuş gizlidir; bu
     *  bildirim yalnız yarış durumu güvenlik ağıdır. */
    fun toggleCurrentSongArtistFollow() {
        val np = playerConnection.nowPlaying.value ?: return
        val artist = np.artist.trim()
        if (artist.isEmpty()) return
        ioScope.launch {
            val follows = runCatching { followRepository.followedAll.first() }
                .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal takip yazımına düşmez
                .getOrDefault(emptyList())
            val matched = follows.filter { it.name.trim().equals(artist, ignoreCase = true) }
            if (matched.isNotEmpty()) {
                matched.forEach { followRepository.unfollow(it.artistId) }
                _toast.value = "«$artist» takipten çıkarıldı"
            } else {
                val direct = runCatching {
                    libraryRepository.songById(np.videoId)?.artistBrowseId
                }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal çözümlemeyi sürdürmez
                    .getOrNull()?.trim().orEmpty()
                val browseId = direct.ifEmpty {
                    resolveArtistBrowseId(np.videoId, artist).orEmpty()
                }
                if (browseId.isEmpty()) {
                    _toast.value = "Sanatçı kimliği bulunamadı"
                } else {
                    requestArtistFollow(
                        Song(
                            videoId = np.videoId,
                            title = np.title,
                            artist = np.artist,
                            thumbnail = np.thumbnail,
                            thumbnailHigh = np.thumbnailHigh,
                            localThumbPath = np.localThumbPath,
                            localCoverPath = np.localCoverPath,
                            artistBrowseId = browseId,
                        ),
                        browseId,
                    )
                }
            }
        }
    }

    /** ORTAK takip hattı: aynı İSİMDE başka takip kaydı (farklı artistId) varsa
     *  root'taki birleştirme diyaloğu açılır; yoksa direkt takip edilir
     *  (thumbnail = şarkı kapağı, name = şarkının sanatçısı). */
    private suspend fun requestArtistFollow(song: Song, browseId: String) {
        val name = song.artist.trim()
        if (name.isEmpty()) return
        val sameName = runCatching {
            followRepository.sameNameExisting(name, excludeId = browseId)
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal takip yazımına düşmez
            .getOrDefault(emptyList())
        if (sameName.isEmpty()) {
            followRepository.follow(browseId, name, followThumbOf(song))
            _toast.value = "«$name» takip edildi"
        } else {
            _followConflict.value = FollowConflict(
                artistId = browseId,
                name = name,
                thumbnail = followThumbOf(song),
                existing = sameName,
            )
        }
    }

    /** Görev F2 — birleştirme diyaloğu kararı: useNew=true → aynı adlı ESKİ
     *  kayıtlar unfollow edilip YENİ browseId'li TEK kayıt follow edilir
     *  (followedAt tazelenir); false → "Mevcutta Kal" (yeni kayıt eklenmez). */
    fun resolveFollowConflict(useNew: Boolean) {
        val conflict = _followConflict.value ?: return
        _followConflict.value = null
        if (!useNew) return
        ioScope.launch {
            conflict.existing.forEach { followRepository.unfollow(it.artistId) }
            followRepository.follow(conflict.artistId, conflict.name, conflict.thumbnail)
            _toast.value = "«${conflict.name}» tek kayıtta birleştirildi"
        }
    }

    /** Takip kaydına yazılacak kapak: yerel küçük kapak → yüksek çözünürlük →
     *  standart thumbnail (OptionsSheet başlık bloğu önceliğiyle uyumlu). */
    private fun followThumbOf(song: Song): String? =
        song.localThumbPath?.takeIf { it.isNotBlank() }
            ?: song.thumbnailHigh?.takeIf { it.isNotBlank() }
            ?: song.thumbnail.takeIf { it.isNotBlank() }

    /** 3-nokta menüsü: şarkının Hi-Fi versiyonunu Hi-Fi ekranında arar. */
    fun openHiFiForSong(song: Song) {
        com.ysiken.music.ui.hifi.HiFiPending.query = "${song.artist} ${song.title}"
    }

    /** 3-nokta menüsü: şarkıyı jam oturumu üzerinden karşıya öner. */
    fun shareViaJam(song: Song) {
        if (!com.ysiken.music.data.jam.JamAvailability.enabled) {
            closeOptions()
            _toast.value = "Jam bu sürümde devre dışı"
            return
        }
        // REV9 D3: şemalı (Hi-Fi) id → link üretme; jam host'u da BOŞUNA
        // başlatılmaz (kontrol host başlangıcından ÖNCE yapılır). closeOptions:
        // Snackbar modal sheet'in arkasında kalmasın (share() guard'ı ile aynı).
        if (isHiFiSchemaId(song.videoId)) {
            closeOptions()
            _toast.value = HIFI_SHARE_BLOCKED_TOAST
            return
        }
        if (jamController.state.value.role == JamController.Role.NONE) {
            jamController.startHostingInternet()
        }
        val jamLink = jamController.state.value.inviteLink ?: jamController.state.value.roomCode
        val songLink = "https://music.youtube.com/watch?v=${song.videoId}"
        // Kullanıcı kararı: paylaşımda YALIN linkler (metin/emoji yok).
        val text = "$songLink\n$jamLink"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        appContext.startActivity(
            Intent.createChooser(send, "Jam ile Paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        closeOptions()
    }

    /** 3-nokta menüsü: şarkıyı çal + otomatik radyo kuyruğunu anında doldur.
     *  Görev H: davranış birebir aynı; gövde ortak [startRadioPipeline] hattına
     *  taşındı (HomeViewModel/SearchViewModel aynı hattı paylaşır). */
    fun startRadio(song: Song) {
        // REV10 F4 — misafirde tohum çalması JamGate ile zaten düşüyor AMA radyo
        // hattı (radio fetch + addToQueue döngüsü) yine de KENDİ kuyruğuna parça
        // ekliyor + "Radyo kuyruğu dolduruldu" yanıltıcı toast basıyordu. Guard
        // hattın BAŞINA: misafirde radyo hiç başlamaz.
        if (jamController.state.value.role == JamController.Role.GUEST) {
            closeOptions()
            _toast.value = GUEST_PLAYBACK_BLOCKED_TOAST
            return
        }
        if (connectivityPolicy.isOfflineNow()) {
            appScope.launch {
                val radio = offlineRadioEngine.generateLocalRadio(song.videoId, setOf(song.videoId), 30)
                playerConnection.play(listOf(song) + radio, 0, "${song.title} Radyosu")
                _toast.value = if (radio.isNotEmpty()) "Çevrimdışı radyo kuyruğu dolduruldu (${radio.size} şarkı)" else "Çevrimdışı radyo için yeterli şarkı bulunamadı"
            }
        } else {
            startRadioPipeline(
                playerConnection = playerConnection,
                musicRepository = musicRepository,
                song = song,
                scope = appScope,
                feedbackRepository = feedbackRepository,
                offlineRadioEngine = offlineRadioEngine,
            ) { count ->
                _toast.value = if (count > 0) "Radyo kuyruğu dolduruldu ($count şarkı)" else "Radyo bulunamadı"
            }
        }
        closeOptions()
    }

    fun dislikeSong(song: Song) {
        feedbackRepository.blacklistSong(song.videoId)
        playerConnection.removeFromQueue(song.videoId)
        closeOptions()
        _toast.value = "\"${song.title}\" kara listeye eklendi, artık önerilmeyecek"
    }

    fun dislikeArtist(artist: String) {
        feedbackRepository.blacklistArtist(artist)
        closeOptions()
        _toast.value = "\"$artist\" kara listeye eklendi, artık önerilmeyecek"
    }


    /** "Playliste eklenen şarkı otomatik indirilir" kuralı — oynatıcı yolundaki
     *  (PlayerViewModel.addToPlaylist / createPlaylistAndAdd) desenin OptionsSheet
     *  ekleme yollarına uygulanışı. Halihazırda indirilmişse veya indirme
     *  kuyruğunda/çalışıyorsa tekrar kuyruğa eklenmez; REV10 D5: aynı müziğin
     *  Hi-Fi kopyası ([hasHiFiNeighborOnDisk]) diskteyse YTM videoId'si için de
     *  yeniden indirme KUYRUĞA ALINMAZ. */
    private suspend fun autoEnqueueDownloadIfMissing(song: Song) {
        val alreadyInFlight = downloadRepository.tasks.value.any { task ->
            task.videoId == song.videoId &&
                (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.RUNNING)
        }
        if (song.videoId in downloadedIds.value || alreadyInFlight) return
        val hiFiNeighborOnDisk = runCatching {
            hasHiFiNeighborOnDisk(
                candidates = libraryRepository.downloadedSongsOnce(),
                songTitle = song.title,
                songArtist = song.artist,
                songDurationSec = song.durationSec,
            )
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal indirme kuyruğuna düşmez
            .getOrDefault(false)
        if (hiFiNeighborOnDisk) {
            android.util.Log.i("AppViewModel", "autoEnqueue skip: Hi-Fi kopyası diskte (${song.videoId})")
            return
        }
        downloadRepository.enqueue(DownloadRequest(song))
    }

    fun addToNewPlaylist(song: Song, name: String) {
        ioScope.launch {
            val id = libraryRepository.createPlaylist(name)
            libraryRepository.addToPlaylist(id, song)
            // REV9 K-1 (F-1a): playlist oto-indirme VARSAYILAN olarak KAPALI —
            // "yeni playliste ekle" yolu da playlistin autoDownload değerine
            // BAKAR (taze okunur; Kotlin default false). Anahtar 3-nokta
            // menüden AÇILIRSA bu yol indirmeye devam eder. Anahtar okunamazsa
            // İNDİRMEZ (güvenli taraf).
            val autoDownload = runCatching {
                libraryRepository.playlists().first().firstOrNull { it.id == id }?.autoDownload
            }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal false fallback'ine/toast'a düşmez
                .getOrNull() ?: false
            if (autoDownload) {
                autoEnqueueDownloadIfMissing(song)
            }
            _toast.value = "\"$name\" listesine eklendi"
        }
        closeOptions()
    }

    fun addToExistingPlaylist(playlist: PlaylistEntity, song: Song) {
        ioScope.launch {
            libraryRepository.addToPlaylist(playlist.id, song)
            // Görev P: oto-indirme artık playlistin "Otomatik İndir" anahtarına
            // bağlı (3-nokta menü switch'i). Anahtarı TAZE oku — menüden az önce
            // kapatılmış olabileceği için gelen entity bayat kalabilir.
            val autoDownload = runCatching {
                libraryRepository.playlists().first().firstOrNull { it.id == playlist.id }?.autoDownload
                // REV9 K-1: anahtar okunamazsa İNDİRME (fallback false — eski
                // davranışın tersi; bayat entity değeri de kullanılmaz).
            }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal false fallback'ine/toast'a düşmez
                .getOrNull() ?: false
            if (autoDownload) {
                autoEnqueueDownloadIfMissing(song)
            }
            _toast.value = "\"${playlist.name}\" listesine eklendi"
        }
        closeOptions()
    }

    // ——— REV10 Görev C (K7): TOPLU listeye-ekleme ————————————————————————

    /** REV10 C — seçili şarkıları YENİ listeye ekler (seçim modu "Listeye Ekle"
     *  → "Yeni liste adı" yolu). Oto-indirme kararı [bulkAddInternal]'da. */
    fun bulkAddToNewPlaylist(name: String, songs: List<Song>) {
        if (songs.isEmpty()) return
        ioScope.launch {
            val id = libraryRepository.createPlaylist(name)
            bulkAddInternal(id, name.trim(), songs)
        }
    }

    /** REV10 C — seçili şarkıları MEVCUT listeye ekler. 3-nokta OptionsSheet
     *  yoluna DOKUNMAZ (K9 — OptionsSheet tekil kalır). */
    fun bulkAddToExistingPlaylist(playlist: PlaylistEntity, songs: List<Song>) {
        if (songs.isEmpty()) return
        ioScope.launch {
            bulkAddInternal(playlist.id, playlist.name, songs)
        }
    }

    /** REV10 C (K7) — toplu ekleme ORTAK gövdesi: playlist autoDownload anahtarı
     *  DÖNGÜ DIŞINDA TEK okunur; eksikler TEK tasks-downloads taramasıyla toptan
     *  kuyruğa alınır. (Tekil addToExistingPlaylist'in şarkı-başına
     *  tasks.value.any taraması toplu yolda N² davranırdı — C raporu §4.3-1.)
     *  Hi-Fi komşu guard'ı ([hasHiFiNeighborOnDisk]) aynı korumacılıkla korunur:
     *  aday satırlar da TEK kez çekilir (D5 sözleşmesi değişmez). */
    private suspend fun bulkAddInternal(playlistId: Long, playlistName: String, songs: List<Song>) {
        libraryRepository.addToPlaylistBatch(playlistId, songs)
        val autoDownload = runCatching {
            libraryRepository.playlists().first().firstOrNull { it.id == playlistId }?.autoDownload
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal toplu indirmeye düşmez
            .getOrNull() ?: false
        if (autoDownload) {
            // K7 — şarkı-başına tarama YOK: kuyrukta/aktif kümesi + indirilen
            // satırlar BİR KEZ okunur, döngü yalnız küme-üyelik sorgular.
            val inFlight = downloadRepository.tasks.value
                .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }
                .map { it.videoId }
                .toSet()
            val downloadedRows = runCatching { libraryRepository.downloadedSongsOnce() }
                .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal toplu indirmeye düşmez
                .getOrDefault(emptyList())
            val downloadedNow = downloadedRows.map { it.videoId }.toSet()
            songs.forEach { song ->
                if (song.videoId in downloadedNow || song.videoId in inFlight) return@forEach
                val hiFiNeighborOnDisk = runCatching {
                    hasHiFiNeighborOnDisk(
                        candidates = downloadedRows,
                        songTitle = song.title,
                        songArtist = song.artist,
                        songDurationSec = song.durationSec,
                    )
                }.getOrDefault(false)
                if (!hiFiNeighborOnDisk) {
                    downloadRepository.enqueue(DownloadRequest(song))
                } else {
                    android.util.Log.i("AppViewModel", "bulkAdd skip: Hi-Fi kopyası diskte (${song.videoId})")
                }
            }
        }
        _toast.value = "\"$playlistName\" listesine ${songs.size} şarkı eklendi"
    }

    // ——— Görev R2: playlistten çıkarma + koşullu disk temizliği ————————————

    // REV9 Görev 7 (2026-10-06): `_playlistRemovalInfo`/`PlaylistRemovalInfo`
    // ölü state SİLİNDİ — R1 arayüzü Geri Al kutusunu EKRAN-YEREL state ile
    // yönettiğinden bu akışın tüketiciyi yoktu (REV8 F raporu K1/F3-3). Undo
    // yığını (B3/B4) ve pencere mantığı AYNEN korunur.

    /** Çıkarılan şarkıların undo yığını (en son çıkarılan EN ÜSTTE). ioScope
     *  iş parçacıkları ile ana iş parçacığı karıştığından tüm ekleme/çıkarma
     *  monitör kilidi altında yapılır (ArrayDeque thread-safe değildir). */
    private val undoStack = ArrayDeque<RemovedPlaylistEntry>()

    /** REV9 B3 — çıkarma/geri-koyma DB işleri TEK sıralı hat: hızlı Geri Al'da
     *  "geri-koyma, çıkarma-silmesinden önce koşar" ters-sırası imkânsız (FIFO).
     *  Yığın itmesi ayrıca çağrı anında SENKRON yapılır (aşağıda) — DB işleri
     *  bitmeden gelen undo artık boş yığınla sessiz no-op OLAMAZ. SupervisorJob:
     *  tek bir DB hatası hattı kalıcı olarak iptal ETMESİN. */
    private val playlistOps =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** REV9 B4 — ertelenmiş disk-silme job'ları (videoId → job). Çıkarma anında
     *  dosya ARTIK silinmez: pencere içinde Geri Al job'ı İPTAL eder → dosya
     *  YERİNDE kalır, yeniden indirme YOK; pencere undo'suz kapanırsa (undo
     *  gelmez ya da ekran dispose olur) job tetiklenir ve dosya tek kaynaktan
     *  (deleteDownloadedFiles) temizlenir. */
    private val pendingDiskDeletes = ConcurrentHashMap<String, Job>()

    /** Playlistten şarkı çıkarır + R2 disk kuralı (REV9 B4/K2 güncel sözleşme):
     *  dosya silme kararı çıkarmada VERİLİR ama UYGULAMASI undo penceresine
     *  ERTELENİR (iptal-edilebilir job). "Geçmiş hariç" kuralı: sayım yalnız
     *  playlist_songs tablosuna bakar ([LibraryRepository.playlistCountOfSong])
     *  — Geçmiş/Beğenilenler/Sesle Bulunanlar songs-tablosu görünümleri
     *  olduğundan yapısal olarak kapsam dışındadırlar (PlaylistCleanupRule.kt
     *  belgesiyle aynı sözleşme). K2 köprüsü: aynı normalize-anahtarlı başka
     *  downloaded=1 satırı varsa dosya ortaktır → silinmez. */
    fun removeSongFromPlaylist(playlistId: Long, song: Song) {
        // REV9 B3 — yığın itmesi İLK iş: çağrı anında, senkron. DB işleri
        // bitmeden gelen hızlı "Geri Al" boş yığınla sessiz no-op olamaz.
        // REV10 C (K3): tekil olay → YENİ batchId (batch TEK giriştir).
        val batchId = newRemovalBatchId()
        synchronized(undoStack) {
            undoStack.addLast(RemovedPlaylistEntry(playlistId, song, diskDeleteScheduled = false, batchId = batchId))
        }
        playlistOps.launch {
            removeSongInternal(playlistId, song, batchId)
        }
    }

    /** REV10 C (K3) — TOPLU playlistten-çıkarma: her şarkı için removeSongFromPlaylist
     *  gövde mantığı ([removeSongInternal]: DAO çıkar + playlistCountOfSong +
     *  K2 hasSameTrackDuplicate + shouldDeleteDownloadedFile) döngüde koşar ama
     *  undo yığınına TÜM girişler AYNI batchId ile itilir → penceredeki ↶ "son
     *  olayı geri al" grubun TAMAMINI tek dokunuşta geri koyar (kapsül "n şarkı
     *  çıkarıldı" sayacıyla çelişki biter). Disk silme zaten B4 penceresine
     *  ertelenir — kural toplu yolda AYNEN geçerlidir. */
    fun bulkRemoveFromPlaylist(playlistId: Long, songs: List<Song>) {
        if (songs.isEmpty()) return
        val batchId = newRemovalBatchId()
        synchronized(undoStack) {
            songs.forEach { song ->
                undoStack.addLast(RemovedPlaylistEntry(playlistId, song, diskDeleteScheduled = false, batchId = batchId))
            }
        }
        playlistOps.launch {
            songs.forEach { song -> removeSongInternal(playlistId, song, batchId) }
        }
    }

    /** REV9 B3 — çıkarma gövdesi (tekil + toplu ORTAK hat): DAO'dan çıkar, disk
     *  kuralını hesaplar, yığın girişini tazeler; gerekirse pencereye ertelenmiş
     *  silme planlar. playlistOps (tek-paralel FIFO hattı) ÜZERİNDEN çağrılır. */
    private suspend fun removeSongInternal(playlistId: Long, song: Song, batchId: Long) {
        val oldPos = libraryRepository.removeSongFromPlaylistDense(playlistId, song.videoId)
        val entity = libraryRepository.songById(song.videoId)
        val otherCount = libraryRepository.playlistCountOfSong(song.videoId, playlistId)
        // REV9 K2 köprüsü: anahtar eşleştirme KOTLIN'de (indirilen satırlar
        // DAO'dan çekilir; SQL'de normalize OLMAZ). Korumacı yön: sorgu
        // hatasında kopya VAR sayılır → dosya SİLİNMEZ (aşırı-tutma güvenli taraf).
        val hasSameTrackDuplicate = runCatching {
            libraryRepository.downloadedSongsOnce().any { other ->
                other.videoId != song.videoId && isSameTrackKey(
                    titleA = other.title,
                    artistA = other.artist,
                    durationSecA = other.durationSec,
                    titleB = entity?.title ?: song.title,
                    artistB = entity?.artist ?: song.artist,
                    durationSecB = entity?.durationSec ?: song.durationSec,
                )
            }
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal silme planlamasına düşmez
            .getOrDefault(true)
        val deleteFile = shouldDeleteDownloadedFile(
            otherCount,
            downloaded = entity?.downloaded == true,
            hasSameTrackDuplicate = hasSameTrackDuplicate,
        )
        synchronized(undoStack) {
            // Giriş undo ile çoktan düşmüşse (hızlı Geri Al) silme planlanmaz
            // → dosya yerinde kalır, restore güvenli.
            val index = findPlaylistRemovalEntryIndex(undoStack, playlistId, song.videoId, batchId)
            if (index < 0) return@synchronized
            undoStack[index] = undoStack[index].copy(diskDeleteScheduled = deleteFile, position = oldPos)
            if (deleteFile) scheduleDiskDelete(song.videoId)
        }
    }

    /** REV9 B4 — iptal-edilebilir pencere job'ı (app-lifetime scope). İlk
     *  delay(REMOVAL_UNDO_WINDOW_MS) iptal edilebilir: Geri Al job'ı cancel
     *  eder → silme HİÇ çalışmaz, dosya yerinde kalır. Delay dolduktan sonra
     *  silme artık kesindir; ilgili yığın girişleri düşer (REV9 F3 — silinmiş
     *  dosyanın girişi sonraki "Geri Al (tümü)"nde sürpriz restore yapamaz). */
    private fun scheduleDiskDelete(videoId: String) {
        pendingDiskDeletes.remove(videoId)?.cancel()
        pendingDiskDeletes[videoId] = appScope.launch {
            delay(REMOVAL_UNDO_WINDOW_MS)
            // Pencere doldu → job artık iptal edilemez; map'ten düş (undo bu
            // job'ı bulamasın) ve silmeyi tek kaynaktan uygula.
            pendingDiskDeletes.remove(videoId)
            if (!isActive) return@launch
            // Y9 — karar UYGULAMA ANINDA yeniden doğrulanır: şarkı başka bir listeye eklenmiş mi?
            if (libraryRepository.playlistCountOfSong(videoId, excludePlaylistId = -1L) > 0) return@launch
            // REV10 B12 — pencere boyunca bu şarkı için indirme başlatılmışsa
            // silmeden ÖNCE kes (yarım-dosya çelişkisi; deleteDownload ile aynı).
            downloadEngine.cancelPendingFor(setOf(videoId))
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                libraryRepository.deleteDownloadedFiles(videoId)
            }
            synchronized(undoStack) {
                undoStack.removeAll { it.song.videoId == videoId && it.diskDeleteScheduled }
            }
        }
    }

    private fun cancelScheduledDiskDelete(videoId: String) {
        pendingDiskDeletes.remove(videoId)?.cancel()
    }

    /** Tümünü geri al: BU playliste ait TÜM yığın girişlerini listeye geri koyar
     *  (appendSongToPlaylist — addToPlaylist hattı). REV9 B4: ertelenmiş disk
     *  silmeleri İPTAL edilir — dosya zaten yerinde olduğundan YENİDEN İNDİRME
     *  YAPILMAZ (eski "undo'da otomatik yeniden-indirme" davranışı kaldırıldı;
     *  autoDownload anahtarı baypası ve metreli-ağ yan etkisi böylece biter).
     *  REV10 C: geri koyulan giriş sayısı döner (ekran pencere sayacı için). */
    fun undoLastPlaylistRemoval(playlistId: Long): Int {
        val entries = synchronized(undoStack) {
            val popped = popAllFor(undoStack, playlistId)
            popped.filter { it.diskDeleteScheduled }.forEach { cancelScheduledDiskDelete(it.song.videoId) }
            popped
        }
        if (entries.isEmpty()) return 0
        playlistOps.launch {
            playlistRemovalRestoreOrder(entries).forEach { entry ->
                libraryRepository.restoreSongToPlaylist(entry.playlistId, entry.song, entry.position)
            }
        }
        return entries.size
    }

    /** Tekil geri al (REV10 C / K3 ile batch-bilinçli): yığının EN ÜSTTEKİ girişi
     *  BU playliste aitse O girişin batchId'sine ait TÜM girişleri geri koyar —
     *  tekil olayda bu TEK giriştir (eski popSingleLastFor sözleşmesi birebir
     *  korunur), toplu çıkarmada batch'in BÜTÜNÜdür. Ertelenmiş silmeler aynı
     *  şekilde İPTAL edilir; üstteki giriş başka playliste aitse hiçbir şey
     *  yapılmaz. Geri koyulan giriş sayısı döner (0 = no-op). */
    fun undoSingleLastPlaylistRemoval(playlistId: Long): Int {
        val entries = synchronized(undoStack) {
            val popped = popBatchOfLastFor(undoStack, playlistId)
            popped.filter { it.diskDeleteScheduled }.forEach { cancelScheduledDiskDelete(it.song.videoId) }
            popped
        }
        if (entries.isEmpty()) return 0
        playlistOps.launch {
            playlistRemovalRestoreOrder(entries).forEach { entry ->
                libraryRepository.restoreSongToPlaylist(entry.playlistId, entry.song, entry.position)
            }
        }
        return entries.size
    }

    /** REV9 F3 — pencere kapandı (undo GELMEDİ): bu playlistin bekleyen yığın
     *  girişlerini düşür. Kapanmış pencerenin çıkarımları sonraki "Geri Al
     *  (tümü)"nde sürpriz olarak geri GELMEZ. Ertelenmiş silme job'larına
     *  DOKUNULMAZ — undo gelmediği için disk silmesi pencere kapanışında
     *  gerçekleşir (B4 sözleşmesi). PlaylistDetailScreen, pencere
     *  zamanlayıcısı dolduğunda VE ekran dispose olduğunda çağırır. */
    fun discardPlaylistRemovalWindow(playlistId: Long) {
        synchronized(undoStack) { popAllFor(undoStack, playlistId) }
    }

    fun consumeToast() { _toast.value = null }

    override fun onCleared() {
        super.onCleared()
        ioScope.cancel()
        playlistOps.cancel()
    }
}

internal fun findPlaylistRemovalEntryIndex(
    stack: ArrayDeque<RemovedPlaylistEntry>,
    playlistId: Long,
    videoId: String,
    batchId: Long,
): Int = stack.indexOfLast {
    it.playlistId == playlistId && it.song.videoId == videoId && it.batchId == batchId
}

internal fun playlistRemovalRestoreOrder(
    entries: List<RemovedPlaylistEntry>,
): List<RemovedPlaylistEntry> = entries.asReversed()

/** Görev F2 — aynı-isim takip çakışması: yeni takip isteği, aynı ADLA mevcut
 *  kayıt(lar)la çakışınca root'taki ArtistFollowConflictDialog BU durumu
 *  toplar (kayıt listesi: küçük kapak + ad + takip tarihi). */
@androidx.compose.runtime.Immutable
data class FollowConflict(
    val artistId: String,
    val name: String,
    val thumbnail: String?,
    val existing: List<FollowedArtistEntity>,
)

/** REV9 D3 — Paylaş/Jam link guard'ı: şemalı kaynak kimlikleriyle YTM linki
 *  üretmek bozuk bağlantı verir. YTM videoId'leri ':' içermez. Top-level
 *  internal: saf JUnit test edilebilir (HiFiShareLinkGuardTest). */
internal fun isHiFiSchemaId(videoId: String): Boolean = ':' in videoId

/** REV9 D3 — guard tetiklendiğinde gösterilen dürüst uyarı (Toast). */
internal const val HIFI_SHARE_BLOCKED_TOAST = "HD Ses kaynaklı şarkılar linkle paylaşılamaz"

/** REV10 F4 — misafir çalma/kuyruk isteği guard'a takıldığında gösterilen
 *  dürüst uyarı: kuyruk host yansımasıdır, çalma listesini host yönetir. */
internal const val GUEST_PLAYBACK_BLOCKED_TOAST = "Misafir modunda çalma listesini host yönetir"

/** REV10 A4/G5 — API<29'da dışa aktarma (MediaStore RELATIVE_PATH yok +
 *  runtime izin akışı hiç kurulmadı) dürüst uyarıyla kapanır. */
internal const val EXPORT_LEGACY_UNSUPPORTED_TOAST = "Dışa aktarma Android 10 ve üzerinde destekleniyor"

/** Görev H — Keşfet/arama radyo tohumlama ORTAK HATTI:
 *  dokunulan şarkı TEK başına kuyruğa kurulur (PlayerConnection.play(listOf(song)) →
 *  "play() called with 1 songs" log'u kanıtı), benzer şarkılar radio(videoId) ile
 *  arka planda kuyruğa eklenir. Tohum ŞARKI'dır (Innertube `next` + RDAMVM$videoId) —
 *  arama kelimesi/raf listesi kuyruğa ASLA girmez. Radyo boş dönerse (ağ hatası)
 *  tek şarkı kuyrukta kalır (fallback: mevcut davranış).
 *
 *  Kullananlar: AppViewModel.startRadio (3-nokta menü), HomeViewModel.startRadio
 *  (Keşfet rafları), SearchViewModel.startRadio (arama sonuç satırları).
 *
 *  Kanıt (lead logcat planı): `adb logcat -d | grep -iE "RadioSeed|play\(\) called"` →
 *  "RadioSeed: seed=<videoId> radioAdded=<adet>". */
internal fun startRadioPipeline(
    playerConnection: PlayerConnection,
    musicRepository: com.ysiken.music.domain.repository.MusicRepository,
    song: Song,
    scope: CoroutineScope,
    feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository? = null,
    offlineRadioEngine: com.ysiken.music.core.player.OfflineRadioEngine? = null,
    onLoaded: (Int) -> Unit = {},
) {
    if (com.ysiken.music.data.jam.JamGate.guestLock) {
        playerConnection.play(listOf(song))
        return
    }
    playerConnection.play(listOf(song))
    scope.launch {
        var radio = runCatching {
            kotlinx.coroutines.withContext(Dispatchers.IO) { musicRepository.radio(song.videoId) }
        }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal kuyruğa eklemeye düşmez
            .getOrDefault(emptyList())

        if (radio.isEmpty() && offlineRadioEngine != null) {
            radio = offlineRadioEngine.generateLocalRadio(song.videoId, setOf(song.videoId), 15)
        }

        val filtered = radio.filter { item ->
            item.videoId != song.videoId &&
                (feedbackRepository == null || !feedbackRepository.isBlacklisted(item.videoId, item.artist)) &&
                (feedbackRepository == null || !feedbackRepository.isHighSkipRatio(item.videoId, item.artist))
        }
        if (filtered.isNotEmpty()) {
            playerConnection.addAllToQueue(filtered)
        }
        android.util.Log.i("RadioSeed", "seed=${song.videoId} radioAdded=${filtered.size}")
        onLoaded(filtered.size)
    }
}
