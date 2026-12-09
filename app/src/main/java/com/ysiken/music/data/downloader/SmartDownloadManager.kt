package com.ysiken.music.data.downloader

import android.util.Log
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.player.CacheManager
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rapor B.5, B.6, B.7, B.9 — Akıllı İndirme Yöneticisi:
 * - B.5 Offline Mix: Son 30 günde sık dinlenen (>= 3) parçaları kotaya göre otomatik indirir.
 * - B.6 Beğenilenleri Otomatik İndir: Kullanıcı kaynaklı beğenileri kuyruğa alır.
 * - B.7 Çalma Listesini Çevrimdışı Yap: Seçilen çalma listesindeki eksik şarkıları indirir.
 * - B.9 Önbellekten Kalıcılaştır: ExoPlayer önbelleğinde %100 tam olan şarkıları ağ harcamadan kaydeder.
 */
@Singleton
class SmartDownloadManager @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val libraryRepository: LibraryRepository,
    private val downloadEngine: DownloadEngine,
    private val cacheManager: CacheManager,
    private val settingsRepository: SettingsRepository,
    private val connectivityPolicy: ConnectivityPolicy,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    init {
        appScope.launch(Dispatchers.IO) {
            combine(
                settingsRepository.settings,
                connectivityPolicy.allowBackgroundDownload,
            ) { settings, allowDownload ->
                Triple(
                    allowDownload && settings.autoDownloadLiked,
                    allowDownload && settings.smartOfflineMixEnabled,
                    settings.smartOfflineMixQuotaMb,
                )
            }
                .distinctUntilChanged()
                .collect { (shouldSyncLiked, shouldRunMix, _) ->
                    if (shouldSyncLiked) {
                        runCatchingCancellable { syncLikedSongsIfEnabled() }
                    }
                    if (shouldRunMix) {
                        runCatchingCancellable { runSmartOfflineMixIfEligible() }
                    }
                }
        }
    }

    /**
     * B.5 — Offline Mix: `smartOfflineMixEnabled` açık ve arka plan indirme serbestse
     * son 30 günde >= 3 kez dinlenen indirilmemiş adayları kota sınırına göre kuyruğa alır.
     */
    suspend fun runSmartOfflineMixIfEligible(): Int = withContext(Dispatchers.IO) {
        val settings = settingsRepository.settings.value
        if (!settings.smartOfflineMixEnabled || !connectivityPolicy.allowBackgroundDownloadNow()) {
            return@withContext 0
        }
        val since = System.currentTimeMillis() - THIRTY_DAYS_MS
        val candidates = runCatchingCancellable {
            libraryRepository.smartOfflineMixCandidates(
                since = since,
                minPlays = MIN_OFFLINE_MIX_PLAYS,
                limit = MAX_OFFLINE_MIX_CANDIDATES,
            )
        }.getOrDefault(emptyList())
        if (candidates.isEmpty()) return@withContext 0

        val quotaBytes = settings.smartOfflineMixQuotaMb.toLong().coerceAtLeast(0L) * 1024L * 1024L
        val currentMixDownloadedBytes = runCatchingCancellable {
            libraryRepository.smartOfflineMixDownloadedBytes(since = since, minPlays = MIN_OFFLINE_MIX_PLAYS)
        }.getOrDefault(0L)

        val activeIds = downloadEngine.tasks.value
            .asSequence()
            .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }
            .mapTo(HashSet()) { it.videoId }
        val pendingCandidates = candidates.filter { it.videoId in activeIds }
        val eligibleCandidates = candidates.filterNot { it.videoId in activeIds }

        val selected = computeOfflineMixSelection(
            candidates = eligibleCandidates,
            quotaBytes = quotaBytes,
            currentUsedBytes = currentMixDownloadedBytes,
            estimatedSongBytes = DEFAULT_ESTIMATED_SONG_BYTES,
            pendingCandidates = pendingCandidates,
        )
        selected.forEach { entity ->
            downloadEngine.enqueuePreferringCache(entity.toDomainSong())
        }
        if (selected.isNotEmpty()) {
            DownloadService.start(context)
            Log.i(TAG, "runSmartOfflineMixIfEligible: ${selected.size} aday kuyruğa alındı")
        }
        selected.size
    }

    /**
     * B.6 — Beğenilenleri Otomatik İndir: `autoDownloadLiked` açık ve arka plan
     * indirme serbestse kullanıcı kaynaklı, indirilmemiş beğenileri kuyruğa alır.
     * Eşitlemeden gelen beğeniler DAO aday sorgusunda özellikle dışarıda tutulur.
     */
    suspend fun syncLikedSongsIfEnabled(): Int = withContext(Dispatchers.IO) {
        val settings = settingsRepository.settings.value
        if (!settings.autoDownloadLiked || !connectivityPolicy.allowBackgroundDownloadNow()) {
            return@withContext 0
        }
        val candidates = runCatchingCancellable { libraryRepository.likedNotDownloadedSongs() }
            .getOrDefault(emptyList())
        if (candidates.isEmpty()) return@withContext 0
        candidates.forEach { entity ->
            downloadEngine.enqueuePreferringCache(entity.toDomainSong())
        }
        if (candidates.isNotEmpty()) {
            DownloadService.start(context)
            Log.i(TAG, "syncLikedSongsIfEnabled: ${candidates.size} beğenilen şarkı kuyruğa alındı")
        }
        candidates.size
    }

    /**
     * B.7 — Çalma Listesini Çevrimdışı Yap: Verilen çalma listesindeki henüz
     * indirilmemiş tüm şarkıları [DownloadEngine.enqueuePreferringCache] ile kuyruğa alır.
     * @return kuyruğa alınan şarkı sayısı
     */
    suspend fun syncPlaylistOffline(playlistId: Long): Int = withContext(Dispatchers.IO) {
        val songs = runCatchingCancellable { libraryRepository.playlistSongs(playlistId).first() }
            .getOrDefault(emptyList())
        val notDownloaded = songs.filter { !it.downloaded }
        notDownloaded.forEach { entity ->
            downloadEngine.enqueuePreferringCache(entity.toDomainSong())
        }
        if (notDownloaded.isNotEmpty()) {
            DownloadService.start(context)
            Log.i(TAG, "syncPlaylistOffline($playlistId): ${notDownloaded.size} şarkı kuyruğa alındı")
        }
        notDownloaded.size
    }

    /**
     * B.9 — Önbellekten Kalıcılaştır: ExoPlayer SimpleCache içinde %100 tam bulunan
     * ve henüz indirilmemiş şarkıları sıfır ağ kullanımıyla İndirilenler'e kaydeder.
     * @return kuyruğa alınan şarkı sayısı
     */
    suspend fun saveAllCachedToDownloads(): Int = withContext(Dispatchers.IO) {
        val cachedIds = runCatching { cacheManager.fullyCachedVideoIds() }
            .getOrDefault(emptySet())
        if (cachedIds.isEmpty()) return@withContext 0

        val entities = runCatchingCancellable { libraryRepository.getSongsByIds(cachedIds.toList()) }
            .getOrDefault(emptyList())
        val toSave = entities.filter { !it.downloaded }
        toSave.forEach { entity ->
            downloadEngine.enqueueFromCache(entity.toDomainSong())
        }
        Log.i(TAG, "saveAllCachedToDownloads: ${toSave.size} önbellek şarkısı kalıcı indirmeye alındı")
        toSave.size
    }

    private fun SongEntity.toDomainSong(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        localThumbPath = localThumbPath,
        localCoverPath = localCoverPath,
        albumId = albumId,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
        playCount = playCount,
    )

    companion object {
        private const val TAG = "SmartDownloadManager"
        private const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L
        private const val MIN_OFFLINE_MIX_PLAYS = 3
        private const val MAX_OFFLINE_MIX_CANDIDATES = 50
    }
}

