package com.ysiken.music.core.player

import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ana iş parçacığında (main thread) `runBlocking(Dispatchers.IO)` ile veritabanı
 * sorgulamasını tamamen ortadan kaldıran bellek-içi O(1) çevrimdışı çalınabilirlik indeksi.
 *
 * İndirilen yerel dosyaları ([LibraryRepository.downloadedFilesIncludingHidden]) ve
 * SimpleCache tam-önbellek revizyonlarını ([CacheManager.revision]) arka planda dinleyerek
 * [playableIds], [downloadedIds] ve [cachedIds] akışlarını anlık tutar.
 */
@Singleton
class PlayableIndex @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val cacheManager: CacheManager,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private val localFiles = ConcurrentHashMap<String, File>()

    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _cachedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _playableIds = MutableStateFlow<Set<String>>(emptySet())
    private val initialDownloadsLoaded = CompletableDeferred<Unit>()
    private val initialCacheLoaded = CompletableDeferred<Unit>()

    val playableIds: StateFlow<Set<String>> = _playableIds.asStateFlow()
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds.asStateFlow()
    val cachedIds: StateFlow<Set<String>> = _cachedIds.asStateFlow()

    /**
     * Waits for the first database and cache snapshots before offline consumers
     * build a one-time candidate list.
     */
    suspend fun awaitInitialSnapshot(): Set<String> {
        initialDownloadsLoaded.await()
        initialCacheLoaded.await()
        return _playableIds.value
    }

    init {
        appScope.launch(Dispatchers.IO) {
            try {
                libraryRepository.downloadedFilesIncludingHidden().collect { rows ->
                    val freshFiles = HashMap<String, File>(rows.size)
                    val visibleDownloaded = HashSet<String>(rows.size)
                    for (row in rows) {
                        val path = row.filePath
                        if (row.downloaded && !path.isNullOrBlank()) {
                            val file = File(path)
                            if (file.exists() && file.length() > 0L) {
                                freshFiles[row.videoId] = file
                                if (!row.hidden) {
                                    visibleDownloaded.add(row.videoId)
                                }
                            }
                        }
                    }
                    localFiles.keys.retainAll(freshFiles.keys)
                    localFiles.putAll(freshFiles)
                    _downloadedIds.value = visibleDownloaded
                    _playableIds.value = visibleDownloaded + _cachedIds.value
                    initialDownloadsLoaded.complete(Unit)
                }
            } finally {
                initialDownloadsLoaded.complete(Unit)
            }
        }

        appScope.launch(Dispatchers.IO) {
            val initial = runCatching { cacheManager.fullyCachedVideoIds() }.getOrDefault(emptySet())
            _cachedIds.value = initial
            _playableIds.value = _downloadedIds.value + initial
            initialCacheLoaded.complete(Unit)

            cacheManager.revision
                .debounce(1_000L)
                .collect {
                    val full = runCatching { cacheManager.fullyCachedVideoIds() }.getOrDefault(emptySet())
                    _cachedIds.value = full
                    _playableIds.value = _downloadedIds.value + full
                }
        }
    }

    /**
     * O(1) bellek okuması — ana thread'de güvenle çağrılabilir, disk veya DB bloklaması yapmaz.
     */
    fun isPlayable(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        if (videoId in _playableIds.value || localFiles.containsKey(videoId)) return true
        return cacheManager.isVideoFullyCached(videoId)
    }

    /**
     * O(1) yerel dosya sorgulaması — dosya mevcut ve boyutu sıfırdan büyükse döner.
     */
    fun localFileOf(videoId: String): File? {
        if (videoId.isBlank()) return null
        return localFiles[videoId]?.takeIf { it.exists() && it.length() > 0L }
    }

    /**
     * Bir ses akışı kapandığında tam-cache durumunu anında indekslemek için çağrılır.
     */
    fun notifyStreamClosed(videoId: String) {
        if (videoId.isNotBlank()) {
            appScope.launch(Dispatchers.IO) {
                if (cacheManager.isFullyCached(videoId)) {
                    _cachedIds.update { it + videoId }
                    _playableIds.value = _downloadedIds.value + _cachedIds.value
                }
            }
        }
        cacheManager.onStreamAccess(videoId)
    }
}
