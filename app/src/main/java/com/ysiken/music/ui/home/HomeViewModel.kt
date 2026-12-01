package com.ysiken.music.ui.home



import androidx.lifecycle.ViewModel

import androidx.lifecycle.viewModelScope

import com.ysiken.music.core.database.SongEntity

import com.ysiken.music.core.player.PlayerConnection

import com.ysiken.music.data.repository.HomeRecommendationRepository

import com.ysiken.music.data.repository.HomeShelf

import com.ysiken.music.domain.model.Song
import com.ysiken.music.core.common.toSong

import com.ysiken.music.domain.repository.DownloadRepository

import com.ysiken.music.domain.repository.LibraryRepository

import com.ysiken.music.domain.repository.MusicRepository

import com.ysiken.music.di.ApplicationScope

import com.ysiken.music.ui.startRadioPipeline

import kotlinx.coroutines.CoroutineScope

import dagger.hilt.android.lifecycle.HiltViewModel

import kotlinx.coroutines.CancellationException

import kotlinx.coroutines.flow.MutableStateFlow

import kotlinx.coroutines.flow.SharingStarted

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.flow.asStateFlow

import kotlinx.coroutines.flow.distinctUntilChanged

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

import androidx.compose.runtime.Immutable

import kotlinx.coroutines.launch

import javax.inject.Inject



@Immutable

data class HomeFeedUiState(

    val isLoading: Boolean = false,

    val isRefreshing: Boolean = false,

    val shelves: List<HomeShelf> = emptyList(),

    // Öneri yüklemesi başarısızsa kullanıcıya gösterilen kısa Türkçe mesaj;

    // başarılı yüklemada sıfırlanır (raf doluysa UI sessiz toparlanır).

    val error: String? = null,

    val isOfflineFeed: Boolean = false,

    val snapshotSavedAtMs: Long? = null,

)



/**

 * Çevrimdışı/çevrimiçi geçişinde feed'in tazelenip tazelenmeyeceğine karar verir.

 *

 * İlk emisyon (previous == null) YUTULMAZ: açılış yüklemesinin gördüğü

 * [loadedOffline] durumuyla uyuşmuyorsa (ör. açılış çevrimdışı başladı, ağ

 * callback'i hemen çevrimiçi dedi) tazeleme tetiklenir.

 */

internal fun connectivityShouldTriggerReload(

    previous: Boolean?,

    current: Boolean,

    loadedOffline: Boolean,

): Boolean = when (previous) {

    null -> current != loadedOffline

    else -> previous != current

}



internal fun deduplicateHomeShelf(shelf: HomeShelf): HomeShelf {
    val uniqueSongs = shelf.songs.distinctBy { it.videoId }
    return if (uniqueSongs.size == shelf.songs.size) shelf else shelf.copy(songs = uniqueSongs)
}

internal fun deduplicateHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> =
    shelves.distinctBy { it.id }.map(::deduplicateHomeShelf)

@HiltViewModel

