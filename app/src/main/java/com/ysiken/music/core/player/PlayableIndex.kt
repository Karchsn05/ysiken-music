package com.ysiken.music.core.player

import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ana iş parçacığında (main thread) `runBlocking(Dispatchers.IO)` ile veritabanı
 * sorgulamasını tamamen ortadan kaldıran bellek-içi O(1) çevrimdışı çalınabilirlik indeksi.
 *
 * İndirilen yerel dosyaları ([LibraryRepository.downloadedFilesIncludingHidden]) ve
 * SimpleCache tam-önbellek revizyonlarını ([CacheManager.revision]) arka planda dinleyerek
 * [playableIds], [downloadedIds] ve [cachedIds] akışlarını anlık tutar.
 *
 * D2 tek-yazıcı kuralı: [_playableIds] yalnızca tek combine korutini tarafından yazılır.
 * İndirilenler korutini yalnız [_downloadedIds]'i, cache korutini ve
 * [notifyStreamClosed] yalnız [_cachedIds]'i yazar; birleşim her zaman en güncel iki
 * kümeden yeniden hesaplanır, böylece eşzamanlı yazımlar birbirinin güncellemesini ezemez.
 */
@Singleton
class PlayableIndex @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val cacheManager: CacheManager,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    @Volatile
    private var localFiles: Map<String, File> = emptyMap()

    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _cachedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _playableIds = MutableStateFlow<Set<String>>(emptySet())
    private val downloadsReady = MutableStateFlow(false)
    private val cacheReady = MutableStateFlow(false)
    private val initialSnapshot = CompletableDeferred<Set<String>>()

    val playableIds: StateFlow<Set<String>> = _playableIds.asStateFlow()
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds.asStateFlow()
    val cachedIds: StateFlow<Set<String>> = _cachedIds.asStateFlow()

    /**
     * Waits for the first database and cache snapshots before offline consumers
     * build a one-time candidate list.
     */
    suspend fun awaitInitialSnapshot(): Set<String> {
        return initialSnapshot.await()
    }

    init {
        // TEK YAZICI: _playableIds'yi yalnız bu combine korutini yazar.
        // KRİTİK: initialSnapshot yalnız downloadsReady && cacheReady iken ve
        // _playableIds.value yazıldıktan SONRA tamamlanır; aksi halde başlangıçtaki
        // emptySet() değeri erken snapshot olarak tamamlanır ve çağıranlar boş listeyle ilerler.
        appScope.launch(Dispatchers.IO) {
            combine(_downloadedIds, _cachedIds, downloadsReady, cacheReady) { downloaded, cached, dReady, cReady ->
                val playable = downloaded + cached
                _playableIds.value = playable
                if (dReady && cReady) {
                    initialSnapshot.complete(playable)
                }
                playable
            }.collect { }
        }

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
                    // Tek referans değişimi: çok aşamalı güncelleme penceresi yok.
                    localFiles = freshFiles
                    _downloadedIds.value = visibleDownloaded
                    downloadsReady.value = true
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            } finally {
                downloadsReady.value = true
            }
        }

        appScope.launch(Dispatchers.IO) {
            try {
                // WP-09: tarama hatasında önceki küme boş kümeyle ezilmez (süreklilik korunur).
                val initial = runCatching { cacheManager.fullyCachedVideoIds() }.getOrNull()
                if (initial != null) _cachedIds.value = initial
            } finally {
                cacheReady.value = true
            }

            cacheManager.revision
                .debounce(1_000L)
                .collect {
                    // WP-09: tarama hatasında önceki küme boş kümeyle ezilmez (süreklilik korunur).
                    val full = runCatching { cacheManager.fullyCachedVideoIds() }.getOrNull()
                    if (full != null) _cachedIds.value = full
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
                }
            }
        }
        cacheManager.onStreamAccess(videoId)
    }
}
