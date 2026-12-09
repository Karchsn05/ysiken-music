package com.ysiken.music.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.database.SearchHistoryEntity
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.ui.startRadioPipeline
import kotlinx.coroutines.CoroutineScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

// REV11 A: istemci-tarafı pencere — tek çatı listede bir seferde görünür satır
// sayısı (10-15 bandının ortası). Kaydırmada SEARCH_PAGE_WINDOW adımıyla büyür;
// pencere tükendiğinde YTM continuation çekilir (REV2 dersi: ağ maliyeti
// pencereyle doğal sınırlandı).
const val SEARCH_PAGE_WINDOW = 12

/**
 * REV14 Görev 1: YouTube Music standart filtre seti (kullanıcı onaylı).
 */
enum class SearchFilter(val title: String, val params: String) {
    SONGS("Şarkılar", "EgWKAQIIAWoSEAUQCRADEAoQBBAQEA4QFRAR"),
    VIDEOS("Klipler & Canlı", "EgWKAQIQAWoSEAUQAxAJEAoQBBAVEA4QEBAR"),
    ALBUMS("Albümler", "EgWKAQIYAWoSEAUQCRADEAoQBBAQEA4QFRAR"),
    ARTISTS("Sanatçılar", "EgWKAQIgAWoSEAUQCRADEAoQBBAQEA4QFRAR"),
    PLAYLISTS("Çalma Listeleri", "EgeKAQQoAEABahIQBRAJEAMQChAEEBAQDhAVEBE="),
}

enum class SearchSortOrder(val title: String, val params: String?) {
    RELEVANCE("En Alakalı", null),
    POPULAR("En Popüler", "CAMSAhAB"),
    LATEST("Son Yüklenen", "CAISAhAB"),
}

@androidx.compose.runtime.Immutable
data class SearchState(
    val sortOrder: SearchSortOrder = SearchSortOrder.RELEVANCE,
    val query: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val result: SearchResult? = null,
    // REV12 A: Anında arama önerileri (Suggestions API)
    val suggestions: List<String> = emptyList(),
    val visibleCount: Int = SEARCH_PAGE_WINDOW,
    // SESLE ŞARKI BULMA: yüzen mikrofon katmanı kayıt+tanıma sürerken açık,
    // hata mesajı (izin reddi / tanınamadı / ağ) ayrı tutulur.
    val recognizing: Boolean = false,
    val recognitionError: String? = null,
    val canRetryWithHeadphone: Boolean = false,
    // Tanınan parça + kendi aramamızda eşleşen şarkı ("Buldum" kartı).
    val recognizedTrack: com.ysiken.music.data.recognition.RecognizedTrack? = null,
    val recognizedSong: Song? = null,
    // REV14 Görev 1: Filtrelenmiş arama durumu
    val selectedFilter: SearchFilter? = null,
    val filteredShelf: com.ysiken.music.domain.model.Shelf? = null,
    val filterLoading: Boolean = false,
    val precomputedSongs: List<Song> = emptyList(),
    val precomputedLyricSongs: List<Song> = emptyList(),
    val isOfflineSearch: Boolean = false,
)

/**
 * WP-06 — rıza yoksa tanıma BAŞLAMAZ: kapı kararı saf fonksiyondur; metin
 * [com.ysiken.music.R.string.shazam_consent_required] ile aynıdır (servis
 * kaynağı oradan okur).
 */
internal const val SHAZAM_CONSENT_REQUIRED_MESSAGE =
    "Şarkı tanıma için önce Ayarlar ekranından Shazam ile tanıma iznini aç"

internal sealed interface ShazamRecognitionGate {
    data object Allowed : ShazamRecognitionGate
    data class Blocked(val message: String) : ShazamRecognitionGate
}

internal fun shazamRecognitionGate(consentGranted: Boolean): ShazamRecognitionGate =
    if (consentGranted) {
        ShazamRecognitionGate.Allowed
    } else {
        ShazamRecognitionGate.Blocked(SHAZAM_CONSENT_REQUIRED_MESSAGE)
    }

internal class SearchGeneration {
    private var value = 0L

    fun next(): Long = ++value

    fun current(): Long = value

    fun isCurrent(generation: Long): Boolean = generation == value
}