internal const val DEFAULT_ESTIMATED_SONG_BYTES: Long = 4L * 1024L * 1024L

/**
 * B.5 — Offline Mix kota seçim kararı (saf; unit test kontratı):
 * Kalan kota (`quotaBytes - currentUsedBytes`) içinde parça başı ortalama
 * [estimatedSongBytes] (~4 MB) varsayımıyla kaç adayın seçileceğini hesaplar.
 */
internal fun <T> computeOfflineMixSelection(
    candidates: List<T>,
    quotaBytes: Long,
    currentUsedBytes: Long = 0L,
    estimatedSongBytes: Long = DEFAULT_ESTIMATED_SONG_BYTES,
    pendingCandidates: List<T> = emptyList(),
): List<T> {
    if (candidates.isEmpty() || quotaBytes <= 0L || estimatedSongBytes <= 0L) return emptyList()
    val pendingBytes = pendingCandidates.size.toLong() * estimatedSongBytes
    val remainingBytes = (quotaBytes - currentUsedBytes - pendingBytes).coerceAtLeast(0L)
    val eligible = candidates.filterNot { it in pendingCandidates }
    val maxCount = (remainingBytes / estimatedSongBytes).coerceAtMost(eligible.size.toLong()).toInt()
    if (maxCount <= 0) return emptyList()
    return eligible.take(maxCount)
}

// WP-09 (sınıf 1): suspend DAO çağrılarında CancellationException yutulmaz;
// diğer hatalar eski runCatching davranışıyla default döner (arka plan best-effort korunur).
private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
