package com.ysiken.music.core.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class CacheEntry(
    val videoId: String,
    val cachedBytes: Long,
    val cacheKeys: List<String> = listOf(videoId),
)

internal object PlaybackCacheKeys {
    private val audioQualities = setOf("low", "medium", "high")

    fun audio(videoId: String, quality: String): String = "a:$videoId:$quality"
    fun audio(videoId: String, quality: String, itag: Int): String =
        if (itag > 0) "a:$videoId:$quality:$itag" else audio(videoId, quality)
    fun video(videoId: String, itag: Int): String = "video:$videoId:$itag"

    fun matchesAudioQuality(key: String, videoId: String, quality: String): Boolean {
        if (key == audio(videoId, quality) || key == "${videoId}_$quality") return true
        val prefix = "a:$videoId:$quality:"
        if (!key.startsWith(prefix)) return false
        return key.substring(prefix.length).toIntOrNull()?.let { it > 0 } == true
    }

    fun videoId(key: String): String? {
        if (key.startsWith("video:")) {
            val idAndItag = key.removePrefix("video:")
            val separator = idAndItag.lastIndexOf(':')
            if (separator <= 0 || idAndItag.substring(separator + 1).toIntOrNull() == null) return null
            return idAndItag.substring(0, separator)
        }
        if (key.startsWith("a:")) {
            val rest = key.removePrefix("a:")
            val lastSep = rest.lastIndexOf(':')
            if (lastSep <= 0) return null
            val lastPart = rest.substring(lastSep + 1)
            if (lastPart in audioQualities) {
                return rest.substring(0, lastSep)
            }
            val itag = lastPart.toIntOrNull()
            if (itag != null && itag > 0) {
                val idAndQuality = rest.substring(0, lastSep)
                val qualitySep = idAndQuality.lastIndexOf(':')
                if (qualitySep > 0 && idAndQuality.substring(qualitySep + 1) in audioQualities) {
                    return idAndQuality.substring(0, qualitySep)
                }
            }
            return null
        }
        val separator = key.lastIndexOf('_')
        val suffix = key.substringAfterLast('_', "")
        return if (separator > 0 && suffix in audioQualities) key.substring(0, separator) else key
    }

    fun isLegacy(key: String): Boolean =
        key.startsWith("http://") || key.startsWith("https://") ||
            key.startsWith("m:") || key.startsWith("v:")

    fun isValid(key: String): Boolean =
        !isLegacy(key) &&
            when {
                key.startsWith("a:") || key.startsWith("video:") -> videoId(key) != null
                else -> key.isNotBlank()
            }

    fun belongsTo(key: String, videoId: String): Boolean =
        isValid(key) && videoId(key) == videoId
}

internal fun aggregateCacheEntries(cacheBytesByKey: Map<String, Long>): List<CacheEntry> =
    cacheBytesByKey.entries
        .filter { PlaybackCacheKeys.isValid(it.key) }
        .groupBy { PlaybackCacheKeys.videoId(it.key) ?: it.key }
        .map { (videoId, entries) ->
            CacheEntry(
                videoId = videoId,
                cachedBytes = entries.sumOf { it.value },
                cacheKeys = entries.map { it.key },
            )
        }

internal fun visibleCacheBytes(
    entries: Collection<CacheEntry>,
    downloadedIds: Set<String>,
): Long = entries.filter { it.videoId !in downloadedIds }.sumOf { it.cachedBytes }

/**
 * ExoPlayer SimpleCache: stream variants use composite keys, while entry/index
 * consumers map them back to their playable videoId. Approaching the 1 GB limit,
 * LRU eviction kicks in and the dedicated management screen lets the user save
 * or clear entries.
 */