internal fun SearchState.withQueryChange(query: String): SearchState {
    val changed = query != this.query
    return copy(
        query = query,
        error = null,
        loading = if (changed) false else loading,
        loadingMore = if (changed) false else loadingMore,
        filterLoading = if (changed) false else filterLoading,
        result = if (changed) null else result,
        filteredShelf = if (changed) null else filteredShelf,
        precomputedSongs = if (changed) emptyList() else precomputedSongs,
        precomputedLyricSongs = if (changed) emptyList() else precomputedLyricSongs,
        suggestions = if (changed) emptyList() else suggestions,
        isOfflineSearch = if (changed) false else isOfflineSearch,
        visibleCount = if (changed) SEARCH_PAGE_WINDOW else visibleCount,
    )
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    val playerConnection: PlayerConnection,
    val downloadRepository: DownloadRepository,
    private val lyricsRepository: com.ysiken.music.data.lyrics.LyricsRepository,
    private val recognitionManager: com.ysiken.music.data.recognition.SongRecognitionManager,
    // WP-06: tanıma öncesi rıza kapısı bu akıştan okunur (varsayılan kapalı).
    private val settingsRepository: SettingsRepository,
    // REV11 A: satır-altı dinlenme sayısının KALICI cache'i (süreç yeniden
    // başlasın da kalan; oynatıcı hattından bağımsız, PlayerViewModel'e DOKUNULMADI).
    private val viewCountCache: com.ysiken.music.data.player.ViewCountCache,
    private val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,
    private val playableIndex: com.ysiken.music.core.player.PlayableIndex,
    private val feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository,
    private val offlineRadioEngine: com.ysiken.music.core.player.OfflineRadioEngine,
    private val deviceAudioRepository: com.ysiken.music.data.local.DeviceAudioRepository,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    companion object {
        /** LRCLIB söz eşleşmeleri tek listenin ALTINDA bu başlıkla ayrılır (L-R11-1). */
        const val LYRICS_SHELF_TITLE = "Sözlerinden Bulunanlar"

        /** REV2 maliyet dersi: arama başına viewCount AĞ isteği bu kadarı aşamaz.
         *  Cache-hit'ler sayılmaz; bütçe bitince satırlar parsed playCount'a düşer. */
        private const val VIEW_COUNT_BUDGET_PER_SEARCH = 30

        /** Eşzamanlı viewCount isteği üst sınırı (söz-zenginleştirmedeki Semaphore dili). */
        private const val VIEW_COUNT_PARALLELISM = 3
    }

    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    val history: StateFlow<List<SearchHistoryEntity>> =
        libraryRepository.searchHistory().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    val playableOfflineIds: StateFlow<Set<String>> = playableIndex.playableIds

    private var searchJob: Job? = null
    private var paginationJob: Job? = null
    private var voiceJob: Job? = null
    private var suggestionJob: Job? = null
    private val searchGeneration = SearchGeneration()
    private val seenContinuations = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun beginSearchGeneration(): Long {
        searchJob?.cancel()
        paginationJob?.cancel()
        searchJob = null
        paginationJob = null
        seenContinuations.clear()
        return searchGeneration.next()
    }

    private fun isCurrentSearch(generation: Long): Boolean = searchGeneration.isCurrent(generation)

    // --- REV11 A: satır-altı dinlenme sayısı hattı (tembel + cache'li) ---
    // Yalnız GÖRÜNEN satırlar için istek: LazyColumn satırı bileşimde
    // ensureViewCount(videoId) çağırır. Cache'liyse İSTEK ATILMAZ (sadece yayınlar).
    private val _viewCounts = MutableStateFlow<Map<String, Long>>(emptyMap())
    val viewCounts: StateFlow<Map<String, Long>> = _viewCounts.asStateFlow()

    private val countsInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val countsFetched = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val countLimiter = Semaphore(VIEW_COUNT_PARALLELISM)
    private var countBudget = VIEW_COUNT_BUDGET_PER_SEARCH

    /** Görünen satır için dinlenme sayısını garanti eder: cache'te VARSA istek
     *  atılmadan akışa yayınlanır; yoksa bütçe + in-flight + "bir kez" guard'larıyla
     *  ağ isteği açılır. Gövde PlayerViewModel.requestPlayCount deseninin arama
     *  hattına uyarlanmış hâli; oynatıcı tarafı HİÇBİR ŞEKİLDE değişmedi. */
    fun ensureViewCount(videoId: String) {
        if (videoId.isBlank()) return
        val cached = viewCountCache.get(videoId)
        if (cached != null && cached > 0) {
            countsFetched.add(videoId)
            if (_viewCounts.value[videoId] != cached) {
                _viewCounts.update { it + (videoId to cached) }
            }
            return
        }
        if (connectivityPolicy.isOfflineNow()) return
        if (videoId in countsFetched || videoId in countsInFlight) return
        if (countBudget <= 0) return // REV2 dersi: arama başına istek tavanı
        if (!countsInFlight.add(videoId)) return
        countBudget--
        viewModelScope.launch {
            try {
                countLimiter.withPermit {
                    musicRepository.viewCount(videoId)
                        .onSuccess { count ->
                            if (count > 0) {
                                // "Bir kez" işareti yalnız BAŞARILI yanıtta — başarısız
                                // istek satıra dönüldüğünde yeniden denenir.
                                countsFetched.add(videoId)
                                viewCountCache.put(videoId, count)
                                _viewCounts.update { it + (videoId to count) }
                            }
                        }
                }
            } finally {
                countsInFlight.remove(videoId)
            }
        }
    }

    fun selectSortOrder(order: SearchSortOrder) {
        if (_state.value.sortOrder == order) return
        _state.update { it.copy(sortOrder = order) }
        val query = _state.value.query.trim()
        if (query.isNotEmpty()) {
            submit()
        }
    }

    fun onQueryChange(query: String) {
        val changed = query != _state.value.query
        val generation = if (changed) beginSearchGeneration() else searchGeneration.current()
        _state.update { it.withQueryChange(query) }
        suggestionJob?.cancel()
        val trimmed = query.trim()
        if (connectivityPolicy.isOfflineNow()) {
            _state.update { it.copy(suggestions = emptyList()) }
            if (trimmed.length >= 2) {
                searchJob = viewModelScope.launch {
                    kotlinx.coroutines.delay(180)
                    if (isCurrentSearch(generation)) performLocalOfflineSearch(trimmed, generation)
                }
            } else if (trimmed.isEmpty()) {
                _state.update {
                    it.copy(
                        result = null,
                        filteredShelf = null,
                        precomputedSongs = emptyList(),
                        precomputedLyricSongs = emptyList(),
                        isOfflineSearch = false,
                        loading = false,
                        error = null,
                    )
                }
            }
            return
        }
        if (trimmed.isEmpty() || _state.value.result != null) {
            _state.update { it.copy(suggestions = emptyList()) }
        } else {
            suggestionJob = viewModelScope.launch {
                kotlinx.coroutines.delay(180)
                musicRepository.searchSuggestions(trimmed)
                    .onSuccess { list ->
                        if (isCurrentSearch(generation) &&
                            _state.value.query.trim() == trimmed &&
                            _state.value.result == null
                        ) {
                            _state.update { it.copy(suggestions = list) }
                        }
                    }
            }
        }
    }

    fun selectSuggestion(suggestion: String) {
        onQueryChange(suggestion)
        submit()
    }

    fun clearResults() {
        beginSearchGeneration()
        suggestionJob?.cancel()
        _state.update {
            it.copy(
                query = "",
                result = null,
                filteredShelf = null,
                precomputedSongs = emptyList(),
                precomputedLyricSongs = emptyList(),
                isOfflineSearch = false,
                loading = false,
                loadingMore = false,
                filterLoading = false,
                selectedFilter = null,
                visibleCount = SEARCH_PAGE_WINDOW,
                error = null,
                suggestions = emptyList(),
            )
        }
    }

    /**
     * REV14 Görev 1: Tek tuşla akıllı arama filtreleri (Şarkılar, Albümler, Sanatçılar, Çalma Listeleri).
     * Seçili çipe tekrar tıklandığında filtre kalkar ve genel arama sonuçlarına dönülür.
     */
    fun selectFilter(filter: SearchFilter) {
        val current = _state.value
        val query = current.query.trim()
        val generation = beginSearchGeneration()
        if (current.selectedFilter == filter) {
            _state.update {
                it.copy(
                    selectedFilter = null,
                    filteredShelf = null,
                    filterLoading = false,
                    loadingMore = false,
                    error = null,
                    visibleCount = SEARCH_PAGE_WINDOW,
                )
            }
            if (query.isNotEmpty() && current.result == null && !connectivityPolicy.isOfflineNow()) {
                submit()
            } else if (query.isNotEmpty() && connectivityPolicy.isOfflineNow() && current.result == null) {
                performLocalOfflineSearch(query, generation)
            }
            return
        }
        if (connectivityPolicy.isOfflineNow()) {
            _state.update {
                it.copy(
                    selectedFilter = filter,
                    filteredShelf = null,
                    filterLoading = false,
                    loadingMore = false,
                    error = null,
                    visibleCount = SEARCH_PAGE_WINDOW,
                )
            }
            if (query.isNotEmpty()) {
                performLocalOfflineSearch(query, generation)
            }
            return
        }
        _state.update {
            it.copy(
                selectedFilter = filter,
                filteredShelf = null,
                filterLoading = query.isNotEmpty(),
                loadingMore = false,
                error = null,
                visibleCount = SEARCH_PAGE_WINDOW,
            )
        }
        if (query.isEmpty()) return

        searchJob = viewModelScope.launch {
            musicRepository.searchFiltered(query, filter.params)
                .onSuccess { shelf ->
                    if (!isCurrentSearch(generation)) return@onSuccess
                    val finalShelf = shelf?.deduplicated()?.let { deduped ->
                        if (filter == SearchFilter.SONGS || filter == SearchFilter.VIDEOS) {
                            val ranked = withContext(Dispatchers.Default) {
                                com.ysiken.music.data.search.SearchRanker.rank(query, deduped.songs)
                            }
                            deduped.copy(songs = ranked)
                        } else {
                            deduped
                        }
                    }
                    if (isCurrentSearch(generation)) {
                        _state.update { it.copy(filterLoading = false, filteredShelf = finalShelf, error = null) }
                    }
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t // WP-09 S1: iptal hata durumuna düşmez
                    if (!isCurrentSearch(generation)) return@onFailure
                    android.util.Log.w("SearchViewModel", "searchFiltered fail: ${t.message}")
                    _state.update {
                        it.copy(
                            filterLoading = false,
                            filteredShelf = null,
                            error = friendlySearchError(t),
                        )
                    }
                }
        }
    }

    fun submit() {
        val query = _state.value.query.trim()
        if (query.isEmpty()) return
        val generation = beginSearchGeneration()
        suggestionJob?.cancel()
        val offline = connectivityPolicy.isOfflineNow()
        _state.update {
            it.copy(
                loading = true,
                loadingMore = false,
                filterLoading = false,
                error = null,
                result = null,
                precomputedSongs = emptyList(),
                precomputedLyricSongs = emptyList(),
                filteredShelf = null,
                suggestions = emptyList(),
                visibleCount = SEARCH_PAGE_WINDOW,
                isOfflineSearch = offline,
            )
        }
        if (offline) {
            performLocalOfflineSearch(query, generation)
            return
        }
        val filter = _state.value.selectedFilter
        countBudget = VIEW_COUNT_BUDGET_PER_SEARCH // yeni aramada istek bütçesi sıfırlanır
        searchJob = viewModelScope.launch {
            if (filter != null) {
                musicRepository.searchFiltered(query, filter.params)
                    .onSuccess { shelf ->
                        if (!isCurrentSearch(generation)) return@onSuccess
                        val finalShelf = shelf?.deduplicated()?.let { deduped ->
                            if (filter == SearchFilter.SONGS || filter == SearchFilter.VIDEOS) {
                                val ranked = withContext(Dispatchers.Default) {
                                    com.ysiken.music.data.search.SearchRanker.rank(query, deduped.songs)
                                }
                                deduped.copy(songs = ranked)
                            } else {
                                deduped
                            }
                        }
                        if (isCurrentSearch(generation)) {
                            _state.update { it.copy(loading = false, filteredShelf = finalShelf, isOfflineSearch = false) }
                            libraryRepository.addSearchHistory(query)
                        }
                    }
                    .onFailure { t ->
                        if (t is CancellationException) throw t // WP-09 S1: iptal yerel fallback'e düşmez
                        if (!isCurrentSearch(generation)) return@onFailure
                        if (!fallbackToLocalSongsOnFailure(query, filter, generation)) {
                            _state.update { it.copy(loading = false, error = friendlySearchError(t)) }
                        }
                    }
            } else {
                musicRepository.search(query, _state.value.sortOrder.params)
                    .onSuccess { rawResult ->
                        if (!isCurrentSearch(generation)) return@onSuccess
                        val currentSortOrder = _state.value.sortOrder
                        val rankedShelves = withContext(Dispatchers.Default) {
                            rawResult.shelves.map { rawShelf ->
                                val shelf = rawShelf.deduplicated()
                                if (shelf.title != LYRICS_SHELF_TITLE) {
                                    when (currentSortOrder) {
                                        SearchSortOrder.RELEVANCE -> shelf.copy(songs = com.ysiken.music.data.search.SearchRanker.rank(query, shelf.songs))
                                        SearchSortOrder.POPULAR -> shelf.copy(songs = shelf.songs.sortedByDescending { it.playCount })
                                        SearchSortOrder.LATEST -> shelf
                                    }
                                } else {
                                    shelf
                                }
                            }
                        }
                        val result = rawResult.copy(shelves = rankedShelves)
                        val (pSongs, pLyrics) = extractPrecomputedSongs(result, query, currentSortOrder)
                        if (isCurrentSearch(generation)) _state.update {
                            it.copy(
                                loading = false,
                                result = result,
                                precomputedSongs = pSongs,
                                precomputedLyricSongs = pLyrics,
                                isOfflineSearch = false,
                            )
                        }
                        if (isCurrentSearch(generation)) libraryRepository.addSearchHistory(query)
                        // SÖZDEN ŞARKI BULMA: YTM zayıf yanıt verdiyse (<5 şarkı) sorgu
                        // muhtemelen bir söz parçasıdır — LRCLIB'ten şarkı adayları
                        // çıkarılıp YTM'de gerçek şarkılara çevrilir (dürüst eşleşme).
                        val songs = result.shelves.flatMap { it.songs }
                        if (songs.size < 5) {
                            launch { enrichWithLyricMatches(query, generation) }
                        }
                    }
                    .onFailure { t ->
                        if (t is CancellationException) throw t // WP-09 S1: iptal yerel fallback'e düşmez
                        if (!isCurrentSearch(generation)) return@onFailure
                        // E8 (REV9/P2-4) + E.19: ağ araması hata verirse yerel eşleşmeler varsa göster.
                        if (!fallbackToLocalSongsOnFailure(query, null, generation)) {
                            _state.update { it.copy(loading = false, error = friendlySearchError(t)) }
                        }
                    }
            }
        }
    }

    private suspend fun searchLocalAndDeviceSongs(query: String): List<Song> =
        withContext(Dispatchers.IO) {
            val dbSongs = runCatching { libraryRepository.searchLocalSongs(query, 40) }
                .onFailure { if (it is CancellationException) throw it } // WP-09 S1: yerel arama iptali yutulmaz
                .getOrDefault(emptyList())
                .map { it.toSong() }
                .filter { playableIndex.isPlayable(it.videoId) }
            val deviceSongs = if (deviceAudioRepository.hasReadPermission()) {
                runCatching { deviceAudioRepository.queryTracks(query) }
                    .onFailure { if (it is CancellationException) throw it } // WP-09 S1: cihaz arama iptali yutulmaz
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            (dbSongs + deviceSongs).distinctBy { it.videoId }
        }

    private suspend fun fallbackToLocalSongsOnFailure(
        query: String,
        filter: SearchFilter?,
        generation: Long,
    ): Boolean {
        val songs = searchLocalAndDeviceSongs(query)
        if (!isCurrentSearch(generation) || songs.isEmpty()) return false
        val shelf = com.ysiken.music.domain.model.Shelf(
            title = "Kitaplığında Bulunanlar (${songs.size})",
            songs = songs,
            albums = emptyList(),
            artists = emptyList(),
            playlists = emptyList(),
        )
        val result = SearchResult(shelves = listOf(shelf), continuation = null)
        _state.update {
            it.copy(
                loading = false,
                isOfflineSearch = true,
                result = result,
                filteredShelf = if (filter != null) shelf else null,
                precomputedSongs = songs,
                precomputedLyricSongs = emptyList(),
                visibleCount = maxOf(SEARCH_PAGE_WINDOW, songs.size),
                error = null,
            )
        }
        return true
    }

    private fun performLocalOfflineSearch(query: String, generation: Long) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        _state.update {
            it.copy(
                loading = true,
                error = null,
                suggestions = emptyList(),
                isOfflineSearch = true,
                visibleCount = SEARCH_PAGE_WINDOW,
            )
        }
        searchJob = viewModelScope.launch {
            val songs = searchLocalAndDeviceSongs(trimmed)
            if (!isCurrentSearch(generation)) return@launch
            val shelf = com.ysiken.music.domain.model.Shelf(
                title = "Kitaplığında Bulunanlar (${songs.size})",
                songs = songs,
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
            )
            val result = if (songs.isNotEmpty()) {
                SearchResult(shelves = listOf(shelf), continuation = null)
            } else {
                SearchResult(shelves = emptyList(), continuation = null)
            }
            _state.update {
                it.copy(
                    loading = false,
                    isOfflineSearch = true,
                    result = result,
                    filteredShelf = if (it.selectedFilter != null) shelf else null,
                    precomputedSongs = songs,
                    precomputedLyricSongs = emptyList(),
                    visibleCount = maxOf(SEARCH_PAGE_WINDOW, songs.size),
                    error = if (songs.isEmpty()) "Çevrimdışı kitaplıkta \"$trimmed\" bulunamadı" else null,
                )
            }
        }
    }

    /**
     * E8 (REV9/P2-4): arama hatası → Türkçe kısa mesaj (SearchViewModel.kt:194
     * userMessage deseniyle aynı politika). Ağ kökleri anlamlı mesaja eşlenir;
     * kalanlar nötr fallback. Ham mesaj her durumda Log.w'ye yazılır.
     */
    private fun friendlySearchError(t: Throwable): String {
        android.util.Log.w("SearchViewModel", "arama hatası: ${t.message}")
        val root = generateSequence(t as Throwable?) { it.cause }.last()
        return when (root) {
            is java.net.UnknownHostException -> "İnternet yok — bağlantını kontrol et"
            is java.net.SocketTimeoutException,
            is java.net.ConnectException,
            is javax.net.ssl.SSLException,
            is java.io.IOException -> "Bağlantı kurulamadı — birazdan tekrar dene"
            else -> "Arama başarısız — tekrar dene"
        }
    }

    /** LRCLIB söz eşleşmelerini gerçek YTM şarkılarına çevirip sonuca ekler. */
    private suspend fun enrichWithLyricMatches(query: String, generation: Long) {
        val matches = runCatching { lyricsRepository.findTracksByLyrics(query) }
            .onFailure { if (it is CancellationException) throw it } // WP-09 S1: söz arama iptali yutulmaz
            .getOrDefault(emptyList())
        if (!isCurrentSearch(generation) || matches.isEmpty()) return
        // Hız fix'i: eski döngü 8 adayı TEK TEK (sıralı) arıyordu. Artık aday limiti 4,
        // her aday async ile PARALEL aranır, eşzamanlılık Semaphore(2) ile sınırlı.
        // Sonuçlar orijinal eşleşme sırasına göre birleştirilir — skorlama/sıralama
        // sözleşmesi (kind=="Şarkı" üstte, sonra playCount) değişmez.
        val perMatch: List<List<Song>> = coroutineScope {
            val semaphore = Semaphore(2)
            matches.take(4).map { match ->
                async {
                    semaphore.withPermit {
                        musicRepository.search("${match.artistName} ${match.trackName}")
                            .getOrNull()
                            ?.shelves
                            ?.flatMap { it.songs }
                            ?.filter { it.kind == "Şarkı" || it.kind == null }
                            ?.distinctBy { it.videoId }
                            ?.take(3)
                            .orEmpty()
                    }
                }
            }.awaitAll()
        }
        val added = perMatch.flatten().distinctBy { it.videoId }
        if (!isCurrentSearch(generation) || added.isEmpty()) return
        _state.update { state ->
            val current = state.result ?: return@update state
            val existing = current.shelves.flatMap { it.songs }.map { it.videoId }.toSet()
            val fresh = added.filter { it.videoId !in existing }
            if (fresh.isEmpty()) return@update state
            val lyricsShelf = com.ysiken.music.domain.model.Shelf(
                title = LYRICS_SHELF_TITLE,
                songs = fresh,
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
            )
            val newResult = current.copy(shelves = current.shelves + lyricsShelf)
            val (pSongs, pLyrics) = extractPrecomputedSongs(newResult, query)
            state.copy(
                result = newResult,
                precomputedSongs = pSongs,
                precomputedLyricSongs = pLyrics,
            )
        }
    }

    // --- SESLE ŞARKI BULMA (gerçek parmak izi — Shazam protokolü, anahtar yok) ---

    /** Kulaklık veya harici ses çıkışı bağlı mı? */
    fun isHeadphoneConnected(): Boolean = recognitionManager.isHeadphoneConnected()

    /** Mikrofon tuşuna basıldı; RECORD_AUDIO izni UI'da verilmiş olmalı. Cihaz mikrofonuyla tanır. */
    fun onMicPressed() {
        startVoiceSearch(preferHeadphoneCapture = false)
    }

    /** Kulaklıkta çalan şarkıyı bul butonu tetiklendi; MediaProjection FGS onayından sonra dahili sesi yakalar. */
    fun onHeadphoneRecognitionPressed() {
        startVoiceSearch(preferHeadphoneCapture = true)
    }

    fun onMicPermissionDenied() {
        _state.update {
            it.copy(
                recognitionError = "Mikrofon izni reddedildi — sistem ayarlarından izin ver",
                canRetryWithHeadphone = false,
            )
        }
    }

    private fun startVoiceSearch(preferHeadphoneCapture: Boolean = false) {
        if (_state.value.recognizing) return
        _state.update {
            it.copy(
                recognizing = true,
                recognitionError = null,
                canRetryWithHeadphone = false,
                recognizedTrack = null,
                recognizedSong = null,
            )
        }
        voiceJob = viewModelScope.launch {
            // WP-06 rıza kapısı: izin yoksa recognize ÇAĞRILMAZ; kullanıcı
            // Ayarlar'daki anahtara yönlendirilir ve tanıma durumu temizlenir.
            val gate = shazamRecognitionGate(settingsRepository.settings.first().shazamConsent)
            if (gate is ShazamRecognitionGate.Blocked) {
                _state.update {
                    it.copy(
                        recognizing = false,
                        recognitionError = gate.message,
                        canRetryWithHeadphone = false,
                        recognizedTrack = null,
                        recognizedSong = null,
                    )
                }
                return@launch
            }
            recognitionManager.recognize(preferHeadphoneCapture = preferHeadphoneCapture)
                .onSuccess { track ->
                    _state.update { it.copy(recognizing = false, canRetryWithHeadphone = false) }
                    // Tanınan parça KENDİ Innertube aramamızda aranır (uygulamanın
                    // mevcut arama akışı; dış arama yok) ve "Buldum" kartı kurulur.
                    onQueryChange("${track.title} ${track.artist}")
                    submit()
                    val resolvedState = kotlinx.coroutines.withTimeoutOrNull(12_000) {
                        _state.first { st -> !st.loading && (st.result != null || st.filteredShelf != null || st.error != null) }
                    }
                    val song = (resolvedState?.result?.shelves ?: listOfNotNull(resolvedState?.filteredShelf))
                        .flatMap { it.songs }
                        .firstOrNull { it.kind == "Şarkı" || it.kind == null }
                    _state.update { it.copy(recognizedTrack = track, recognizedSong = song) }
                }
                .onFailure { t ->
                    // Kullanıcı iptali hata kartı AÇMAZ (yüzen katman zaten kapanıyor).
                    val cancelled = t is kotlinx.coroutines.CancellationException ||
                        (t as? com.ysiken.music.data.recognition.SongRecognitionException)?.isCancellation == true
                    _state.update { st ->
                        if (cancelled) {
                            st.copy(recognizing = false, canRetryWithHeadphone = false)
                        } else {
                            val isHeadphone = !preferHeadphoneCapture && recognitionManager.isHeadphoneConnected()
                            val msg = if (isHeadphone) {
                                "Şarkı bulunamadı. Kulaklık takıyorsanız bir de böyle deneyelim mi?"
                            } else {
                                (t as? com.ysiken.music.data.recognition.SongRecognitionException)?.userMessage
                                    ?: "Tanıma başarısız — tekrar dene"
                            }
                            st.copy(
                                recognizing = false,
                                recognitionError = msg,
                                canRetryWithHeadphone = isHeadphone,
                            )
                        }
                    }
                }
        }
    }

    /** "Buldum" kartı: tanınan şarkıyı kendi oynatıcımızda çalar. */
    fun playRecognizedTrack() {
        val song = _state.value.recognizedSong ?: return
        playerConnection.play(listOf(song))
    }

    /** "Buldum" kartı: tanınan şarkıyı kuyruğun sonuna ekler. */
    fun queueRecognizedTrack() {
        val song = _state.value.recognizedSong ?: return
        playerConnection.addToQueue(song)
    }

    fun dismissRecognizedTrack() {
        _state.update { it.copy(recognizedTrack = null, recognizedSong = null) }
    }

    /** Yüzen katmandaki iptal dokunuşu: kaydı kes, işi bitir, hata kartı açma. */
    fun cancelVoiceSearch() {
        recognitionManager.cancelRecording()
        voiceJob?.cancel()
        voiceJob = null
        _state.update { it.copy(recognizing = false, canRetryWithHeadphone = false) }
    }

    fun dismissRecognitionError() {
        _state.update { it.copy(recognitionError = null, canRetryWithHeadphone = false) }
    }

    /** REV11 A: tek çatı liste için yüklü şarkı sayısı — söz-bölümü hariç
     *  (o bölüm ana pencerenin altında ayrı akar, pencereye girmez). */
    private fun mainSongCount(result: SearchResult): Int =
        result.shelves
            .filter { it.title != LYRICS_SHELF_TITLE }
            .flatMap { it.songs }
            .distinctBy { it.videoId }
            .size

    /** REV11 A — iki kademeli sayfalama:
     *  1) Yüklü ama gösterilmemiş şarkı varsa AĞ İSTEĞİ YOK; pencere 12'şer büyür.
     *  2) Pencere tükendiğinde YTM continuation çekilir. Duplicate guard AYNEN:
     *  birleştirme `distinctBy { videoId }` ile — geçmişte aynı videoId tekrarı
     *  LazyColumn key çakışması çökertmişti, koruma zayıflatılmaz. */
    fun loadMore() {
        val current = _state.value
        if (current.loadingMore) return

        val filter = current.selectedFilter
        if (filter != null) {
            val shelf = current.filteredShelf ?: return
            if (filter == SearchFilter.SONGS || filter == SearchFilter.VIDEOS) {
                val loaded = shelf.songs.size
                if (current.visibleCount < loaded) {
                    _state.update {
                        it.copy(visibleCount = minOf(it.visibleCount + SEARCH_PAGE_WINDOW, loaded))
                    }
                    return
                }
            }
            val continuation = shelf.continuation ?: return
            if (!seenContinuations.add(continuation)) {
                _state.update { s ->
                    if (s.filteredShelf?.continuation == continuation) {
                        s.copy(filteredShelf = s.filteredShelf.copy(continuation = null))
                    } else s
                }
                return
            }
            val generation = searchGeneration.current()
            val query = current.query.trim()
            _state.update { it.copy(loadingMore = true) }
            paginationJob = viewModelScope.launch {
                musicRepository.searchContinuation(continuation, filter.params)
                    .onSuccess { more ->
                        if (!isCurrentSearch(generation)) return@onSuccess
                        if (more != null) {
                            val existing = _state.value.filteredShelf
                            if (existing == null || existing.continuation != continuation) {
                                _state.update { s ->
                                    if (isCurrentSearch(generation)) s.copy(loadingMore = false) else s
                                }
                                return@onSuccess
                            }
                            val updatedShelf = withContext(Dispatchers.Default) {
                                val existingSongIds = existing.songs.map { it.videoId }.toSet()
                                val freshSongs = more.songs
                                    .filter { it.videoId !in existingSongIds }
                                    .distinctBy { it.videoId }
                                val rankedFresh = if (filter == SearchFilter.SONGS || filter == SearchFilter.VIDEOS) {
                                    com.ysiken.music.data.search.SearchRanker.rank(query, freshSongs)
                                } else freshSongs
                                val combinedSongs = existing.songs + rankedFresh

                                val combinedAlbums = (existing.albums + more.albums).distinctBy { it.browseId }
                                val combinedArtists = (existing.artists + more.artists).distinctBy { it.browseId }
                                val combinedPlaylists = (existing.playlists + more.playlists).distinctBy { it.playlistId }
                                val nextCont = nextContinuationToken(more.continuation, seenContinuations)

                                existing.copy(
                                    songs = combinedSongs,
                                    albums = combinedAlbums,
                                    artists = combinedArtists,
                                    playlists = combinedPlaylists,
                                    continuation = nextCont,
                                )
                            }
                            if (isCurrentSearch(generation)) {
                                _state.update { s ->
                                    if (s.filteredShelf?.continuation != continuation) s.copy(loadingMore = false) else s.copy(
                                        loadingMore = false,
                                        visibleCount = s.visibleCount + SEARCH_PAGE_WINDOW,
                                        filteredShelf = updatedShelf,
                                    )
                                }
                            }
                        } else {
                            if (isCurrentSearch(generation)) _state.update { s ->
                                val existing = s.filteredShelf
                                if (existing?.continuation != continuation) s.copy(loadingMore = false) else
                                    s.copy(loadingMore = false, filteredShelf = existing.copy(continuation = null))
                            }
                        }
                    }
                    .onFailure { t ->
                        if (t is CancellationException) throw t // WP-09 S1: iptal sayfalama işini sürdürmez
                        if (isCurrentSearch(generation)) _state.update { s -> s.copy(loadingMore = false) }
                    }
            }
            return
        }

        val result = current.result ?: return

        val loaded = mainSongCount(result)
        android.util.Log.d(
            "SearchViewCount",
            "loadMore visible=${current.visibleCount} loaded=$loaded cont=${result.continuation != null}",
        )
        if (current.visibleCount < loaded) {
            _state.update {
                it.copy(visibleCount = minOf(it.visibleCount + SEARCH_PAGE_WINDOW, loaded))
            }
            return
        }

        val continuation = result.continuation ?: return
        if (!seenContinuations.add(continuation)) {
            _state.update { s ->
                if (s.result?.continuation == continuation) {
                    s.copy(result = s.result.copy(continuation = null))
                } else s
            }
            return
        }
        val generation = searchGeneration.current()
        val query = current.query.trim()
        val activeFilterParams = current.sortOrder.params.orEmpty()
        val currentSortOrder = current.sortOrder
        _state.update { it.copy(loadingMore = true) }
        paginationJob = viewModelScope.launch {
            musicRepository.searchContinuation(continuation, activeFilterParams)
                .onSuccess { more ->
                    if (!isCurrentSearch(generation)) return@onSuccess
                    android.util.Log.d(
                        "SearchViewCount",
                        "loadMore-ok songs=${more?.songs?.size} nextCont=${more?.continuation != null}",
                    )
                    val res = _state.value.result
                    if (res == null || res.continuation != continuation) {
                        _state.update { s ->
                            if (isCurrentSearch(generation)) s.copy(loadingMore = false) else s
                        }
                        return@onSuccess
                    }
                    if (more != null && more.songs.isNotEmpty()) {
                        val existingPrecomputed = _state.value.precomputedSongs
                        val existingLyrics = _state.value.precomputedLyricSongs
                        val computed = withContext(Dispatchers.Default) {
                            appendUnfilteredSearchPage(
                                existing = res,
                                existingPrecomputed = existingPrecomputed.ifEmpty {
                                    extractPrecomputedSongs(res, query, currentSortOrder).first
                                },
                                existingLyrics = existingLyrics,
                                page = more,
                                query = query,
                                sortOrder = currentSortOrder,
                                seenContinuations = seenContinuations,
                            )
                        }
                        if (isCurrentSearch(generation)) _state.update { s ->
                            if (s.result?.continuation != continuation) s.copy(loadingMore = false) else s.copy(
                                loadingMore = false,
                                visibleCount = s.visibleCount + SEARCH_PAGE_WINDOW,
                                result = computed.first,
                                precomputedSongs = computed.second,
                                precomputedLyricSongs = computed.third,
                            )
                        }
                    } else {
                        if (isCurrentSearch(generation)) _state.update { s ->
                            if (s.result?.continuation != continuation) s.copy(loadingMore = false) else
                                s.copy(loadingMore = false, result = res.copy(continuation = null))
                        }
                    }
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t // WP-09 S1: iptal sayfalama işini sürdürmez
                    android.util.Log.w("SearchViewCount", "loadMore-fail ${t.message}")
                    if (isCurrentSearch(generation)) _state.update { s -> s.copy(loadingMore = false) }
                }
        }
    }

    fun deleteHistory(query: String) {
        viewModelScope.launch { libraryRepository.deleteSearchHistory(query) }
    }

    fun clearHistory() {
        viewModelScope.launch { libraryRepository.clearSearchHistory() }
    }

    private fun extractPrecomputedSongs(
        result: SearchResult?,
        query: String,
        sortOrder: SearchSortOrder = _state.value.sortOrder,
    ): Pair<List<Song>, List<Song>> {
        if (result == null) return emptyList<Song>() to emptyList<Song>()
        val distinct = result.shelves
            .filter { it.title != LYRICS_SHELF_TITLE }
            .flatMap { it.songs }
            .distinctBy { it.videoId }
        val rawSongs = when (sortOrder) {
            SearchSortOrder.RELEVANCE -> com.ysiken.music.data.search.SearchRanker.rank(query, distinct)
            SearchSortOrder.POPULAR -> distinct.sortedByDescending { it.playCount }
            SearchSortOrder.LATEST -> distinct
        }
        val relevanceOrder = compareByDescending<Song> { it.kind == "Şarkı" }
            .thenByDescending { it.playCount }
        val lyricSongs = result.shelves
            .filter { it.title == LYRICS_SHELF_TITLE }
            .flatMap { it.songs }
            .distinctBy { it.videoId }
            .sortedWith(relevanceOrder)
        return rawSongs to lyricSongs
    }

    /** Görev H: arama sonuç satırı RADYO tohumlu — ARAMA SONUÇ LİSTESİ kuyruğa
     *  GİRMEZ (kullanıcı şikâyeti: "radyo aradığım kelimeye benziyordu").
     *  Dokunulan şarkı tek başına çalar; benzer şarkılar radio(videoId) (RDAMVM
     *  tohumu = ŞARKI) arka planda eklenir. "Sözlerinden Bulunanlar" dahil tüm
     *  sonuç satırları (filtre görünümü de) bu hattı kullanır. */
    fun startRadio(song: Song) =
        startRadioPipeline(
            playerConnection = playerConnection,
            musicRepository = musicRepository,
            song = song,
            scope = appScope,
            feedbackRepository = feedbackRepository,
            offlineRadioEngine = offlineRadioEngine,
        )
}

