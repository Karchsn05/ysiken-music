package com.ysiken.music.ui.hifi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.data.downloader.DownloadEngine
import com.ysiken.music.data.hifi.ArchiveOrgRepository
import com.ysiken.music.data.vk.VkRepository
import com.ysiken.music.domain.model.HiFiResultItem
import com.ysiken.music.domain.model.HiFiTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class HiFiSource(val displayName: String, val subtitle: String, val badge: String) {
    ARCHIVE("Archive.org", "Internet Archive · CC ve canlı konser kayıtları", "FLAC"),
    VK("VKontakte", "VK Topluluk · MP3 ve FLAC dokümanları", "MP3/FLAC"),
}

enum class AudioFormatFilter(val displayName: String, val badge: String, val extension: String?) {
    ALL("Tüm Kaliteler", "Tümü", null),
    FLAC("FLAC (Kayıpsız)", "FLAC", "flac"),
    MP3_320("MP3", "MP3", "mp3"),
    WAV("WAV (Ham Ses)", "WAV", "wav"),
}

internal fun isCurrentHiFiSearch(requestId: Long, currentRequestId: Long): Boolean =
    requestId == currentRequestId

internal fun isCurrentHiFiTrackLoad(
    requestId: Long,
    currentRequestId: Long,
    requestedIdentifier: String,
    expandedIdentifier: String?,
): Boolean =
    requestId == currentRequestId && requestedIdentifier == expandedIdentifier

data class HiFiState(
    val query: String = "",
    val searching: Boolean = false,
    val error: String? = null,
    val selectedSource: HiFiSource = HiFiSource.ARCHIVE,
    val selectedFormat: AudioFormatFilter = AudioFormatFilter.ALL,
    val results: List<HiFiResultItem> = emptyList(),
    val expandedIdentifier: String? = null,
    val loadingTracks: Boolean = false,
    val downloadedIds: Set<String> = emptySet(),
    /** En az bir arama tamamlandı mı — "sonuç bulunamadı" boş durumu yalnız bundan sonra gösterilir. */
    val searched: Boolean = false,
    /** Boş durumun yanındaki soluk ipucu (hata DEĞİL). */
    val emptyHint: String? = null,
)

