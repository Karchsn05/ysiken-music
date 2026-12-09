package com.ysiken.music.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.common.toSongEntity
import com.ysiken.music.core.database.PlaylistCoverSongTuple
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.local.DeviceAudioRepository
import com.ysiken.music.data.downloader.AudioTagger
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.ui.toggleSelectionId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    val playerConnection: PlayerConnection,
    val downloadRepository: DownloadRepository,
    // REV10 B12 — İndirilenler silme yolu in-flight indirmeyi keser (cancel).
    private val downloadEngine: com.ysiken.music.data.downloader.DownloadEngine,
    private val tagger: AudioTagger,
    private val exporter: com.ysiken.music.data.downloader.StorageExporter,
    private val playlistImporter: com.ysiken.music.data.importer.PlaylistImporter,
    private val recognitionHistoryRepository: com.ysiken.music.data.recognition.RecognitionHistoryRepository,
    private val followRepository: com.ysiken.music.data.follow.FollowRepository,
    private val smartDownloadManager: com.ysiken.music.data.downloader.SmartDownloadManager,
    private val deviceAudioRepository: DeviceAudioRepository,
    @com.ysiken.music.di.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope,
) : ViewModel() {

    private val _deviceAudioState =
        MutableStateFlow<DeviceAudioLibraryState>(DeviceAudioLibraryState.PermissionRequired)
    val deviceAudioState: StateFlow<DeviceAudioLibraryState> = _deviceAudioState.asStateFlow()
    private var deviceAudioObserverJob: Job? = null
    private var deviceAudioQueryJob: Job? = null
    private var deviceAudioPermissionDenied = false

    fun startDeviceAudio() {
        if (!deviceAudioRepository.hasReadPermission()) {
            _deviceAudioState.value = if (deviceAudioPermissionDenied) {
                DeviceAudioLibraryState.PermissionDenied
            } else {
                DeviceAudioLibraryState.PermissionRequired
            }
            return
        }
        deviceAudioPermissionDenied = false
        if (deviceAudioObserverJob?.isActive == true) {
            queryDeviceAudio()
            return
        }
        deviceAudioObserverJob = viewModelScope.launch {
            try {
                deviceAudioRepository.observeChanges().collect {
                    queryDeviceAudio()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                deviceAudioPermissionDenied = true
                _deviceAudioState.value = DeviceAudioLibraryState.PermissionDenied
            } catch (_: Exception) {
                _deviceAudioState.value = DeviceAudioLibraryState.Error
            }
        }
    }

    private fun queryDeviceAudio() {
        deviceAudioQueryJob?.cancel()
        deviceAudioQueryJob = viewModelScope.launch {
            if (!deviceAudioRepository.hasReadPermission()) {
                _deviceAudioState.value = if (deviceAudioPermissionDenied) {
                    DeviceAudioLibraryState.PermissionDenied
                } else {
                    DeviceAudioLibraryState.PermissionRequired
                }
                return@launch
            }
            _deviceAudioState.value = deviceAudioStateFor(
                hasPermission = true,
                permissionDenied = false,
                tracks = emptyList(),
                loading = true,
            )
            _deviceAudioState.value = try {
                val tracks = deviceAudioRepository.queryTracks()
                deviceAudioStateFor(hasPermission = true, permissionDenied = false, tracks = tracks)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                deviceAudioPermissionDenied = true
                DeviceAudioLibraryState.PermissionDenied
            } catch (_: Exception) {
                deviceAudioStateFor(
                    hasPermission = true,
                    permissionDenied = false,
                    tracks = emptyList(),
                    queryFailed = true,
                )
            }
        }
    }

    fun onDeviceAudioPermissionResult(granted: Boolean) {
        deviceAudioPermissionDenied = !granted
        if (granted) startDeviceAudio() else {
            deviceAudioObserverJob?.cancel()
            deviceAudioObserverJob = null
            _deviceAudioState.value = DeviceAudioLibraryState.PermissionDenied
        }
    }

    fun deviceAudioPermissionName(): String = deviceAudioRepository.permissionName()

    fun stopDeviceAudio() {
        deviceAudioObserverJob?.cancel()
        deviceAudioObserverJob = null
        deviceAudioQueryJob?.cancel()
        deviceAudioQueryJob = null
    }

    val importProgress: StateFlow<com.ysiken.music.data.importer.ImportProgress> =
        playlistImporter.progress

    fun startImport(url: String) = playlistImporter.start(url)

    fun resetImport() = playlistImporter.reset()

    // REV9 L-6: _pendingDeletions ölü undo iskeleti SİLİNDİ — hiçbir kod sete
    // ekleme yapmıyordu (B6/F7 bulgusu); commitDelete anında kalıcı siler.
    // B2 ile silme gövdesi tek kaynağa (LibraryRepository.deleteDownloadedFiles)
    // inceltildi; İndirilenler ekranındaki X GERİ ALISIZ kalıcı silmedir.

    val downloadedCount: StateFlow<Int> =
        libraryRepository.downloadedCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val totalBytes: StateFlow<Long> =
        libraryRepository.totalDownloadedBytes().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val playlists: StateFlow<List<PlaylistEntity>> =
        libraryRepository.playlists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // FAZ 2 — P99 64.27 ms jank fix: UI Main thread File.exists() yerine asenkron önbelleklenmiş State
    val existingCoverPaths: StateFlow<Set<String>> = playlists
        .map { list ->
            withContext(Dispatchers.IO) {
                list.mapNotNull { it.customCoverPath?.takeIf { p -> p.isNotBlank() } }
                    .filter { p -> p.startsWith("content://") || runCatching { java.io.File(p).exists() }.getOrDefault(false) }
                    .toSet()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val playlistCoverPreviews: StateFlow<Map<Long, ImmutableList<Any?>>> =
        playlistCoverPreviewFlow(libraryRepository.playlistCoverSongTuples())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    // ═══ REV11 Görev B — uzun liste performansı (SAYFALAMA) ═══════════════════
    // Kullanıcı: "440 şarkılı geçmişi kaydırmak dps droplara sebep oluyor;
    // ekranda görünmeyen uzak parçalar listeye anında katılmasın, kaydırdıkça
    // gelsin." Üç büyük özel liste artık PENCERE-PENCERE beslenir: DAO'dan
    // LIMIT'li akış okunur, kaydırma sonuna yaklaşılınca pencere 60'ar BÜYÜR
    // (tetik SpecialListView'de: snapshotFlow visibleItemsInfo — SearchScreen
    // emsali). Limitsiz eski akışlar (playHistory/likedAll/downloadedSongs
    // StateFlow'ları) KALDIRILDI: 450 satırlık listenin tamamı artık belleğe
    // girmez, her DB değişimi yalnız pencereyi yeniden yayar. Uzak sayfa
    // boşaltma (unload) yapılmadı — scroll-anchor/anahtar karmaşası, kazancı
    // ölçülmeden göze alınmaz (dürüst not: B_RAPOR.md).

    companion object {
        /** İlk pencere ve her büyümede eklenen satır (Görev B: 60-80 bandı). */
        const val PAGE_SIZE = 60
        const val PAGE_STEP = 60
    }

    // — Geçmiş —
    private val historyLimit = MutableStateFlow(PAGE_SIZE)

    /** Kaskad kilidi (SearchScreen `!loading` emsali): tetik her kaydırma
     *  karesinde tekrar vurabilir; yeni liste gelmeden ikinci büyütme İSTENMEZ —
     *  aksi halde limit fling sırasında 60→120→180→… diye zincirlenip her
     *  adımda tam pencere yeniden sorgulanır (fling üzerinde ölçülmüş kusur). */
    @Volatile private var historyPending = false

    /** Görünen pencere: en yeni PAGE_SIZE satır; kaydırdıkça sonsuz büyür, canlıdır
     *  (Room Flow: çalma kaydı pencereyi yeniden yayar — eski davranış korunur). */
    val historyWindow: StateFlow<List<SongEntity>> = historyLimit
        .flatMapLatest { limit ->
            libraryRepository.playHistoryWindow(limit)
                .onEach { _ ->
                    historyPending = false
                }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /** Gerçek toplam — başlık sayacı pencere boyundan bağımsız sınırsız ve doğru kalır. */
    val historyTotal: StateFlow<Int> =
        libraryRepository.playHistoryCount().stateIn(viewModelScope, SharingStarted.Lazily, 0)

    fun requestMoreHistory() {
        if (historyPending) return
        val total = historyTotal.value
        if (total > 0 && historyWindow.value.size >= total) return
        historyPending = true
        historyLimit.value += PAGE_STEP
    }

    // — Beğenilenler —
    private val likedLimit = MutableStateFlow(PAGE_SIZE)
    @Volatile private var likedPending = false

    val likedWindow: StateFlow<List<SongEntity>> = likedLimit
        .flatMapLatest { limit ->
            libraryRepository.likedWindow(limit)
                .onEach { _ ->
                    likedPending = false
                }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val likedTotal: StateFlow<Int> =
        libraryRepository.likedCount().stateIn(viewModelScope, SharingStarted.Lazily, 0)

    fun requestMoreLiked() {
        if (likedPending) return
        if (likedWindow.value.size >= likedTotal.value) return
        likedPending = true
        likedLimit.value += PAGE_STEP
    }

    // — İndirilenler (görünür satırlar: hidden = 0 ve henüz silinme aşamasında beklemeyenler) —
    private val downloadsLimit = MutableStateFlow(PAGE_SIZE)
    @Volatile private var downloadsPending = false
    private val pendingRemovalIds = MutableStateFlow<Set<String>>(emptySet())
    private val downloadedVisibleCount = libraryRepository.downloadedVisibleCount()
        .stateIn(viewModelScope, SharingStarted.Lazily, 0)

    val downloadsWindow: StateFlow<List<SongEntity>> = downloadsLimit
        .flatMapLatest { limit ->
            libraryRepository.downloadedWindow(limit)
                .onEach { _ ->
                    downloadsPending = false
                }
        }
        .combine(pendingRemovalIds) { list, pending ->
            if (pending.isEmpty()) list else list.filter { it.videoId !in pending }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloadsTotal: StateFlow<Int> =
        downloadedVisibleCount
            .combine(pendingRemovalIds) { count, pending ->
                (count - pending.size).coerceAtLeast(0)
            }
            .stateIn(viewModelScope, SharingStarted.Lazily, 0)

    fun requestMoreDownloads() {
        if (downloadsPending) return
        if (downloadsWindow.value.size >= downloadsTotal.value) return
        downloadsPending = true
        downloadsLimit.value += PAGE_STEP
    }

    // — Görev D arama: tam-eşleşme SNAPSHOT'ları —
    // Arama modunda pencere YETMEZ: eşleşme TÜM veri kümesinde aranmalıdır
    // (eski davranış). Arama aktifken tam okuma snapshot'ı canlı tutulur
    // (arama modu geçicidir; kaydırma yolu üzerinde değildir), mod
    // kapanınca bırakılır. Eşleşme Kotlin matchesQuery ile yapılır — SQL LIKE
    // değil (Türkçe/Unicode case farklarındaLIKE sessiz yanlış negatives üretir).
    data class LibrarySearchSnapshots(
        val history: List<SongEntity>? = null,
        val liked: List<SongEntity>? = null,
        val downloads: List<SongEntity>? = null,
    )

    private val _searchSnapshots = MutableStateFlow(LibrarySearchSnapshots())
    val searchSnapshots: StateFlow<LibrarySearchSnapshots> = _searchSnapshots.asStateFlow()

    private val historySearchActive = MutableStateFlow(false)
    private val likedSearchActive = MutableStateFlow(false)
    private val downloadsSearchActive = MutableStateFlow(false)
    private val historySnapshotGeneration = MutableStateFlow(0L)
    private val likedSnapshotGeneration = MutableStateFlow(0L)
    private val downloadsSnapshotGeneration = MutableStateFlow(0L)

    private var historySnapshotJob: Job? = null
    private var likedSnapshotJob: Job? = null
    private var downloadsSnapshotJob: Job? = null

    private fun setSearchSnapshot(
        active: Boolean,
        flag: MutableStateFlow<Boolean>,
        generation: MutableStateFlow<Long>,
        currentJob: Job?,
        fetch: () -> kotlinx.coroutines.flow.Flow<List<SongEntity>>,
        update: (LibrarySearchSnapshots, List<SongEntity>?) -> LibrarySearchSnapshots,
    ): Job? {
        currentJob?.cancel()
        val requestGeneration = generation.value + 1
        generation.value = requestGeneration
        flag.value = active
        if (!active) {
            _searchSnapshots.value = update(_searchSnapshots.value, null)
            return null
        }
        _searchSnapshots.value = update(_searchSnapshots.value, null)
        return viewModelScope.launch {
            fetch().collect { snapshot ->
                if (shouldApplyLibrarySearchSnapshot(flag.value, requestGeneration, generation.value)) {
                    _searchSnapshots.value = update(_searchSnapshots.value, snapshot)
                }
            }
        }
    }

    fun setHistorySearch(active: Boolean) {
        historySnapshotJob = setSearchSnapshot(
            active, historySearchActive, historySnapshotGeneration, historySnapshotJob,
            libraryRepository::playHistoryAll,
        ) { s, v -> s.copy(history = v) }
    }

    fun setLikedSearch(active: Boolean) {
        likedSnapshotJob = setSearchSnapshot(
            active, likedSearchActive, likedSnapshotGeneration, likedSnapshotJob,
            libraryRepository::likedAll,
        ) { s, v -> s.copy(liked = v) }
    }

    fun setDownloadsSearch(active: Boolean) {
        downloadsSnapshotJob = setSearchSnapshot(
            active, downloadsSearchActive, downloadsSnapshotGeneration, downloadsSnapshotJob,
            { libraryRepository.downloadedFilesIncludingHidden().map { rows -> rows.filter { !it.hidden } } },
        ) { s, v -> s.copy(downloads = v) }
    }

    // --- Görev K: "Sesle Bulunanlar" (yüzen baloncuk tanımaları) ---

    /** Özel liste: Sesle Bulunanlar — tanınan HER şarkı; en yeni üstte. */
    val recognitionSongs: StateFlow<List<SongEntity>> =
        recognitionHistoryRepository.all
            .map { list -> list.map { it.toSongEntity() }.distinctBy { it.videoId } }
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recognitionCount: StateFlow<Int> =
        recognitionHistoryRepository.count.stateIn(viewModelScope, SharingStarted.Lazily, 0)

    // --- Kitaplık içi doğrudan şarkı araması (MADDE 4) ---
    private val _librarySongResults = MutableStateFlow<List<LibrarySongMatch>>(emptyList())
    val librarySongResults: StateFlow<List<LibrarySongMatch>> = _librarySongResults.asStateFlow()

    private var librarySearchJob: Job? = null

    fun onLibrarySearchQueryChange(query: String) {
        val trimmed = query.trim()
        librarySearchJob?.cancel()
        if (trimmed.isEmpty()) {
            _librarySongResults.value = emptyList()
            return
        }
        librarySearchJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(120L)
            val songs = libraryRepository.searchLocalSongs(trimmed, limit = 60)
            val videoIds = songs.map { it.videoId }
            val playlistMap = if (videoIds.isNotEmpty()) {
                libraryRepository.playlistNamesForVideoIds(videoIds)
            } else {
                emptyMap()
            }
            val recognizedIds = recognitionSongs.value.map { it.videoId }.toSet()

            val matches = songs.map { song ->
                val locs = mutableListOf<String>()
                if (song.downloaded) locs.add("İndirilenler")
                if (song.liked) locs.add("Beğenilenler")
                if (song.playSource == "shazam" || song.videoId in recognizedIds) locs.add("Sesle Bulunanlar")
                val userPls = playlistMap[song.videoId].orEmpty()
                locs.addAll(userPls)
                if (locs.isEmpty() && song.lastPlayedAt != null) locs.add("Geçmiş")
                if (locs.isEmpty()) locs.add("Kitaplık")

                LibrarySongMatch(
                    song = song,
                    locationsText = locs.joinToString(" • "),
                )
            }.toMutableList()

            // Cihazdaki şarkıları da kitaplık arama sonuçlarına ekle
            if (deviceAudioRepository.hasReadPermission()) {
                val deviceTracks = (deviceAudioState.value as? DeviceAudioLibraryState.Ready)?.tracks
                    // WP-09 S1: queryTracks suspend'dir; iptal boş listeye düşmez (bayat arama yeni durumu ezmez)
                    ?: try {
                        deviceAudioRepository.queryTracks()
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        emptyList()
                    }
                val normQuery = com.ysiken.music.util.TurkishDiacriticNormalizer.normalize(trimmed)
                val matchingDevice = if (normQuery.isEmpty()) {
                    emptyList()
                } else {
                    deviceTracks.filter { dt ->
                        com.ysiken.music.util.TurkishDiacriticNormalizer.normalize(dt.title).contains(normQuery) ||
                            com.ysiken.music.util.TurkishDiacriticNormalizer.normalize(dt.artist).contains(normQuery) ||
                            com.ysiken.music.util.TurkishDiacriticNormalizer.normalize(dt.albumName).contains(normQuery)
                    }
                }
                val deviceMatches = matchingDevice.map { dt ->
                    LibrarySongMatch(
                        song = dt.toSongEntity(),
                        locationsText = "Cihazdaki Şarkılar",
                    )
                }
                matches.addAll(0, deviceMatches)
            }

            _librarySongResults.value = matches.distinctBy { it.song.videoId }
        }
    }

    fun playLibrarySearchResults(matches: List<LibrarySongMatch>, index: Int) {
        val songs = matches.map { it.song.toSong() }
        playerConnection.play(songs, index, "Kitaplık Araması")
    }

    // --- Görev F: "Takip Edilenler" (kitaplık 5. sistem listesi) ---

    /** Özel liste: Takip Edilenler — en yeni takip üstte (followedAt DESC). */
    val followedArtists: StateFlow<List<com.ysiken.music.core.database.FollowedArtistEntity>> =
        followRepository.followedAll
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /** Takipten çıkma (liste satırındaki X); sanatçının kendisi etkilenmez. */
    fun unfollow(artistId: String) {
        viewModelScope.launch { followRepository.unfollow(artistId) }
    }

    /** Liste satırına dokunuş: "shazam:" metin anahtarı önce YTM şarkısına
     *  çözülür (best-effort), çözülemiyorsa sessiz kalır; çözülen TEK başına çalar. */
    fun playRecognized(songs: List<Song>, index: Int) {
        val picked = songs.getOrNull(index) ?: return
        viewModelScope.launch {
            val song = recognitionHistoryRepository.resolveSong(picked) ?: return@launch
            val fullList = songs.toMutableList()
            fullList[index] = song
            playerConnection.play(fullList, index, "Sesle Bulunanlar")
        }
    }

    /** Satırın X'i: tanıma kaydından çıkarır (şarkının kendisi etkilenmez). */
    fun removeRecognized(song: Song) {
        viewModelScope.launch { recognitionHistoryRepository.removeByVideoId(song.videoId) }
    }

    private fun com.ysiken.music.core.database.RecognitionHistoryEntity.toSongEntity(): SongEntity =
        SongEntity(
            videoId = videoId,
            title = title,
            artist = artist,
            durationSec = 0,
            thumbnail = thumbnail.orEmpty(),
        )

    fun removeFromHistory(song: Song) {
        viewModelScope.launch { libraryRepository.removeFromHistory(song.videoId) }
    }

    fun clearHistory() {
        viewModelScope.launch { libraryRepository.clearHistory() }
    }

    /** Beğeniyi geri çek (özel "Beğenilenler" listesinden düşmesi için, DEVİR 14 Görev 8). */
    fun unlike(song: Song) {
        viewModelScope.launch { libraryRepository.setLiked(song, false) }
    }

    val artists: StateFlow<List<String>> =
        libraryRepository.downloadedArtists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeTasks: StateFlow<List<DownloadTask>> = downloadRepository.tasks

    fun play(songs: List<Song>, startIndex: Int = 0, title: String = "İndirilenler") {
        android.util.Log.i("LibraryViewModel", "play() invoked with ${songs.size} songs at index $startIndex: ${songs.getOrNull(startIndex)?.title}")
        playerConnection.play(songs, startIndex, title)
    }

    private fun resolveIndexById(list: List<Song>, targetVideoId: String?, fallbackIndex: Int): Int {
        if (targetVideoId == null) return fallbackIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        val idx = list.indexOfFirst { it.videoId == targetVideoId }
        return if (idx >= 0) idx else fallbackIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    }

    // REV11 B — sayfalı listeden çalma: KUYRUK DAVRANIŞI KORUNUR. Normal modda
    // görünen pencere kırpıktır; tık anında TEK SEFERLİK tam liste okunup
    // kuyruğa verilir (tık başına 1 sorgu — scroll yolu üzerinde değil). Arama
    // modunda görünen liste zaten tam filtrelenmiş sonuçtur → doğrudan çalınır.
    // Y8 FIX: Tıklanan şarkının videoId'si tam listede aranarak indeks kayması önlenir.
    fun playHistoryPaged(visible: List<Song>, index: Int) {
        val targetId = visible.getOrNull(index)?.videoId
        if (historySearchActive.value) {
            val targetIdx = resolveIndexById(visible, targetId, index)
            playerConnection.play(visible, targetIdx, "Geçmiş")
            return
        }
        viewModelScope.launch {
            val full = libraryRepository.playHistoryAll().first().map { it.toSong() }
            val targetIdx = resolveIndexById(full, targetId, index)
            playerConnection.play(full, targetIdx, "Geçmiş")
        }
    }

    fun playLikedPaged(visible: List<Song>, index: Int) {
        val targetId = visible.getOrNull(index)?.videoId
        if (likedSearchActive.value) {
            val targetIdx = resolveIndexById(visible, targetId, index)
            playerConnection.play(visible, targetIdx, "Beğenilenler")
            return
        }
        viewModelScope.launch {
            val full = libraryRepository.likedAll().first().map { it.toSong() }
            val targetIdx = resolveIndexById(full, targetId, index)
            playerConnection.play(full, targetIdx, "Beğenilenler")
        }
    }

    fun playDownloadsPaged(visible: List<Song>, index: Int) {
        val targetId = visible.getOrNull(index)?.videoId
        val pending = pendingRemovalIds.value
        if (downloadsSearchActive.value) {
            val targetIdx = resolveIndexById(visible, targetId, index)
            playerConnection.play(visible, targetIdx, "İndirilenler")
            return
        }
        viewModelScope.launch {
            val full = libraryRepository.downloadedSongsOnce()
                .filter { !it.hidden && it.videoId !in pending }
                .map { it.toSong() }
            val targetIdx = resolveIndexById(full, targetId, index)
            playerConnection.play(full, targetIdx, "İndirilenler")
        }
    }

    /** REV9 B2 — kalıcı silme TEK kaynak hattı: ses + thumb + cover dosyaları
     *  ve DB işaretleri LibraryRepository.deleteDownloadedFiles içinden
     *  temizlenir. appScope: iş ViewModel yok olsa da tamamlanır (eski
     *  onCleared flush'unun özü; L-6 ile ölü iskelet yerine canlı yol).
     *  REV10 B12 — silmeden önce in-flight indirme KESİLİR: dosya silinirken
     *  indirme yazmaya devam ederse yarım dosya + "İndirildi" çipi çelişir. */
    fun commitDelete(song: Song) {
        appScope.launch { deleteDownloadNow(song) }
    }

    /** REV10 C (K10) — commitDelete gövdesinin TOPLU sarmalayıcısıydı; REV11 B
     *  ile KALDIRILDI (çağıranı kalmadı — UI onayı bulkDeleteSelectedDownloads'a
     *  gider; seçim kümesi + tek seferlik tam okuma kullanır). */

    /** TEK doğrulayıcı gövde: B12 fix'i (cancel → deleteDownloadedFiles) tekil +
     *  toplu yolların ORTAK gövdesi (K10 standardizasyonu). REV11 B notu: eski
     *  bulkDeleteDownloads(songs) KALDIRILDI — çağıranı kalmamıştı (UI onayı
     *  artık bulkDeleteSelectedDownloads'a gider; seçim kümesi + tam okuma). */
    private suspend fun deleteDownloadNow(song: Song) {
        downloadEngine.cancelPendingFor(setOf(song.videoId))
        libraryRepository.deleteDownloadedFiles(song.videoId)
    }

    // ——— DEVİR 14 Görev 8: İndirilenler için stage delete + Undo ———
    // Silinen şarkı hemen fiziksel silinmez: Room'da setFileHidden(true) yapılarak
    // UI'dan (downloadedWindow) anında düşürülür (downloadedAt korunur!).
    // Geri Al denirse setFileHidden(false) yapılarak ORİJİNAL İNDEKSİNE geri gelir!
    // Pencere dolunca fiziksel dosya silme (deleteDownloadNow) uygulanır.
    private val stagedDownloads = mutableListOf<Song>()
    private val pendingDownloadJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val _downloadRemovalCount = MutableStateFlow(0)
    val downloadRemovalCount: StateFlow<Int> = _downloadRemovalCount.asStateFlow()

    fun stageDownloadRemoval(song: Song) {
        synchronized(stagedDownloads) {
            stagedDownloads.add(song)
            _downloadRemovalCount.value = stagedDownloads.size
        }
        pendingRemovalIds.value = pendingRemovalIds.value + song.videoId
        pendingDownloadJobs[song.videoId]?.cancel()
        pendingDownloadJobs[song.videoId] = appScope.launch {
            delay(5000L)
            commitSingleDownloadDelete(song)
        }
    }

    private suspend fun commitSingleDownloadDelete(song: Song) {
        synchronized(stagedDownloads) {
            stagedDownloads.removeAll { it.videoId == song.videoId }
            _downloadRemovalCount.value = stagedDownloads.size
        }
        pendingDownloadJobs.remove(song.videoId)
        pendingRemovalIds.value = pendingRemovalIds.value - song.videoId
        deleteDownloadNow(song)
    }

    fun undoLastDownloadRemoval() {
        val last = synchronized(stagedDownloads) {
            if (stagedDownloads.isEmpty()) null else stagedDownloads.removeAt(stagedDownloads.size - 1)
        } ?: return
        _downloadRemovalCount.value = stagedDownloads.size
        pendingDownloadJobs.remove(last.videoId)?.cancel()
        pendingRemovalIds.value = pendingRemovalIds.value - last.videoId
    }

    fun undoAllDownloadRemovals() {
        val all = synchronized(stagedDownloads) {
            val copy = stagedDownloads.toList()
            stagedDownloads.clear()
            _downloadRemovalCount.value = 0
            copy
        }
        all.forEach { song ->
            pendingDownloadJobs.remove(song.videoId)?.cancel()
        }
        pendingRemovalIds.value = emptySet()
    }

    fun deleteDownload(song: Song) = stageDownloadRemoval(song)

    // ——— DEVİR 14 Görev 8: TÜM Özel Listeler için TOPLU SEÇİM —————————————
    private val _specialSelection = MutableStateFlow<Set<String>>(emptySet())
    val specialSelection: StateFlow<Set<String>> = _specialSelection.asStateFlow()

    val specialSelectionCount: StateFlow<Int> = _specialSelection
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun toggleSpecialSelection(videoId: String) {
        _specialSelection.value = toggleSelectionId(_specialSelection.value, videoId)
    }

    fun selectAllSpecial(songs: List<SongEntity>) {
        _specialSelection.value = songs.map { it.videoId }.toSet()
    }

    fun selectAllDownloads(visible: List<SongEntity>? = null) {
        if (visible != null) {
            _specialSelection.value = visible.filter { !it.hidden }.map { it.videoId }.toSet()
            return
        }
        viewModelScope.launch {
            _specialSelection.value = libraryRepository.downloadedSongsOnce()
                .filter { !it.hidden }
                .map { it.videoId }
                .toSet()
        }
    }

    fun selectAllHistory(visible: List<SongEntity>? = null) {
        if (visible != null) {
            selectAllSpecial(visible)
            return
        }
        viewModelScope.launch {
            _specialSelection.value = libraryRepository.playHistoryAll().first().map { it.videoId }.toSet()
        }
    }

    fun selectAllLiked(visible: List<SongEntity>? = null) {
        if (visible != null) {
            selectAllSpecial(visible)
            return
        }
        viewModelScope.launch {
            _specialSelection.value = libraryRepository.likedAll().first().map { it.videoId }.toSet()
        }
    }

    fun clearSpecialSelection() {
        _specialSelection.value = emptySet()
    }

    fun bulkDeleteSelectedDownloads() {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        _specialSelection.value = emptySet()
        appScope.launch {
            downloadEngine.cancelPendingFor(selection)
            val entities = libraryRepository.getSongsByIds(selection.toList())
            libraryRepository.deleteDownloadedFilesBatch(entities)
        }
    }

    fun bulkRemoveFromHistory() {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        _specialSelection.value = emptySet()
        viewModelScope.launch {
            libraryRepository.removeFromHistoryAll(selection)
        }
    }

    fun bulkUnlike() {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        _specialSelection.value = emptySet()
        viewModelScope.launch {
            libraryRepository.unlikeAll(selection)
        }
    }

    fun bulkRemoveRecognized() {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        viewModelScope.launch {
            selection.forEach { recognitionHistoryRepository.removeByVideoId(it) }
            _specialSelection.value = emptySet()
        }
    }

    suspend fun resolveSelectedSongs(): List<Song> {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return emptyList()
        val recSongs = recognitionHistoryRepository.all.first()
        return selection.mapNotNull { videoId ->
            libraryRepository.songById(videoId)?.toSong()
                ?: recSongs.firstOrNull { it.videoId == videoId }?.let {
                    Song(
                        videoId = it.videoId,
                        title = it.title,
                        artist = it.artist,
                        durationSec = 0,
                        thumbnail = it.thumbnail.orEmpty(),
                    )
                }
        }
    }

    fun bulkAddToNewPlaylist(name: String, appViewModel: Any? = null) {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        viewModelScope.launch {
            val songs = resolveSelectedSongs()
            val id = libraryRepository.createPlaylist(name)
            libraryRepository.addToPlaylistBatch(id, songs)
            clearSpecialSelection()
        }
    }

    fun bulkAddToExistingPlaylist(playlist: PlaylistEntity, appViewModel: Any? = null) {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        viewModelScope.launch {
            val songs = resolveSelectedSongs()
            libraryRepository.addToPlaylistBatch(playlist.id, songs)
            clearSpecialSelection()
        }
    }

    fun bulkDownloadSpecial(appViewModel: Any? = null, onDone: (Int) -> Unit) {
        val selection = _specialSelection.value
        if (selection.isEmpty()) return
        appScope.launch {
            val songs = resolveSelectedSongs()
            clearSpecialSelection()
            var enqueued = 0
            songs.forEach { song ->
                val entity = libraryRepository.songById(song.videoId)
                val isDownloaded = entity?.downloaded == true
                if (!isDownloaded) {
                    downloadRepository.enqueue(com.ysiken.music.domain.model.DownloadRequest(song))
                    enqueued++
                }
            }
            withContext(Dispatchers.Main) {
                onDone(enqueued)
            }
        }
    }

    fun bulkDownloadSpecial(onDone: (Int) -> Unit) {
        bulkDownloadSpecial(null, onDone)
    }

    fun export(song: Song, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val entity = libraryRepository.songById(song.videoId)
            val file = entity?.filePath?.let(::File)
            if (file == null || !file.exists()) {
                onResult(false)
                return@launch
            }
            val result = exporter.export(file, song.artist, song.title)
            onResult(result.isSuccess)
        }
    }

    fun createPlaylist(name: String, onCreated: (Long) -> Unit) {
        viewModelScope.launch { onCreated(libraryRepository.createPlaylist(name)) }
    }

    fun deletePlaylist(id: Long) {
        viewModelScope.launch { libraryRepository.deletePlaylist(id) }
    }

    /** Playlist 3-nokta: yeniden adlandır. */
    fun renamePlaylist(id: Long, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { libraryRepository.renamePlaylist(id, name.trim()) }
    }

    /** Görev P — playlist "Otomatik İndir" anahtarı (3-nokta menü switch'i):
     *  true → listeye SONRADAN eklenen şarkılar oto-indirilir (varsayılan açık).
     *  İçe aktarılan listenin PEŞİNDEN toplu indirme yapılmaz (Görev P kararı). */
    fun setPlaylistAutoDownload(id: Long, enabled: Boolean) {
        viewModelScope.launch {
            libraryRepository.setPlaylistAutoDownload(id, enabled)
            if (enabled) {
                smartDownloadManager.syncPlaylistOffline(id)
            }
        }
    }

    /** Playlist 3-nokta: karışık oynat (FAZ1: rastgele başlangıç + shuffle
     *  modu açık — eski "kopyayı karıştır, 0. index'i çal" hattı bırakıldı). */
    fun shufflePlaylist(id: Long) {
        viewModelScope.launch {
            val songs = libraryRepository.playlistSongs(id).first().map { it.toSong() }
            if (songs.isNotEmpty()) playerConnection.shufflePlay(songs, "Karışık Oynatma")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // KRİTİK MİMARİ KURALI (AUDIT & PERFORMANCE GUARD — ASLA DEĞİŞTİRMEYİN):
    // UI Pencereli Yükleme (historyLimit/likedLimit/downloadedWindow 60'lık pencere),
    // YALNIZCA ekrandaki LazyColumn kaydırma performansını (120 FPS) korumak içindir.
    // Oynatma kuyruğu (play / shuffle) her zaman veritabanındaki TÜM şarkıları çekmek
    // ZORUNDADIR! 'Performans optimizasyonu' adı altında bu fonksiyonları ekrandaki
    // 60'lık pencereye bağlamak, playlist çalındığında 60 şarkıda kalmasına sebep olur.
    // Room'dan 1000 şarkılık hafif Song listesi çekmek IO thread'de <3ms sürer.
    // ═══════════════════════════════════════════════════════════════════════════

    fun shuffleDownloads(visibleFilter: List<Song>? = null) {
        if (downloadsSearchActive.value && visibleFilter != null) {
            if (visibleFilter.isNotEmpty()) playerConnection.shufflePlay(visibleFilter, "İndirilenler")
            return
        }
        val pending = pendingRemovalIds.value
        viewModelScope.launch {
            val full = libraryRepository.downloadedSongsOnce()
                .filter { !it.hidden && it.videoId !in pending }
                .map { it.toSong() }
            if (full.isNotEmpty()) playerConnection.shufflePlay(full, "İndirilenler")
        }
    }

    fun shuffleHistory(visibleFilter: List<Song>? = null) {
        if (historySearchActive.value && visibleFilter != null) {
            if (visibleFilter.isNotEmpty()) playerConnection.shufflePlay(visibleFilter, "Geçmiş")
            return
        }
        viewModelScope.launch {
            val full = libraryRepository.playHistoryAll().first().map { it.toSong() }
            if (full.isNotEmpty()) playerConnection.shufflePlay(full, "Geçmiş")
        }
    }

    fun shuffleLiked(visibleFilter: List<Song>? = null) {
        if (likedSearchActive.value && visibleFilter != null) {
            if (visibleFilter.isNotEmpty()) playerConnection.shufflePlay(visibleFilter, "Beğenilenler")
            return
        }
        viewModelScope.launch {
            val full = libraryRepository.likedAll().first().map { it.toSong() }
            if (full.isNotEmpty()) playerConnection.shufflePlay(full, "Beğenilenler")
        }
    }

    /** Özel liste başlığındaki "Karıştır" tuşu (Geriye dönük uyumluluk). */
    fun shufflePlaySpecial(songs: List<Song>, title: String) {
        if (songs.isEmpty()) return
        playerConnection.shufflePlay(songs, title)
    }
}

internal fun shouldApplyLibrarySearchSnapshot(
    active: Boolean,
    requestGeneration: Long,
    currentGeneration: Long,
): Boolean = active && requestGeneration == currentGeneration

@androidx.compose.runtime.Immutable
data class LibrarySongMatch(
    val song: SongEntity,
    val locationsText: String,
)

sealed interface DeviceAudioLibraryState {
    data object PermissionRequired : DeviceAudioLibraryState
    data object PermissionDenied : DeviceAudioLibraryState
    data object Loading : DeviceAudioLibraryState
    data object Empty : DeviceAudioLibraryState
    data object Error : DeviceAudioLibraryState
    data class Ready(val tracks: List<Song>) : DeviceAudioLibraryState
}

internal fun deviceAudioStateFor(
    hasPermission: Boolean,
    permissionDenied: Boolean,
    tracks: List<Song>,
    loading: Boolean = false,
    queryFailed: Boolean = false,
): DeviceAudioLibraryState = when {
    !hasPermission && permissionDenied -> DeviceAudioLibraryState.PermissionDenied
    !hasPermission -> DeviceAudioLibraryState.PermissionRequired
    loading -> DeviceAudioLibraryState.Loading
    queryFailed -> DeviceAudioLibraryState.Error
    tracks.isEmpty() -> DeviceAudioLibraryState.Empty
    else -> DeviceAudioLibraryState.Ready(tracks)
}

internal fun playlistCoverPreviewFlow(
    tuplesFlow: Flow<List<PlaylistCoverSongTuple>>,
): Flow<Map<Long, ImmutableList<Any?>>> =
    tuplesFlow
        .map { tuples ->
            tuples.groupBy({ it.playlistId }) { coverThumbModel(it.localThumbPath, it.thumbnail) }
                .mapValues { (_, models) -> models.toImmutableList() }
        }
        .flowOn(Dispatchers.IO)
