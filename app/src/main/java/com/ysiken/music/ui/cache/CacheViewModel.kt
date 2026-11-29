package com.ysiken.music.ui.cache

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.player.CacheManager
import com.ysiken.music.core.player.visibleCacheBytes
import com.ysiken.music.data.downloader.DownloadEngine
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

data class CacheState(
    val usedBytes: Long = 0,
    val limitBytes: Long = CacheManager.CACHE_LIMIT_BYTES,
    val entries: List<CacheEntryUi> = emptyList(),
    /** İlk refresh tamamlandı mı — boş ekran "yükleniyor" ile karışmasın. */
    val loaded: Boolean = false,
)

data class CacheEntryUi(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnail: String,
    val bytes: Long,
    /** Kütüphaneye indirilmiş — "Kalıcı Kaydet" gizlenir. */
    val downloaded: Boolean = false,
    /** Aktif indirme/kaydetme sürüyor — "Kalıcı Kaydet" gizlenir. */
    val busy: Boolean = false,
    /** Tam önbelleklenmiş (kısmi değil) — yalnız tam kayıtlar kalıcı kaydedilebilir. */
    val fullyCached: Boolean = false,
)

internal fun canSaveCacheEntryPermanently(entry: CacheEntryUi): Boolean =
    entry.fullyCached && !entry.downloaded && !entry.busy

/**
 * L-rapor §3.1 düzeltmesi: 2 sn'lik polling + Main thread runBlocking DB sorgusu +
 * çift entries() kaldırıldı. Yeniden tasarım: refresh tamamen Dispatchers.IO'da,
 * entries() tek çağrı, songById tekrarları ön bellekli; ekran CacheManager.revision
 * (span olay akışı) ve indirme durum değişimleriyle olay-tabanlı tazelenir — polling yok.
 */