class HomeViewModel @Inject constructor(

    private val libraryRepository: LibraryRepository,

    private val homeRecommendationRepository: HomeRecommendationRepository,

    private val musicRepository: MusicRepository,

    val playerConnection: PlayerConnection,

    val downloadRepository: DownloadRepository,

    val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,

    val jamController: com.ysiken.music.data.jam.JamController,

    private val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,

    private val playableIndex: com.ysiken.music.core.player.PlayableIndex,

    private val offlineRadioEngine: com.ysiken.music.core.player.OfflineRadioEngine,

    private val feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository,

    @ApplicationScope private val appScope: CoroutineScope,

) : ViewModel() {



    val jamState: StateFlow<com.ysiken.music.data.jam.JamController.JamUiState> = jamController.state



    // "Son Dinlenenler" ANLIK SENKRON DEĞİL (kullanıcı isteği): ekran açılışında

    // bir kez çekilir, yalnız pull-to-refresh ile tazelenir — şarkı değişince

    // bölüm canlı akmaz, dinleme geçmişi gibi davranmaz.

    private val _recentSnapshot = MutableStateFlow<List<SongEntity>>(emptyList())

    val recentSnapshot: StateFlow<List<SongEntity>> = _recentSnapshot.asStateFlow()



    val settings = settingsRepository.settings



    // Performans: Keşfet'teki raf yalnız ilk 15'i gösterir (HomeScreen
    // take(15)). Kök state'e TAM beğeni listesini (≤500) koymak her
    // beğeni/çalma invalidasyonunda tüm listeyi yeniden yayınlıyordu —
    // pencere sorgusu yalnız görünen dilimi akıtır. Tam liste gereken
    // eylemler (kuyruk) zaten likedAll() kullanır.
    val likedSongs = libraryRepository.likedWindow(15).distinctUntilChanged()

    val downloadedSongs = libraryRepository.downloadedWindow(10).distinctUntilChanged()



    val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()

        .map { it.toSet() }

        .flowOn(Dispatchers.Default)

        .distinctUntilChanged()

        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())



    val likedIds: StateFlow<Set<String>> = libraryRepository.likedVideoIds()

        .map { it.toSet() }

        .flowOn(Dispatchers.Default)

        .distinctUntilChanged()

        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())



    val playableOfflineIds: StateFlow<Set<String>> = playableIndex.playableIds



    private val _feedState = MutableStateFlow(HomeFeedUiState())

    val feedState: StateFlow<HomeFeedUiState> = _feedState.asStateFlow()



    private var feedJob: kotlinx.coroutines.Job? = null

    // Nesil sayacı: iptal edilen ESKİ yüklemelerin catch/finally blokları yeni

    // yüklemenin durumunu (isLoading/isRefreshing/error) ezemesin diye.

    private val feedLoadGeneration = java.util.concurrent.atomic.AtomicInteger(0)



    init {

        loadFeed(force = false)

        refreshRecentSnapshot()

        viewModelScope.launch {

            var prev: Boolean? = null

            connectivityPolicy.isEffectiveOffline.collect { offline ->

                val previous = prev

                prev = offline

                if (connectivityShouldTriggerReload(

                        previous = previous,

                        current = offline,

                        loadedOffline = _feedState.value.isOfflineFeed,

                    )

                ) {

                    retryFeed()

                }

            }

        }

    }



    /** Geçmiş anlık görüntüsünü tazeler (açılış + pull-to-refresh). */

    fun refreshRecentSnapshot() {

        viewModelScope.launch {

            _recentSnapshot.value = try {

                libraryRepository.recentlyPlayed(8).first()

            } catch (c: CancellationException) {

                throw c

            } catch (_: Throwable) {

                emptyList()

            }

        }

    }



    fun loadFeed(force: Boolean) {

        val current = _feedState.value

        if (current.isLoading || current.isRefreshing) return

        val generation = feedLoadGeneration.incrementAndGet()

        val offlineNow = connectivityPolicy.isOfflineNow()

        _feedState.update {

            it.copy(

                isRefreshing = force,

                isLoading = current.shelves.isEmpty(),

                isOfflineFeed = offlineNow,

                snapshotSavedAtMs = homeRecommendationRepository.lastSnapshotSavedAtMs,

            )

        }

        feedJob = viewModelScope.launch {

            try {

                val shelves = withContext(Dispatchers.Default) {

                    deduplicateHomeShelves(homeRecommendationRepository.getHomeRecommendations(force))

                }

                if (feedLoadGeneration.get() != generation) return@launch

                _feedState.update {

                    it.copy(

                        isLoading = false,

                        isRefreshing = false,

                        shelves = shelves,

                        error = null,

                        isOfflineFeed = connectivityPolicy.isOfflineNow(),

                        snapshotSavedAtMs = homeRecommendationRepository.lastSnapshotSavedAtMs,

                    )

                }

            } catch (c: CancellationException) {

                throw c

            } catch (_: Throwable) {

                // Hata artık sessizce yutulmaz: raf boşken ekran "Tekrar Dene" hapı

                // gösterir; raf doluysa mevcut içerik korunur (sessiz toparlanma).

                if (feedLoadGeneration.get() != generation) return@launch

                _feedState.update {

                    it.copy(

                        isLoading = false,

                        isRefreshing = false,

                        error = "Öneriler yüklenemedi",

                        isOfflineFeed = connectivityPolicy.isOfflineNow(),

                        snapshotSavedAtMs = homeRecommendationRepository.lastSnapshotSavedAtMs,

                    )

                }

            } finally {

                // İptal (ağ geçişi / yeni istek / ekran kapanışı) DAHİL her durumda

                // yükleme bayrakları sıfırlanır — küre sonsuza dek dönemez.

                // Nesil farklıysa yeni yükleme duruma sahiptir; eski iş dokunmaz.

                if (feedLoadGeneration.get() == generation) {

                    _feedState.update { it.copy(isLoading = false, isRefreshing = false) }

                }

            }

        }

    }



    /**

     * Kilitlenmeden kurtarma: bekleyen işi nesil artırarak geçersiz kılar,

     * bayrakları hemen sıfırlar ve zorunlu taze yükleme başlatır.

     * "Tekrar Dene" ile ağ geçişi (çevrimiçi/çevrimdışı) yolu buradan geçer.

     */

    fun retryFeed() {

        feedLoadGeneration.incrementAndGet()

        feedJob?.cancel()

        feedJob = null

        _feedState.update { it.copy(isLoading = false, isRefreshing = false, error = null) }

        loadFeed(force = true)

    }



    private val _refreshingShelfId = MutableStateFlow<String?>(null)

    val refreshingShelfId: StateFlow<String?> = _refreshingShelfId.asStateFlow()



    fun refreshShelf(shelfId: String) {

        if (_refreshingShelfId.value != null) return

        _refreshingShelfId.value = shelfId

        viewModelScope.launch {

            try {

                val updated = withContext(Dispatchers.Default) {

                    homeRecommendationRepository.refreshShelf(shelfId)?.let(::deduplicateHomeShelf)

                }

                if (updated != null) {

                    _feedState.update { current ->

                        val newShelves = current.shelves.map { if (it.id == shelfId) updated else it }

                        current.copy(shelves = newShelves)

                    }

                }

            } catch (c: CancellationException) {

                throw c

            } catch (e: Exception) {

                android.util.Log.w("HomeViewModel", "Raf yenileme hatası: $shelfId (${e.message})")

            } finally {

                _refreshingShelfId.value = null

            }

        }

    }



    fun play(song: Song) = playerConnection.play(listOf(song), queueTitle = "Son Dinlenenler")



    fun playLiked(songs: List<Song>, startIndex: Int = 0) =

        playerConnection.play(songs, startIndex, "Beğenilen Şarkılar")



    fun playRecent(songs: List<Song>, startIndex: Int = 0) =

        playerConnection.play(songs, startIndex, "Son Dinlenenler")



    /** Görev H: Keşfet raf öğeleri (Hızlı Seçimler + keşif rafları) RADYO tohumlu.

     *  Raf listesi KUYRUĞA GİRMEZ — dokunulan şarkı tek başına çalar, benzer

     *  şarkılar radio(videoId) ile arka planda eklenir (startRadioPipeline). */

    fun startRadio(song: Song) {

        if (connectivityPolicy.isOfflineNow()) {

            appScope.launch {

                val radio = offlineRadioEngine.generateLocalRadio(song.videoId, setOf(song.videoId), 30)

                playerConnection.play(listOf(song) + radio, 0, "${song.title} Radyosu")

            }

        } else {

            startRadioPipeline(

                playerConnection = playerConnection,

                musicRepository = musicRepository,

                song = song,

                scope = appScope,

                feedbackRepository = feedbackRepository,

                offlineRadioEngine = offlineRadioEngine,

            )

        }

    }



    // =========================================================================

    // KRİTİK MİMARİ KURALI (AUDIT & PERFORMANCE GUARD — ASLA DEĞİŞTİRMEYİN):

    // Keşfet / Ana ekrandaki kartlar (Son İndirilenler, Son Dinlenenler, Beğenilenler)

    // ekranda kaydırma performansını (120 FPS) korumak için az sayıda (6-10 kart) çizilir.

    // Ancak kullanıcı bir karta bastığında kuyruk asla sadece bu 6-10 kartla SINIRLANAMAZ!

    // Her zaman veritabanındaki tam liste arka planda (IO) çekilip kuyruğa konur.

    // =========================================================================



    fun playDownloadedFromHome(targetVideoId: String) {

        viewModelScope.launch {

            val full = libraryRepository.downloadedSongsOnce()

                .filter { !it.hidden }

                .map { it.toSong() }

            val index = full.indexOfFirst { it.videoId == targetVideoId }.coerceAtLeast(0)

            playerConnection.play(

                if (full.isNotEmpty()) full else listOfNotNull(libraryRepository.songById(targetVideoId)?.toSong()),

                index,

                "İndirilenler",

            )

        }

    }



    fun playRecentFromHome(targetVideoId: String) {

        viewModelScope.launch {

            val full = libraryRepository.playHistoryAll().first().map { it.toSong() }

            val index = full.indexOfFirst { it.videoId == targetVideoId }.coerceAtLeast(0)

            playerConnection.play(

                if (full.isNotEmpty()) full else listOfNotNull(libraryRepository.songById(targetVideoId)?.toSong()),

                index,

                "Geçmiş",

            )

        }

    }



    fun playLikedFromHome(targetVideoId: String) {

        viewModelScope.launch {

            val full = libraryRepository.likedAll().first().map { it.toSong() }

            val index = full.indexOfFirst { it.videoId == targetVideoId }.coerceAtLeast(0)

            playerConnection.play(

                if (full.isNotEmpty()) full else listOfNotNull(libraryRepository.songById(targetVideoId)?.toSong()),

                index,

                "Beğenilen Şarkılar",

            )

        }

    }



    fun playAll(songs: List<Song>, startIndex: Int = 0, title: String = "Kitaplık") =

        playerConnection.play(songs, startIndex, title)


    private val _importToast = MutableStateFlow<String?>(null)
    val importToast: StateFlow<String?> = _importToast.asStateFlow()

    fun clearImportToast() {
        _importToast.value = null
    }

    fun importHostPlaylist(playlist: com.ysiken.music.data.jam.JamPlaylistItem) {
        if (playlist.songs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val playlistName = "${playlist.name} (Jam)"
            val playlistId = libraryRepository.createPlaylist(playlistName)
            val songs = playlist.songs.map { item ->
                com.ysiken.music.domain.model.Song(
                    videoId = item.videoId,
                    title = item.title,
                    artist = item.artist,
                    thumbnail = item.thumbnail,
                    durationSec = item.durationSec,
                )
            }
            libraryRepository.addToPlaylistBatch(playlistId, songs)
            _importToast.value = "'$playlistName' kitaplığına eklendi (${songs.size} şarkı)"
        }
    }

    fun importHostLikedSongs(hostName: String, likedList: List<com.ysiken.music.data.jam.JamSongItem>) {
        if (likedList.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val playlistName = "$hostName'ın Beğendikleri (Jam)"
            val playlistId = libraryRepository.createPlaylist(playlistName)
            val songs = likedList.map { item ->
                com.ysiken.music.domain.model.Song(
                    videoId = item.videoId,
                    title = item.title,
                    artist = item.artist,
                    thumbnail = item.thumbnail,
                    durationSec = item.durationSec,
                )
            }
            libraryRepository.addToPlaylistBatch(playlistId, songs)
            _importToast.value = "'$playlistName' kitaplığına eklendi (${songs.size} şarkı)"
        }
    }
}
