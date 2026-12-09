package com.ysiken.music.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.lyrics.LyricsLookupResult
import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(
    val playerConnection: PlayerConnection,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
    private val musicRepository: com.ysiken.music.domain.repository.MusicRepository,
    private val lyricsRepository: com.ysiken.music.data.lyrics.LyricsRepository,
    // REV11 D — A hattının (SearchViewModel) kalıcı viewCount cache'i PAYLAŞILIR:
    // arama satırı gördüğü şarkının sayısını cache'ledi; oynatıcı aynı cache'ten
    // ağ isteksiz okur (ikinci kopya yazılmaz — tek kaynak ViewCountCache).
    private val viewCountCache: com.ysiken.music.data.player.ViewCountCache,
    private val feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository,
    private val playableIndex: com.ysiken.music.core.player.PlayableIndex,
    private val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,
    private val offlineRadioEngine: com.ysiken.music.core.player.OfflineRadioEngine,
) : ViewModel() {

    val nowPlaying: StateFlow<com.ysiken.music.core.player.NowPlaying?> = playerConnection.nowPlaying
    val isPlaying: StateFlow<Boolean> = playerConnection.isPlaying
    val isBuffering: StateFlow<Boolean> = playerConnection.isBuffering
    val positionMs: StateFlow<Long> = playerConnection.positionMs
    val durationMs: StateFlow<Long> = playerConnection.durationMs
    val queue: StateFlow<List<com.ysiken.music.core.player.QueueEntry>> = playerConnection.queue
    val shuffleEnabled: StateFlow<Boolean> = playerConnection.shuffleEnabled
    val repeatMode: StateFlow<Int> = playerConnection.repeatMode

    private val _radioMode = MutableStateFlow(com.ysiken.music.domain.model.RadioMode.STANDARD)
    val radioMode: StateFlow<com.ysiken.music.domain.model.RadioMode> = _radioMode

    val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    val playableOfflineIds: StateFlow<Set<String>> = playableIndex.playableIds

    val downloadTasks: StateFlow<List<DownloadTask>> = downloadRepository.tasks

    private data class LyricRequest(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationSec: Long,
    )

    /** Söz cache'i: videoId → sonuç (null = "söz yok" da cache'lenir, ağ hatası ASLA cache'lenmez).
     *  Şarkıya dönüşte LRCLIB'e tekrar istek atılmasın; aşırı büyümesin (32 kayıt cap).
     *  Yalnız viewModelScope (main dispatcher) üzerinde dokunulur → senkron gerekmez. */
    private val lyricsCache = object :
        LinkedHashMap<String, com.ysiken.music.data.lyrics.SyncedLyrics?>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, com.ysiken.music.data.lyrics.SyncedLyrics?>,
        ): Boolean = size > 32
    }

    private val lyricsRetryTick = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            var wasOffline: Boolean? = null
            connectivityPolicy.isEffectiveOffline.collect { offline ->
                if (wasOffline == true && !offline) {
                    lyricsRetryTick.value = lyricsRetryTick.value + 1
                }
                wasOffline = offline
            }
        }
    }

    /** Canlı altyazı: şarkı değişince (veya çevrimdışıdan çevrimiçiye geçilince) senkronize sözler. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lyrics: StateFlow<com.ysiken.music.data.lyrics.SyncedLyrics?> = combine(
        nowPlaying
            .map { np -> np?.let { LyricRequest(it.videoId, it.title, it.artist, it.durationSec) } }
            .distinctUntilChanged(),
        lyricsRetryTick,
    ) { req, _ -> req }
        .flatMapLatest { req ->
            flow {
                if (req == null) {
                    emit(null)
                } else if (lyricsCache.containsKey(req.videoId)) {
                    emit(lyricsCache[req.videoId])
                } else {
                    emit(null)
                    when (
                        val res = lyricsRepository.fetchSyncedLyricsResult(
                            req.videoId,
                            req.title,
                            req.artist,
                            req.durationSec,
                        )
                    ) {
                        is LyricsLookupResult.Found -> {
                            lyricsCache[req.videoId] = res.lyrics
                            emit(res.lyrics)
                        }
                        is LyricsLookupResult.NotFound -> {
                            lyricsCache[req.videoId] = null
                            emit(null)
                        }
                        is LyricsLookupResult.NetworkError -> {
                            emit(null)
                        }
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val fetchedPlayCounts = MutableStateFlow<Set<String>>(emptySet())
    private val playCountsInFlight = MutableStateFlow<Set<String>>(emptySet())

    /** Dinlenme sayacı bilinmeyen şarkı için şarkı-başına viewCount isteği (1 kez).
     *  "1 kez" işareti yalnız BAŞARILI yanıtta konur — istek başarısız olursa
     *  şarkıya tekrar dönüldüğünde sayaç yeniden denenir.
     *  REV11 D: (1) indirilmiş şarkıda istek AÇILMAZ — uzak izlenme sayısı
     *  oynatıcı yüzeyine gitmeyecekse boşa ağ çıkmaz (refreshAll zaten bastırır);
     *  (2) A hattının (SearchViewModel) kalıcı cache'inde sayı varsa AĞ İSTEĞİ
     *  ATILMADAN uygulanır — cache TEK kaynak [ViewCountCache], ikinci kopya yazılmaz;
     *  (3) başarılı ağ yanıtı aynı cache'e yazılır (arama satırlarıyla paylaşılır). */
    fun requestPlayCount(videoId: String) {
        if (videoId.isBlank()) return
        val fetched = videoId in fetchedPlayCounts.value
        val inFlight = videoId in playCountsInFlight.value
        val downloaded = videoId in downloadedIds.value
        val cached = viewCountCache.get(videoId)
        // Cache-hit: sayı biliniyor — AĞ İSTEĞİ YOK, doğrudan uygulanır.
        if (!fetched && !inFlight && !downloaded && cached != null && cached > 0) {
            fetchedPlayCounts.value = fetchedPlayCounts.value + videoId
            playerConnection.applyRemotePlayCount(videoId, cached)
            return
        }
        if (connectivityPolicy.isOfflineNow()) return
        // Ağ yolu: [shouldFetchViewCount] sözleşmesi (unit test kontratı).
        if (!shouldFetchViewCount(videoId, fetched, inFlight, downloaded, cached)) return
        playCountsInFlight.value = playCountsInFlight.value + videoId
        viewModelScope.launch {
            try {
                val result = musicRepository.viewCount(videoId)
                if (result.isSuccess) {
                    fetchedPlayCounts.value = fetchedPlayCounts.value + videoId
                    val count = result.getOrDefault(0L)
                    if (count > 0) {
                        viewCountCache.put(videoId, count)
                        playerConnection.applyRemotePlayCount(videoId, count)
                    }
                }
            } finally {
                playCountsInFlight.value = playCountsInFlight.value - videoId
            }
        }
    }

    val playlists: StateFlow<List<com.ysiken.music.core.database.PlaylistEntity>> =
        libraryRepository.playlists()
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /** Beğenilen videoId'ler — kuyruk satırındaki kalp göstergesi + swipe/
     *  menü beğen aksiyonu için (AppViewModel.likedIds ile aynı hattı paylaşır). */
    val likedIds: StateFlow<Set<String>> = libraryRepository.likedVideoIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private var lastPlayPauseClickTime: Long = 0L
    private var lastLikeClickTime: Long = 0L

    fun togglePlayPause() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPlayPauseClickTime >= 350L) {
            lastPlayPauseClickTime = now
            playerConnection.togglePlayPause()
        }
    }
    fun next() = playerConnection.next()
    /** 3 saniyeden fazla çalmışsa başa sarar, <=3s ise önceki parçaya gider. */
    fun previous(force: Boolean = false) = playerConnection.previous(force)
    fun seekTo(positionMs: Long) = playerConnection.seekTo(positionMs)
    fun setShuffle(enabled: Boolean) = playerConnection.setShuffle(enabled)
    fun cycleRepeat() = playerConnection.cycleRepeatMode()
    fun toggleLike() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastLikeClickTime >= 350L) {
            lastLikeClickTime = now
            playerConnection.toggleLike()
        }
    }
    fun moveQueueItem(from: Int, to: Int) = playerConnection.moveQueueItem(from, to)

    /** Kuyruktan KİMLİKLE silme (komşu-silme fix'i, Görev C REV11): (videoId,
     *  ordinal) PlayerConnection'da zaman çizelgesine çözümlenir; bayat index
     *  / çift-teyit kaçakları komşuya sıçrayamaz. (Ayrıntı: QueueOps.) */
    fun removeFromQueue(videoId: String, ordinal: Int) =
        playerConnection.removeFromQueue(videoId, ordinal)
    fun playQueueIndex(index: Int) = playerConnection.seekTo(index)

    /** Kuyruk satırı beğen/beğenmekten çıkar (sağa kaydırma + 3-nokta menü).
     *  Çalan şarkıysa PlayerConnection.toggleLike kullanılır — nowPlaying.liked
     *  de güncellenir, büyük oynatıcıdaki kalp senkron kalır; değilse satır
     *  doğrudan kütüphaneye yazılır (oynatıcı akışı bozulmaz). */
    fun toggleQueueItemLike(entry: com.ysiken.music.core.player.QueueEntry) {
        if (entry.videoId == nowPlaying.value?.videoId) {
            toggleLike()
            return
        }
        viewModelScope.launch {
            libraryRepository.toggleLike(
                Song(
                    videoId = entry.videoId,
                    title = entry.title,
                    artist = entry.artist,
                    durationSec = entry.durationSec,
                    thumbnail = entry.thumbnail,
                ),
            )
        }
    }

    fun addToPlaylist(playlistId: Long) {
        val current = nowPlaying.value ?: return
        val song = Song(
            videoId = current.videoId,
            title = current.title,
            artist = current.artist,
            durationSec = current.durationSec,
            thumbnail = current.thumbnail,
        )
        viewModelScope.launch {
            libraryRepository.addToPlaylist(playlistId, song)
            // Listeye eklenen şarkı playlistin "Otomatik İndir" anahtarına bağlıdır
            // (3-nokta menü switch'i). REV9 K-1: anahtar okunamazsa İNDİRME
            // (fallback false — eski `?: true` davranışının tersi).
            val autoDownload = runCatching {
                libraryRepository.playlists().first().firstOrNull { it.id == playlistId }?.autoDownload
            }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal false fallback'ine düşmez
                .getOrNull() ?: false
            if (autoDownload && song.videoId !in downloadedIds.value) {
                downloadRepository.enqueue(DownloadRequest(song))
            }
        }
    }

    fun createPlaylistAndAdd(name: String) {
        val current = nowPlaying.value ?: return
        val song = Song(
            videoId = current.videoId,
            title = current.title,
            artist = current.artist,
            durationSec = current.durationSec,
            thumbnail = current.thumbnail,
        )
        viewModelScope.launch {
            val id = libraryRepository.createPlaylist(name)
            libraryRepository.addToPlaylist(id, song)
            // REV9 K-1 (F-1a): playlist oto-indirme VARSAYILAN olarak KAPALI —
            // "yeni playliste ekle" yolu da playlistin autoDownload değerine
            // BAKAR (taze okunur; Kotlin default false, MIGRATION_7_8 mevcut
            // satırları 0'a çeker). Anahtar 3-nokta menüden AÇILIRSA bu yol
            // indirmeye devam eder; okunamazsa İNDİRMEZ (fallback false).
            val autoDownload = runCatching {
                libraryRepository.playlists().first().firstOrNull { it.id == id }?.autoDownload
            }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal false fallback'ine düşmez
                .getOrNull() ?: false
            if (autoDownload && song.videoId !in downloadedIds.value) {
                downloadRepository.enqueue(DownloadRequest(song))
            }
        }
    }

    fun downloadCurrent() {
        val current = nowPlaying.value ?: return
        val song = Song(
            videoId = current.videoId,
            title = current.title,
            artist = current.artist,
            durationSec = current.durationSec,
            thumbnail = current.thumbnail,
        )
        downloadRepository.enqueue(DownloadRequest(song))
    }

    // "Listeyi Uzat" (kuyruk SONUNDAKİ cam hap tuş — REV11 Görev C 2026-10-07;
    // eski NestedScroll diben-zorlama hattı kaldırıldı) + satır-radyosu:
    // seedVideoId verilmezse çalan şarkı seed'dir; radyodan kuyrukta olmayan
    // parçaları sona ekler; çift istek önlenir.
    private val _extendingQueue = MutableStateFlow(false)
    val extendingQueue: StateFlow<Boolean> = _extendingQueue
    private var pendingRadioModeRefresh = false

    fun extendQueue(seedVideoId: String? = null) {
        if (_extendingQueue.value) return
        val seed = seedVideoId ?: nowPlaying.value?.videoId ?: return
        _extendingQueue.value = true
        android.util.Log.i("QueueExtend", "Listeyi Uzat basıldı: seed=$seed mevcut=${queue.value.size} şarkı")
        viewModelScope.launch {
            try {
                val existing = queue.value.map { it.videoId }.toMutableSet()
                val toAdd = fetchRadioCandidates(seed, existing).take(10)
                playerConnection.addAllToQueue(toAdd)
                val added = toAdd.size
                android.util.Log.i("QueueExtend", "Listeyi Uzat tamam: +$added şarkı (yeni boyut=${queue.value.size})")
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal hata loguna düşmez (finally yine kilidi bırakır)
            } catch (e: Exception) {
                android.util.Log.e("QueueExtend", "Listeyi Uzat hata: ${e.message}", e)
            } finally {
                finishQueueOperation()
            }
        }
    }

    fun setRadioMode(mode: com.ysiken.music.domain.model.RadioMode) {
        if (_radioMode.value == mode) return
        _radioMode.value = mode
        if (_extendingQueue.value) {
            pendingRadioModeRefresh = true
            return
        }
        refreshRadioMode(mode)
    }

    private fun refreshRadioMode(mode: com.ysiken.music.domain.model.RadioMode) {
        val currentVideoId = nowPlaying.value?.videoId
        if (currentVideoId == null) {
            finishQueueOperation()
            return
        }
        _extendingQueue.value = true
        android.util.Log.i("RadioMode", "Radyo modu değiştirildi: ${mode.titleTr} (param=${mode.param})")
        viewModelScope.launch {
            try {
                val existing = queue.value.map { it.videoId }.toMutableSet()
                val toAdd = if (connectivityPolicy.isOfflineNow()) {
                    offlineRadioEngine.generateLocalRadio(currentVideoId, existing, limit = 15)
                } else {
                    val page = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        musicRepository.radioPage(currentVideoId, mode = mode)
                    }
                    page.songs
                        .filter { it.videoId != currentVideoId && it.videoId !in existing }
                        .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) || feedbackRepository.isHighSkipRatio(it.videoId, it.artist) }
                        .take(15)
                        .ifEmpty { offlineRadioEngine.generateLocalRadio(currentVideoId, existing, limit = 15) }
                }
                if (_radioMode.value == mode && toAdd.isNotEmpty()) {
                    playerConnection.replaceUpcomingWithRadio(toAdd)
                }
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal hata loguna düşmez (finally yine kilidi bırakır)
            } catch (e: Exception) {
                android.util.Log.e("RadioMode", "Radyo modu güncelleme hatası: ${e.message}", e)
            } finally {
                finishQueueOperation()
            }
        }
    }

    private fun finishQueueOperation() {
        if (pendingRadioModeRefresh) {
            pendingRadioModeRefresh = false
            refreshRadioMode(_radioMode.value)
        } else {
            _extendingQueue.value = false
        }
    }

    /** Radyo ADAYLARI (Uzat + Radyoyu Başlat ORTAK çekme hattı — FAZ1'de
     *  çekme mantığı birebir korundu): ana tohumdan ilk parti; 5'ten azsa eski
     *  kuyruk sonu + aday tohumlarla genişletme; [existing] dışı kimlikler, en
     *  fazla 10 aday. Çevrimdışıyken veya uzak radyo boş dönerse [OfflineRadioEngine]
     *  ile yerel radyo adaylarına düşer (B11). */
    private suspend fun fetchRadioCandidates(
        seed: String,
        existing: MutableSet<String>,
    ): List<Song> {
        if (connectivityPolicy.isOfflineNow()) {
            val local = offlineRadioEngine.generateLocalRadio(seed, existing, limit = 10)
            local.forEach { existing.add(it.videoId) }
            return local
        }

        val candidates = mutableListOf<Song>()

        // 1. İlk parti: ana tohumdan radyo
        val firstBatch = runCatching { musicRepository.radio(seed) }
            .onFailure { if (it is CancellationException) throw it } // WP-09 S1: radyo çekmede iptal yutulmaz
            .getOrDefault(emptyList())
        for (song in firstBatch) {
            if (song.videoId !in existing && !feedbackRepository.isBlacklisted(song.videoId, song.artist) && !feedbackRepository.isHighSkipRatio(song.videoId, song.artist)) {
                candidates.add(song)
                existing.add(song.videoId)
                if (candidates.size >= 10) break
            }
        }

        // 2. Minimum 5 şarkı garantisi: 5'ten az ise sıradaki son şarkıları ve adayları tohum alarak genişlet
        if (candidates.size < 5) {
            val fallbackSeeds = (queue.value.map { it.videoId }.reversed() + candidates.map { it.videoId })
                .distinct()
                .filter { it != seed }

            for (fbSeed in fallbackSeeds) {
                if (candidates.size >= 10) break
                val nextBatch = runCatching { musicRepository.radio(fbSeed) }
                    .onFailure { if (it is CancellationException) throw it } // WP-09 S1: radyo çekmede iptal yutulmaz
                    .getOrDefault(emptyList())
                for (song in nextBatch) {
                    if (song.videoId !in existing && !feedbackRepository.isBlacklisted(song.videoId, song.artist) && !feedbackRepository.isHighSkipRatio(song.videoId, song.artist)) {
                        candidates.add(song)
                        existing.add(song.videoId)
                        if (candidates.size >= 10) break
                    }
                }
                if (candidates.size >= 5) break
            }
        }

        if (candidates.isEmpty()) {
            val local = offlineRadioEngine.generateLocalRadio(seed, existing, limit = 10)
            local.forEach { existing.add(it.videoId) }
            return local
        }
        return candidates
    }


    /** Kuyruk satırının radyosunu BAŞLAT (3-nokta menü — FAZ1 Mod A): eski
     *  davranış parçaları kuyruğun SONUNA ekliyordu; artık seed parçaya geçilir,
     *  SONRASI kesilir ve radyo TEK SEFERDE hemen arkasına yerleşir. Sıra
     *  sözleşmesi: ÖNCE radyo başarıyla çekilir, SONRA kuyruk değiştirilir —
     *  boş/hatalı sonuçta mevcut kuyruk KORUNUR. "Uzat" hattı (extendQueue)
     *  değişmedi; in-flight kilidi ikisiyle ortak paylaşılır. */
    fun startRadioFrom(entry: com.ysiken.music.core.player.QueueEntry) {
        if (_extendingQueue.value) return
        _extendingQueue.value = true
        android.util.Log.i("QueueExtend", "Radyoyu Başlat: seed=${entry.videoId} mevcut=${queue.value.size} şarkı")
        viewModelScope.launch {
            try {
                val existing = mutableSetOf(entry.videoId)
                val toAdd = fetchRadioCandidates(entry.videoId, existing).take(10)
                if (toAdd.isEmpty()) {
                    android.util.Log.i("QueueExtend", "Radyoyu Başlat: radyo boş — kuyruk korundu")
                    return@launch
                }
                playerConnection.playRadioFrom(entry.videoId, toAdd, entry.occurrence)
                android.util.Log.i("QueueExtend", "Radyoyu Başlat tamam: +${toAdd.size} şarkı (arkası kesildi)")
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal hata loguna düşmez (finally yine kilidi bırakır)
            } catch (e: Exception) {
                android.util.Log.e("QueueExtend", "Radyoyu Başlat hata: ${e.message}", e)
            } finally {
                finishQueueOperation()
            }
        }
    }

    /** Kuyruk satırı 3-nokta: "Sıradaki Çal" (FAZ1) — parça, çalanın hemen
     *  ardına eklenir; kuyruk boşsa eklenip çalma başlar (PlayerConnection). */
    fun playNextEntry(entry: com.ysiken.music.core.player.QueueEntry) {
        playerConnection.playNext(
            Song(
                videoId = entry.videoId,
                title = entry.title,
                artist = entry.artist,
                durationSec = entry.durationSec,
                thumbnail = entry.thumbnail,
            ),
        )
    }

    /** Kuyruk satırından doğrudan indirme (kuyruk sheet'teki indirme tuşu). */
    fun downloadQueueItem(entry: com.ysiken.music.core.player.QueueEntry) {
        downloadRepository.enqueue(
            DownloadRequest(
                Song(
                    videoId = entry.videoId,
                    title = entry.title,
                    artist = entry.artist,
                    durationSec = entry.durationSec,
                    thumbnail = entry.thumbnail,
                ),
            ),
        )
    }

    // ─── Görev: NowPlayingMenu & QueueOverflowMenu Helper'ları ─────────────
    val sleepTimerSecondsRemaining: StateFlow<Long?> = playerConnection.sleepTimerSecondsRemaining

    fun setSleepTimerMinutes(minutes: Int) {
        playerConnection.setSleepTimerMinutes(minutes)
    }

    fun setSleepTimerEndOfSong() {
        playerConnection.setSleepTimerEndOfSong()
    }

    fun cancelSleepTimer() {
        playerConnection.cancelSleepTimer()
    }

    fun clearQueueKeepCurrent() {
        playerConnection.clearQueueKeepCurrent()
    }

    fun deduplicateQueue() {
        playerConnection.deduplicateQueue()
    }

    fun shuffleUpcomingQueue() {
        playerConnection.shuffleUpcomingQueue()
    }

    fun saveQueueAsPlaylist(name: String, onSaved: () -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val songs = queue.value.map { entry ->
                Song(
                    videoId = entry.videoId,
                    title = entry.title,
                    artist = entry.artist,
                    durationSec = entry.durationSec,
                    thumbnail = entry.thumbnail,
                )
            }
            if (songs.isNotEmpty()) {
                val playlistId = libraryRepository.createPlaylist(name.trim())
                for (song in songs) {
                    libraryRepository.addToPlaylist(playlistId, song)
                }
                onSaved()
            }
        }
    }

    private val _lyricsOffsetMs = MutableStateFlow(0L)
    val lyricsOffsetMs: StateFlow<Long> = _lyricsOffsetMs

    fun setLyricsOffsetMs(offsetMs: Long) {
        _lyricsOffsetMs.value = offsetMs
    }

    fun getTechnicalTrackInfo(): com.ysiken.music.core.player.TechnicalTrackInfo =
        playerConnection.getTechnicalTrackInfo()
}

/**
 * REV11 D — oynatıcının viewCount isteği kararı (saf; unit test kontratı —
 * PlayCountSurfaceContractTest). Network isteği YALNIZ şartların TAMAMI
 * tuttuğunda açılır:
 *  - videoId geçerli (boş değil),
 *  - bu şarkı için daha önce BAŞARILI istek yapılmadı / sürmüyor,
 *  - şarkı İNDİRİLMİŞ DEĞİL (uzak izlenme sayısı yüzeye gitmeyecekse ağ boşuna
 *    çıkılmaz — kullanıcının dinleme sayısıyla karışmanın da önlendiği hattın
 *    istek tarafı),
 *  - paylaşılan kalıcı cache'te ([com.ysiken.music.data.player.ViewCountCache])
 *    geçerli sayı YOK (varsa isteğe hiç gerek yok — cache-hit uygulaması ağ
 *    isteksiz yapılır).
 */
internal fun shouldFetchViewCount(
    videoId: String,
    alreadyFetched: Boolean,
    inFlight: Boolean,
    downloaded: Boolean,
    cachedCount: Long?,
): Boolean = videoId.isNotBlank() &&
    !alreadyFetched &&
    !inFlight &&
    !downloaded &&
    (cachedCount == null || cachedCount <= 0)