@HiltViewModel
class HiFiViewModel @Inject constructor(
    private val archive: ArchiveOrgRepository,
    private val vkRepository: VkRepository,
    private val downloadEngine: DownloadEngine,
    private val libraryRepository: com.ysiken.music.domain.repository.LibraryRepository,
    val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(HiFiState())
    val state: StateFlow<HiFiState> = _state.asStateFlow()

    val settings = settingsRepository.settings

    val downloadTasks: StateFlow<List<com.ysiken.music.domain.model.DownloadTask>> =
        downloadEngine.tasks

    /** Optimistik eklenen (DB'ye henüz yazılmamış) indirme id'leri — main thread'de yaşar. */
    private val optimisticDownloadedIds = mutableSetOf<String>()

    init {
        // İndirilen dosyaları DB'den tohumla: uygulama yeniden başladığında
        // daha önce indirilmiş parçalar yanlışlıkla "İndir" görünmesin.
        viewModelScope.launch {
            libraryRepository.downloadedFilesIncludingHidden().collect { list ->
                // Hi-Fi kaynaklı id'ler şemalıdır; YouTube
                // indirmeleri 11 karakterlik videoId'dir ve bu sete girmez.
                val dbIds = list.map { it.videoId }.filter { it.contains(':') }.toSet()
                // DB'ye yazılan optimistik id artık DB'nin sorumluluğunda.
                optimisticDownloadedIds.removeAll(dbIds)
                _state.update { it.copy(downloadedIds = dbIds + optimisticDownloadedIds) }
            }
        }
        // 3-nokta menüsünden "Hi-Fi Versiyonunu Bul" ile gelindiyse otomatik ara
        HiFiPending.consume()?.let { pending ->
            _state.update { it.copy(query = pending) }
            search()
        }
    }

    private var searchJob: Job? = null
    private var tracksJob: Job? = null
    private var searchRequestId = 0L
    private var tracksRequestId = 0L

    fun onQueryChange(value: String) {
        if (_state.value.query != value) {
            searchRequestId++
            searchJob?.cancel()
            tracksRequestId++
            tracksJob?.cancel()
            _state.update {
                it.copy(
                    query = value,
                    searching = false,
                    loadingTracks = false,
                    expandedIdentifier = null,
                )
            }
        }
    }

    /** Sonuç listesi üzerindeki satır-içi hata bandını kapat (tam ekran hatayı kastetmez). */
    fun dismissError() = _state.update { it.copy(error = null) }

    /**
     * M-rapor P1: hata UI'a ham istisna metniyle gitmez. Ağ köklerini Türkçe
     * anlamlı mesaja eşler; kalan durumlarda nötr fallback + güvence olarak
     * logcat'e ham mesajı yazar.
     */
    private fun friendlyError(t: Throwable, fallback: String): String {
        val root = generateSequence(t as Throwable?) { it.cause }.last()
        return when (root) {
            is java.net.UnknownHostException -> "İnternet yok — bağlantını kontrol et"
            is java.net.SocketTimeoutException,
            is java.net.ConnectException,
            is java.io.IOException -> "Bağlantı kurulamadı — birazdan tekrar dene"
            else -> {
                android.util.Log.w("HiFiViewModel", "arama hatası: ${t.message}")
                fallback
            }
        }
    }

    fun selectSource(source: HiFiSource) {
        _state.update { it.copy(selectedSource = source, error = null) }
        if (_state.value.query.isNotBlank()) {
            search()
        }
    }

    fun selectFormat(format: AudioFormatFilter) {
        _state.update { it.copy(selectedFormat = format, error = null) }
        if (_state.value.query.isNotBlank()) {
            search()
        }
    }

    fun search() {
        val query = _state.value.query.trim()
        if (query.isEmpty()) {
            searchRequestId++
            searchJob?.cancel()
            tracksRequestId++
            tracksJob?.cancel()
            _state.update { it.copy(searching = false, loadingTracks = false, expandedIdentifier = null) }
            return
        }
        searchJob?.cancel()
        val requestId = ++searchRequestId
        tracksRequestId++
        tracksJob?.cancel()
        val format = _state.value.selectedFormat
        val source = _state.value.selectedSource

        when (source) {
            HiFiSource.ARCHIVE -> {
                _state.update { it.copy(searching = true, loadingTracks = false, error = null, emptyHint = null, results = emptyList(), expandedIdentifier = null, searched = true) }
                searchJob = viewModelScope.launch {
                    runCatching {
                        val items = archive.search(query, format)
                        items.map { item ->
                            HiFiResultItem(
                                id = item.identifier,
                                title = item.title,
                                subtitle = item.creator.ifBlank { "Archive.org Canlı Kayıt" },
                                source = HiFiSource.ARCHIVE,
                                qualityBadge = format.badge,
                                isContainer = true,
                                containerIdentifier = item.identifier,
                            )
                        }
                    }
                    .onSuccess { results ->
                        if (isCurrentHiFiSearch(requestId, searchRequestId)) {
                            _state.update { it.copy(searching = false, results = results) }
                        }
                    }
                    .onFailure { t ->
                        if (t is kotlinx.coroutines.CancellationException) return@launch
                        if (isCurrentHiFiSearch(requestId, searchRequestId)) {
                            _state.update { it.copy(searching = false, error = friendlyError(t, "Arşiv araması başarısız — tekrar dene")) }
                        }
                    }
                }
            }
            HiFiSource.VK -> {
                if (!settings.value.vkConnected) {
                    // P3-6 (REV9): siz-ton → sen-ton (uygulama tek söyleme çekildi).
                    _state.update { it.copy(searching = false, loadingTracks = false, error = VK_LOGIN_REQUIRED, results = emptyList(), expandedIdentifier = null, searched = true) }
                } else {
                    _state.update { it.copy(searching = true, loadingTracks = false, error = null, emptyHint = null, results = emptyList(), expandedIdentifier = null, searched = true) }
                    searchJob = viewModelScope.launch {
                        runCatching {
                            // PF-VK-READY: token cold start'ta IO'da hazırlanır;
                            // awaitVkToken bitmeden boş token ile istek atılmaz.
                            withVkToken(awaitToken = settingsRepository::awaitVkToken) { token ->
                                vkRepository.search(
                                    query = query,
                                    token = token,
                                    format = format,
                                )
                            }
                        }
                        .onSuccess { outcome ->
                            if (isCurrentHiFiSearch(requestId, searchRequestId)) {
                                when (outcome) {
                                    is VkTokenOutcome.Success ->
                                        _state.update { it.copy(searching = false, results = outcome.value) }
                                    // Fail-closed: token yoksa istek atılmadı; kullanıcıya
                                    // "bağlı değil" ile aynı yönlendirme gösterilir.
                                    VkTokenOutcome.TokenMissing ->
                                        _state.update { it.copy(searching = false, loadingTracks = false, error = VK_LOGIN_REQUIRED, results = emptyList(), expandedIdentifier = null, searched = true) }
                                }
                            }
                        }
                        .onFailure { t ->
                            if (t is kotlinx.coroutines.CancellationException) return@launch
                            if (isCurrentHiFiSearch(requestId, searchRequestId)) {
                                _state.update { it.copy(searching = false, error = friendlyError(t, "VKontakte araması başarısız — tekrar dene")) }
                            }
                        }
                    }
                }
            }
        }
    }

    fun toggleContainer(item: HiFiResultItem) {
        if (_state.value.expandedIdentifier == item.id) {
            tracksRequestId++
            tracksJob?.cancel()
            _state.update { it.copy(expandedIdentifier = null, loadingTracks = false) }
            return
        }
        _state.update { it.copy(expandedIdentifier = item.id, loadingTracks = true) }
        tracksJob?.cancel()
        val requestId = ++tracksRequestId
        val format = _state.value.selectedFormat
        tracksJob = viewModelScope.launch {
            runCatching { archive.tracks(item.id, format) }
                .onSuccess { tracks ->
                    if (isCurrentHiFiTrackLoad(
                            requestId,
                            tracksRequestId,
                            item.id,
                            _state.value.expandedIdentifier,
                        )
                    ) {
                        _state.update { s ->
                            s.copy(
                                loadingTracks = false,
                                results = s.results.map {
                                    if (it.id == item.id) it.copy(tracks = tracks) else it
                                },
                            )
                        }
                    }
                }
                .onFailure { t ->
                    if (t is kotlinx.coroutines.CancellationException) return@launch
                    // E8 (REV9/P2-4): parça okuma dalı da friendlyError'a bağlandı —
                    // arama dalıyla TUTARLI (ham t.message UI'ya sızmaz).
                    if (isCurrentHiFiTrackLoad(
                            requestId,
                            tracksRequestId,
                            item.id,
                            _state.value.expandedIdentifier,
                        )
                    ) {
                        _state.update { it.copy(loadingTracks = false, error = friendlyError(t, "Parçalar okunamadı — tekrar dene")) }
                    }
                }
        }
    }

    fun download(track: HiFiTrack) {
        optimisticDownloadedIds.add(track.id)
        _state.update { it.copy(downloadedIds = it.downloadedIds + track.id) }
        if (track.downloadUrl.startsWith("vk:stream:")) {
            val reloadId = track.downloadUrl.removePrefix("vk:stream:")
            viewModelScope.launch {
                // PF-VK-READY: token hazırlığı bitmeden resolve isteği ATILMAZ;
                // token yoksa mevcut "resolve başarısız" davranışıyla aynı şekilde
                // optimistik rozet geri alınır.
                val outcome = runCatching {
                    withVkToken(awaitToken = settingsRepository::awaitVkToken) { token ->
                        vkRepository.resolveStreamUrl(reloadId, token)
                    }
                }.getOrNull()
                val realUrl = when (outcome) {
                    is VkTokenOutcome.Success -> outcome.value
                    // TokenMissing (veya resolve hatası): istek atılmadı / başarısız.
                    else -> null
                }
                if (!realUrl.isNullOrBlank()) {
                    downloadEngine.enqueueHiFi(track.copy(downloadUrl = realUrl))
                } else {
                    // Resolve başarısız: optimistik rozeti geri al —
                    // indirilemeyen parça yanlışlıkla "İndirildi" görünmesin.
                    optimisticDownloadedIds.remove(track.id)
                    _state.update { it.copy(downloadedIds = it.downloadedIds - track.id) }
                }
            }
        } else {
            downloadEngine.enqueueHiFi(track)
        }
    }

    private companion object {
        /** Kullanıcıya gösterilen tek VK yönlendirmesi (bağlı değil / token yüklenemedi). */
        const val VK_LOGIN_REQUIRED = "VKontakte araması için Ayarlar'dan VK hesabını bağlaman gerekiyor."
    }
}