internal fun rankMainSearchSongs(result: SearchResult, query: String): List<Song> =
    result.shelves
        .filter { it.title != SearchViewModel.LYRICS_SHELF_TITLE }
        .flatMap { it.songs }
        .distinctBy { it.videoId }
        .let { com.ysiken.music.data.search.SearchRanker.rank(query, it) }

internal fun com.ysiken.music.domain.model.Shelf.deduplicated(): com.ysiken.music.domain.model.Shelf =
    copy(
        songs = songs.distinctBy { it.videoId },
        albums = albums.distinctBy { it.browseId },
        artists = artists.distinctBy { it.browseId },
        playlists = playlists.distinctBy { it.playlistId },
    )

internal fun isSongsShelfTitle(title: String): Boolean =
    title.equals("Şarkılar", ignoreCase = true) || title.equals("Songs", ignoreCase = true)

internal fun nextContinuationToken(candidate: String?, seen: Set<String>): String? =
    candidate?.takeIf { it.isNotBlank() && it !in seen }

internal fun appendUnfilteredSearchPage(
    existing: SearchResult,
    existingPrecomputed: List<Song>,
    existingLyrics: List<Song>,
    page: com.ysiken.music.domain.model.Shelf,
    query: String,
    sortOrder: SearchSortOrder,
    seenContinuations: Set<String>,
): Triple<SearchResult, List<Song>, List<Song>> {
    val updatedShelves = existing.shelves.toMutableList()
    val existingSongIds = existing.shelves.flatMap { it.songs }.map { it.videoId }.toSet()
    val freshSongs = page.songs
        .filter { it.videoId !in existingSongIds }
        .distinctBy { it.videoId }
    val rankedFresh = when (sortOrder) {
        SearchSortOrder.RELEVANCE -> com.ysiken.music.data.search.SearchRanker.rank(query, freshSongs)
        SearchSortOrder.POPULAR -> freshSongs.sortedByDescending { it.playCount }
        SearchSortOrder.LATEST -> freshSongs
    }
    val songsIdx = updatedShelves.indexOfFirst { isSongsShelfTitle(it.title) }
    if (songsIdx >= 0) {
        val sShelf = updatedShelves[songsIdx]
        updatedShelves[songsIdx] = sShelf.copy(songs = sShelf.songs + rankedFresh)
    } else if (rankedFresh.isNotEmpty()) {
        updatedShelves.add(page.deduplicated().copy(songs = rankedFresh))
    }
    val nextCont = nextContinuationToken(page.continuation, seenContinuations)
    val newResult = existing.copy(shelves = updatedShelves, continuation = nextCont)
    val preIds = existingPrecomputed.map { it.videoId }.toSet()
    val combinedPrecomputed = existingPrecomputed + rankedFresh.filter { it.videoId !in preIds }
    return Triple(newResult, combinedPrecomputed, existingLyrics)
}