@OptIn(UnstableApi::class)
@Singleton
class CacheManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _revision = MutableStateFlow(0L)

    /**
     * Cache İÇERİĞİ değiştiğinde (span ekleme/silme) artar — CacheScreen gibi
     * ekranlar polling yerine bu akışa toplanır (L-rapor §3.1).
     */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private val trackedKeys = ConcurrentHashMap.newKeySet<String>()
    private val fullyCachedSet = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var isInitialScanDone = false

    private val spanListener = object : Cache.Listener {
        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            val key = span.key
            if (PlaybackCacheKeys.isValid(key) && isKeyFullyCached(key)) {
                fullyCachedSet.add(PlaybackCacheKeys.videoId(key) ?: key)
            }
            bump()
        }
        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            val key = span.key
            if (PlaybackCacheKeys.isValid(key)) {
                val id = PlaybackCacheKeys.videoId(key) ?: key
                if (!isKeyFullyCached(key)) {
                    refreshFullyCachedId(id)
                }
            }
            // Kaynak önbellekten tamamen silindiyse / boşaldıysa dinleyiciden temizle (bellek sızıntısı önleme)
            if (cache.getCachedBytes(key, 0L, Long.MAX_VALUE) == 0L) {
                scope.launch { untrackKey(key) }
            }
            bump()
        }
        override fun onSpanTouched(cache: Cache, span: CacheSpan, touched: CacheSpan) {
            // LRU dokunuşu: boyut değişmez, ekranı tazelemeye gerek yok.
        }
        private fun bump() = _revision.update { it + 1 }
    }

    /**
     * Cache örneği. REV9 sonrası not: bildirim sırası init bloğunun ÜSTÜNDE
     * OLMALI — Kotlin özellik initializer'ları bildirim sırasıyla çalışır;
     * init içinde başlatılan sweep coroutine'i (Main.immediate scope'ta
     * senkron koşabilir) delegate atanmadan `cache`'e dokunursa
     * "Lazy.getValue() on null object reference" NPE'si atardı
     * (kanıt: ED turu FATAL 21:05:27 — CacheManager.kt:65→:97).
     */
    val cache: Cache by lazy {
        SimpleCache(
            File(context.cacheDir, "audio_cache"),
            LeastRecentlyUsedCacheEvictor(CACHE_LIMIT_BYTES),
            StandaloneDatabaseProvider(context),
        )
    }

    init {
        // L-rapor bulgu 1: klip-merge dönemi kalıntıları (ham URL / "v:" / "m:"
        // anahtarları) bir daha asla hit olmaz — süreç başına BİR KERE süpürülür.
        scope.launch {
            val removed = sweepLegacyKeys()
            Log.i(TAG, "sweepLegacyKeys: $removed kalıntı anahtar silindi")
        }
    }

    val usedBytes: Long get() = cache.cacheSpace

    fun entries(): List<CacheEntry> {
        val bytesByKey = cache.keys.associateWith { key ->
            cache.getCachedBytes(key, 0L, Long.MAX_VALUE)
        }
        return aggregateCacheEntries(bytesByKey)
    }

    /**
     * REV11 D — şarkı önbellekte TAM mı? Karar [isFullyCachedDecision]'da
     * (saf; unit test kontratı): content length metadata'sı (exo_len —
     * CacheDataSource akışı EOF'a kadar okuduğunda yazar) bilinmeli ve
     * cache'teki bayt sayısı onu geçmeli. Kısmi cache / uzunluk-bilinmiyor
     * → false (çağıran normal AĞ indirmesine düşer — güvenli taraf).
     * Ağ isteği YAPMAZ: yalnız SimpleCache metadata + span okuması.
     */
    fun isFullyCached(videoId: String, quality: String? = null): Boolean {
        if (videoId.isBlank()) return false
        if (quality == null && videoId in fullyCachedSet) return true
        return runCatching {
            cache.keys.any { key ->
                PlaybackCacheKeys.belongsTo(key, videoId) &&
                    (quality == null || PlaybackCacheKeys.matchesAudioQuality(key, videoId, quality)) &&
                    isKeyFullyCached(key)
            }
        }.getOrDefault(false)
    }

    /** O(1) lookup for main-thread callers; [fullyCachedVideoIds] maintains this index off-thread. */
    fun isVideoFullyCached(videoId: String): Boolean =
        videoId.isNotBlank() && videoId in fullyCachedSet

    internal fun isKeyFullyCached(key: String): Boolean {
        if (key.isBlank()) return false
        return runCatching {
            val contentLength = androidx.media3.datasource.cache.ContentMetadata
                .getContentLength(cache.getContentMetadata(key))
            if (contentLength <= 0) return false
            isFullyCachedDecision(
                contentLength = contentLength,
                cachedBytes = cache.getCachedBytes(key, 0L, contentLength),
            ) && cache.isCached(key, 0L, contentLength)
        }.getOrDefault(false)
    }

    fun fullyCachedKeys(videoId: String): List<String> =
        runCatching {
            cache.keys.filter { key ->
                PlaybackCacheKeys.belongsTo(key, videoId) && isKeyFullyCached(key)
            }
        }.getOrDefault(emptyList())

    fun clear(videoId: String) {
        fullyCachedSet.remove(videoId)
        keysForVideoId(videoId).forEach { key ->
            untrackKey(key)
            runCatching { cache.removeResource(key) }
        }
    }

    /**
     * Yalnız tamamlanmamış/bozuk önbellek kaynaklarını (`!isKeyFullyCached`) temizler;
     * tam önbelleklenmiş kaynaklara ve ilgisiz parçalara dokunmaz (HTTP 416 / parse kurtarması).
     */
    fun clearIncomplete(videoId: String): Int {
        if (videoId.isBlank()) return 0
        var removed = 0
        keysForVideoId(videoId).forEach { key ->
            if (!isKeyFullyCached(key)) {
                untrackKey(key)
                if (runCatching { cache.removeResource(key) }.isSuccess) {
                    removed++
                }
            }
        }
        if (removed > 0) {
            refreshFullyCachedId(videoId)
            _revision.update { it + 1 }
        }
        return removed
    }

    fun clearAll() {
        fullyCachedSet.clear()
        val keys = trackedKeys.toList()
        keys.forEach { untrackKey(it) }
        cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
    }

    /**
     * Kalıntı süpürme (L-rapor §1.3): imzalı googlevideo URL'inin anahtar olduğu
     * geçmiş dönem kayıtları + kapalı klip-merge hattının "v:<id>:<itag>" /
     * "m:<id>" anahtarları silinir; güncel format-özel video anahtarları
     * ("video:<id>:<itag>") ve ses anahtarları korunur.
     * YouTube videoId'si [A-Za-z0-9_-]{11} olduğundan önekler asla
     * sağlıklı anahtarla çakışamaz.
     * @return silinen anahtar sayısı
     */
    fun sweepLegacyKeys(): Int =
        runCatching {
            var removed = 0
            cache.keys.toList().forEach { key ->
                if (PlaybackCacheKeys.isLegacy(key)) {
                    untrackKey(key)
                    if (runCatching { cache.removeResource(key) }
                            .onFailure { if (it is CancellationException) throw it }
                            .isSuccess
                    ) {
                        removed++
                    }
                }
            }
            removed
        }.onFailure {
            if (it is CancellationException) throw it
        }.getOrDefault(0)

    /**
     * Bir videonun TÜM cache anahtarlarını siler (ses anahtarı + format-özel
     * video anahtarı ve eski "v:"/"m:" klip kalıntıları). İndirme
     * tamamlandıktan sonra çağrılır — aynı şarkının
     * diskte + cache'te çift saklanması kapanır (L-rapor §1.3). Aktif okunmakta
     * olan (kilitli) span'ler SimpleCache tarafından korunur; çalan şarkı bozulmaz.
     */
    fun purge(videoId: String) {
        fullyCachedSet.remove(videoId)
        keysForVideoId(videoId).forEach { key ->
            untrackKey(key)
            runCatching { cache.removeResource(key) }
        }
    }

    private fun keysForVideoId(videoId: String): List<String> =
        runCatching { cache.keys.filter { PlaybackCacheKeys.belongsTo(it, videoId) } }
            .getOrDefault(emptyList())

    private fun refreshFullyCachedId(videoId: String) {
        val isCached = runCatching {
            cache.keys.any { key ->
                PlaybackCacheKeys.belongsTo(key, videoId) && isKeyFullyCached(key)
            }
        }.getOrDefault(false)
        if (isCached) fullyCachedSet.add(videoId) else fullyCachedSet.remove(videoId)
    }

    /**
     * Belirtilen anahtar için spanListener kaydını kaldırır ve trackedKeys kümesinden siler.
     * SimpleCache dinleyici tablosunun şişmesini ve bellek sızıntısını önler.
     */
    fun untrackKey(key: String) {
        if (trackedKeys.remove(key)) {
            runCatching { cache.removeListener(key, spanListener) }
        }
    }

    /**
     * Belirtilen anahtar koleksiyonu için dinleyicileri kaldırır.
     */
    fun untrackKeys(keys: Collection<String>) {
        keys.forEach { untrackKey(it) }
    }

    /**
     * Verilen anahtarları span-olay dinlemesine ekler — bu anahtarlara bayt
     * yazıldığında/silindiğinde [revision] artar (ekranlar olayla tazelenir).
     * Refresh sonrası CacheViewModel çağırır; zaten izlenen anahtar tekrar eklenmez.
     */
    fun trackKeys(keys: Collection<String>) {
        keys.forEach { key ->
            if (trackedKeys.add(key)) {
                runCatching { cache.addListener(key, spanListener) }
            }
        }
    }

    /**
     * Mevcut tüm sağlıklı anahtarları spanListener'a bağlar ve önbellekte %100
     * tam olarak bulunan videoId kümesini O(1) maliyetle döner.
     * İlk çağrıda bir kerelik tam tarama yapar, ardından Cache.Listener olaylarıyla
     * bellek içi fullyCachedSet'i günceller (ardışık 300 SimpleCache mutex kilit
     * çekişmesini ve ExoPlayer ses hattı underrun'ını sıfırlar).
     */
    fun fullyCachedVideoIds(): Set<String> {
        if (!isInitialScanDone) {
            synchronized(this) {
                if (!isInitialScanDone) {
                    // WP-09: anahtar okuması başarısızsa tarama "tamamlandı" işaretlenmez; sonraki çağrı yeniden dener.
                    val allKeys = runCatching { cache.keys.toList() }.getOrNull()
                    if (allKeys != null) {
                        val validKeys = allKeys.filter { PlaybackCacheKeys.isValid(it) }
                        val staleKeys = trackedKeys.filter { it !in validKeys }
                        if (staleKeys.isNotEmpty()) untrackKeys(staleKeys)
                        if (validKeys.isNotEmpty()) trackKeys(validKeys)
                        for (k in validKeys) {
                            if (isKeyFullyCached(k)) {
                                fullyCachedSet.add(PlaybackCacheKeys.videoId(k) ?: k)
                            }
                        }
                        isInitialScanDone = true
                    }
                }
            }
        }
        return fullyCachedSet.toSet()
    }

    /**
     * Bir ses akışı açıldığında veya kapandığında çağrılır; ilgili anahtarı
     * spanListener'a kaydeder ve revision'ı artırarak PlayableIndex'in
     * tam-cache durumunu anında yeniden değerlendirmesini sağlar.
     */
    fun onStreamAccess(videoId: String) {
        if (videoId.isNotBlank()) {
            trackKeys(keysForVideoId(videoId))
            _revision.update { it + 1 }
        }
    }

    companion object {
        private const val TAG = "CacheManager"

        /** B2 — düşük segment (2-4 GB RAM / zayıf donanım): ses önbelleği 512 MB'a iner. */
        val CACHE_LIMIT_BYTES: Long =
            if (com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice) {
                512L * 1024 * 1024
            } else {
                1024L * 1024 * 1024 // 1 GB
            }
    }
}

/**
 * REV11 D — tam-cache kararı (saf; unit test kontratı — FullyCachedDecisionTest).
 *
 * Tam cache, ağ-IO'suz indirme ([DownloadEngine.enqueueFromCache] CacheDataSource
 * okuması) GARANTİSİ için şart: içerik uzunluğu metadata'dan BİLİNİYOR (>0)
 * VE cache'teki bayt sayısı onu geçiyor. contentLength bilinmiyorsa
 * (LENGTH_UNSET/0) veya kısmiysa (cached < length) TAM SAYILMAZ — kısmi
 * cache'te CacheDataSource eksik baytları AĞDAN tamamlar; "ağ indirmesi
 * başlamasın" sözü ancak tam cache'te verilebilir.
 */
internal fun isFullyCachedDecision(contentLength: Long, cachedBytes: Long): Boolean =
    contentLength > 0 && cachedBytes >= contentLength