@HiltViewModel
class CacheViewModel @Inject constructor(
    private val cacheManager: CacheManager,
    private val libraryRepository: LibraryRepository,
    private val downloadEngine: DownloadEngine,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val _state = MutableStateFlow(CacheState())
    val state: StateFlow<CacheState> = _state.asStateFlow()

    /** songById tekrarlarını önler: videoId → DB satırı; DB'de olmayanlar ayrı sette. */
    private val knownSongs = HashMap<String, SongEntity>()
    private val missingSongs = HashSet<String>()

    private val downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    private val busyIds = MutableStateFlow<Set<String>>(emptySet())

    private val refreshMutex = Mutex()

    init {
        // Olay 1: cache içeriği değişince (span ekleme/silme — çalarken de yakalanır).
        viewModelScope.launch(Dispatchers.IO) {
            cacheManager.revision.collectLatest {
                delay(200) // span olayı serilerini tek refresh'e indir
                refreshNow()
            }
        }
        // Kullanıcı kararı (2026-10-06): uzun süredir dinlenmeyen önbellek girdileri
        // otomatik temizlenir — en çok dinlenen liste başında kalır, dibe eski çöp
        // birikmez. Süreç içi tek geçiş (companion flag).
        appScope.launch(Dispatchers.IO) {
            if (STALE_SWEEP_DONE.compareAndSet(false, true)) sweepStaleCache()
        }
        // Olay 2: İndirilenler değişince (kaydet sonrası görünürlük).
        viewModelScope.launch(Dispatchers.IO) {
            libraryRepository.downloadedFilesIncludingHidden().collect { list ->
                downloadedIds.value = list.map { it.videoId }.toSet()
                refresh()
            }
        }
        // Olay 3: indirme durum değişimi (progress akışı refresh tetiklemez).
        viewModelScope.launch {
            var prevStatuses: Map<String, DownloadStatus> = emptyMap()
            downloadEngine.tasks.collect { tasks ->
                busyIds.value = tasks
                    .filter { it.status in DownloadEngine.ACTIVE_STATUSES }
                    .map { it.videoId }
                    .toSet()
                val statuses = tasks.associate { it.videoId to it.status }
                if (statuses != prevStatuses) {
                    prevStatuses = statuses
                    refresh()
                }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) { refreshNow() }
    }

    private suspend fun refreshNow() = refreshMutex.withLock {
        val allEntries = cacheManager.entries() // TEK çağrı (eskiden iki kez hesaplanıyordu)
        val downloaded = downloadedIds.value
        // Kullanıcı kararı (2026-10-06): indirilmiş şarkılar önbellek ekranında
        // GÖRÜNMEZ — İndirilenler ekranında zaten varlar. Listeden çıkarılır ve
        // gösterilen boyuttan düşülür (gösterilen liste + boyut tutarlı kalır;
        // diskteki gerçek kopyalar sweepStaleCache'te silinir).
        val entries = allEntries.filter { it.videoId !in downloaded }
        val used = visibleCacheBytes(allEntries, downloaded)
        val keySet = allEntries.map { it.videoId }.toSet()
        knownSongs.keys.retainAll(keySet)
        missingSongs.retainAll(keySet)
        for (entry in allEntries) {
            if (entry.videoId !in knownSongs && entry.videoId !in missingSongs) {
                // Suspend DB sorgusu IO'da — Main thread ASLA bloklanmaz (eskiden runBlocking'ti).
                val song = libraryRepository.songById(entry.videoId)
                if (song != null) knownSongs[entry.videoId] = song else missingSongs.add(entry.videoId)
            }
        }
        cacheManager.trackKeys(allEntries.flatMap { it.cacheKeys })
        val busy = busyIds.value
        _state.value = CacheState(
            usedBytes = used,
            entries = entries.map { entry ->
                val song = knownSongs[entry.videoId]
                CacheEntryUi(
                    videoId = entry.videoId,
                    title = song?.title ?: entry.videoId,
                    artist = song?.artist ?: "",
                    thumbnail = song?.thumbnail ?: "",
                    bytes = entry.cachedBytes,
                    downloaded = entry.videoId in downloaded,
                    busy = entry.videoId in busy,
                    fullyCached = cacheManager.isFullyCached(entry.videoId),
                )
                // Kullanıcı kararı: EN ÇOK DİNLENEN EN ÜSTTE (playCount DESC),
                // eşitlikte büyük dosya öne. (Eski: boyut DESC.)
            }.sortedWith(
                compareByDescending<CacheEntryUi> { knownSongs[it.videoId]?.playCount ?: 0L }
                    .thenByDescending { it.bytes },
            ),
            loaded = true,
        )
    }

    /**
     * Stale süpürme (kullanıcı kararı 2026-10-06): önbellekte olup son 30 gündür
     * dinlenmemiş şarkılar otomatik silinir; hiç DB'de kayıtsız kalan "çalan
     * şarkı" adayları korunur. 2026-10-06 İKİNCİ KARAR (eski "indirilenlere
     * dokunma" kuralının TERSİ): indirilmiş şarkının önbellek kopyası ÇİFT
     * SAKLAMADIR — diskteki kalıcı dosya yeterli, kopya silinir. (DownloadEngine
     * indirme bitiminde zaten purge ediyor; burası eski indirilenlerin ve
     * kilitli-span artıklarının temizliği.) Ucuz: knownSongs ön belleği
     * üzerinden çalışır, silinen her girdi revision bump'ı ile ekrana düşer.
     */
    private suspend fun sweepStaleCache() {
        val now = System.currentTimeMillis()
        val threshold = now - STALE_THRESHOLD_MS
        var removed = 0
        var purgedDownloads = 0
        val entries = cacheManager.entries()
        for (entry in entries) {
            if (entry.videoId in busyIds.value) continue // sürmekte olan kaydetme/işlem
            val song = libraryRepository.songById(entry.videoId)
            if (song == null) continue // DB kayıtsız — dinleme geçmişi yok, dokunma
            if (song.downloaded) {
                // İndirilmiş → cache kopyası gereksiz (çift saklama bitti).
                cacheManager.clear(entry.videoId)
                purgedDownloads++
                continue
            }
            val last = song.lastPlayedAt
            if (last == null || last < threshold) {
                cacheManager.clear(entry.videoId)
                removed++
            }
        }
        if (removed > 0 || purgedDownloads > 0) {
            android.util.Log.i(
                "CacheViewModel",
                "staleCacheSweep: $removed girdi silindi (>30 gün dinlenmemiş), " +
                    "$purgedDownloads indirilen-kopyası silindi (çift saklama bitti)",
            )
        }
    }

    /**
     * Cache'teki şarkıyı kalıcı İndirilenler'e kaydet (L-rapor §2 Alternatif C):
     * DownloadEngine cache ısıtmış DataSpec'i okuyup mevcut tag+addDownloaded
     * hattına bağlar; Room şeması değişmez.
     *
     * knownSongs HashMap'i refreshNow (IO) ile paylaşılır — okuma aynı mutex
     * altında ve IO'da yapılır (Main'de çıplak HashMap okuma yarışı kapanır).
     * "Kalıcı Kaydet"e basılır basılmaz satır busy işaretlenir (F-kuyruk deseni:
     * buton anında kaybolur, çift dokunuş payı kapanır). Engine enqueue'u düşürürse
     * (ör. kayıt kontrolü gecikirse) 2 sn sonra bayrak geri alınır — busy yapışmaz.
     */
    fun savePermanently(entry: CacheEntryUi) {
        if (!canSaveCacheEntryPermanently(entry)) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!cacheManager.isFullyCached(entry.videoId)) return@launch
            refreshMutex.withLock {
                if (entry.videoId in busyIds.value) return@withLock
                busyIds.update { it + entry.videoId }
                val song = knownSongs[entry.videoId]
                downloadEngine.enqueueFromCache(
                    Song(
                        videoId = entry.videoId,
                        title = song?.title?.takeIf { it.isNotBlank() } ?: entry.videoId,
                        artist = song?.artist?.takeIf { it.isNotBlank() } ?: "Bilinmeyen Sanatçı",
                        durationSec = song?.durationSec ?: 0L,
                        thumbnail = song?.thumbnail ?: entry.thumbnail,
                        thumbnailHigh = song?.thumbnailHigh,
                    ),
                )
            }
            delay(2_000)
            val stillActive = downloadEngine.tasks.value.any {
                it.videoId == entry.videoId && it.status in DownloadEngine.ACTIVE_STATUSES
            }
            if (!stillActive) {
                busyIds.update { it - entry.videoId }
            }
            refresh()
        }
    }

    companion object {
        /** Stale eşik (kullanıcı kararı 2026-10-06): 30 gündür dinlenmeyen
         *  önbellek girdisi otomatik silinir. */
        private const val STALE_THRESHOLD_MS: Long = 30L * 24 * 60 * 60 * 1000
        private val STALE_SWEEP_DONE = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    fun clearEntry(videoId: String) {
        cacheManager.clear(videoId)
        refresh()
    }

    fun clearAll() {
        cacheManager.clearAll()
        refresh()
    }
}
