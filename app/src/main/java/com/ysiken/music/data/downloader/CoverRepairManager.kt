package com.ysiken.music.data.downloader

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.ysiken.music.core.database.LocalCoverUpdate
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.parser.highResThumbnail
import com.ysiken.music.core.network.parser.lowResThumbnail
import com.ysiken.music.data.local.DeviceAudioMediaId
import com.ysiken.music.data.local.LocalAudioArtworkResolver
import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rapor B6 & C.11 — Yerel İndirme Kapak Onarma Yöneticisi:
 * Cihazdaki indirilmiş şarkılarda eksik olan (`localThumbPath` / `localCoverPath` null
 * veya diskte dosya yok) kapak görsellerini arka planda indirir, `filesDir/covers/`
 * altına kaydeder, Room'u günceller ve ses dosyası mevcutsa `AudioTagger` ile
 * kapak görselini ses dosyasına da gömer.
 */
@Singleton
class CoverRepairManager internal constructor(
    private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val innertubeClient: InnertubeClient,
    private val tagger: AudioTagger,
    private val connectivityPolicy: ConnectivityPolicy,
    private val appScope: CoroutineScope,
    private val localArtworkResolver: LocalAudioArtworkResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val startupDelayMs: Long = DEFAULT_STARTUP_DELAY_MS,
    private val onlineDebounceMs: Long = DEFAULT_ONLINE_DEBOUNCE_MS,
    private val autoRepairCooldownMs: Long = DEFAULT_AUTO_REPAIR_COOLDOWN_MS,
    private val negativeCacheTtlMs: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        libraryRepository: LibraryRepository,
        innertubeClient: InnertubeClient,
        tagger: AudioTagger,
        connectivityPolicy: ConnectivityPolicy,
        @ApplicationScope appScope: CoroutineScope,
    ) : this(
        context = context,
        libraryRepository = libraryRepository,
        innertubeClient = innertubeClient,
        tagger = tagger,
        connectivityPolicy = connectivityPolicy,
        appScope = appScope,
        localArtworkResolver = LocalAudioArtworkResolver(context),
    )

    private data class NegativeCacheEntry(
        val timestampMs: Long,
        val fingerprint: String,
    )

    private data class PendingTagTask(
        val audioFile: File,
        val artist: String,
        val title: String,
        val album: String?,
        val thumbnailUrl: String?,
        val artworkBytes: ByteArray,
    )

    private val mutex = Mutex()
    private val negativeCache = ConcurrentHashMap<String, NegativeCacheEntry>()
    @Volatile
    private var negativeCacheLoaded = false
    @Volatile
    private var lastAutoRepairAtMs: Long? = null

    private val _isRepairing = MutableStateFlow(false)
    val isRepairing: StateFlow<Boolean> = _isRepairing.asStateFlow()

    private val _repairedCount = MutableStateFlow(0)
    val repairedCount: StateFlow<Int> = _repairedCount.asStateFlow()

    init {
        startConnectivityAutoRepair()
    }

    @OptIn(FlowPreview::class)
    private fun startConnectivityAutoRepair() {
        appScope.launch(ioDispatcher) {
            if (startupDelayMs > 0L) {
                delay(startupDelayMs)
            }
            connectivityPolicy.isEffectiveOffline
                .let { flow ->
                    if (onlineDebounceMs > 0L) flow.debounce(onlineDebounceMs) else flow
                }
                .filter { isOffline -> !isOffline }
                .conflate()
                .collect {
                    val now = nowMs()
                    val lastRun = lastAutoRepairAtMs
                    if (lastRun == null || now - lastRun >= autoRepairCooldownMs) {
                        runCatchingCancellable { repairMissingCovers() }
                        lastAutoRepairAtMs = nowMs()
                    }
                }
        }
    }

    @VisibleForTesting
    internal fun clearNegativeCache() {
        negativeCache.clear()
        negativeCacheLoaded = false
        runCatching {
            context.getSharedPreferences(NEG_CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    private fun ensureNegativeCacheLoaded(now: Long) {
        if (negativeCacheLoaded) return
        val prefs = runCatching {
            context.getSharedPreferences(NEG_CACHE_PREFS, Context.MODE_PRIVATE)
        }.getOrNull()
        if (prefs == null) {
            negativeCacheLoaded = true
            return
        }
        val expiredKeys = mutableListOf<String>()
        for ((key, value) in prefs.all) {
            val raw = value as? String ?: continue
            val sep = raw.indexOf('|')
            if (sep <= 0) {
                expiredKeys += key
                continue
            }
            val ts = raw.substring(0, sep).toLongOrNull()
            val fp = raw.substring(sep + 1)
            if (ts == null || now - ts >= negativeCacheTtlMs) {
                expiredKeys += key
            } else {
                negativeCache[key] = NegativeCacheEntry(ts, fp)
            }
        }
        if (expiredKeys.isNotEmpty()) {
            runCatching {
                val editor = prefs.edit()
                for (k in expiredKeys) editor.remove(k)
                editor.apply()
            }
        }
        negativeCacheLoaded = true
    }

    private fun buildNegativeFingerprint(
        filePath: String?,
        localThumbPath: String?,
        localCoverPath: String?,
        thumbnail: String,
        thumbnailHigh: String?,
        probedOnline: Boolean,
    ): String {
        val fileStamp = when {
            filePath.isNullOrBlank() -> "none"
            filePath.startsWith("content://") -> "content"
            else -> {
                val f = File(filePath)
                if (f.exists() && f.isFile) "${f.lastModified()}:${f.length()}" else "missing"
            }
        }
        return "$fileStamp|${localThumbPath.orEmpty()}|${localCoverPath.orEmpty()}|$thumbnail|${thumbnailHigh.orEmpty()}|$probedOnline"
    }

    private fun isNegativelyCached(
        videoId: String,
        fingerprint: String,
        now: Long,
        pendingPrefsRemovals: MutableList<String>,
    ): Boolean {
        val entry = negativeCache[videoId] ?: return false
        if (now - entry.timestampMs >= negativeCacheTtlMs || entry.fingerprint != fingerprint) {
            negativeCache.remove(videoId, entry)
            pendingPrefsRemovals += videoId
            return false
        }
        return true
    }

    private fun flushNegativeCacheChanges(
        putEntries: Map<String, NegativeCacheEntry>,
        removedKeys: List<String>,
    ) {
        if (putEntries.isEmpty() && removedKeys.isEmpty()) return
        runCatching {
            val editor = context.getSharedPreferences(NEG_CACHE_PREFS, Context.MODE_PRIVATE).edit()
            for (k in removedKeys) {
                editor.remove(k)
            }
            for ((k, entry) in putEntries) {
                editor.putString(k, "${entry.timestampMs}|${entry.fingerprint}")
            }
            editor.apply()
        }
    }

    /**
     * Eksik kapak görsellerini tarar ve onarır.
     * Çevrimdışıyken yalnızca ses dosyasına gömülü kapak / yerel medya deposu
     * onarımı çalışır; çevrimiçiyken HTTP kapak indirme de devreye girer.
     * @return bu çalışmada başarıyla onarılan şarkı sayısı
     */
    suspend fun repairMissingCovers(): Int = withContext(ioDispatcher) {
        mutex.withLock {
            _isRepairing.value = true
            var repairedThisRun = 0
            try {
                val now = nowMs()
                ensureNegativeCacheLoaded(now)

                val downloaded = runCatchingCancellable { libraryRepository.downloadedSongsOnce() }
                    .getOrDefault(emptyList())
                val missing = downloaded.filter { song ->
                    val thumbMissing = !isReadableLocalCoverFile(song.localThumbPath)
                    val coverMissing = !isReadableLocalCoverFile(song.localCoverPath)
                    thumbMissing || coverMissing
                }
                if (missing.isEmpty()) return@withLock 0

                val coversDir = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }

                suspend fun fetchBytes(vararg urls: String): ByteArray? {
                    for (url in urls) {
                        if (url.isBlank()) continue
                        if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                        // WP-09 (sınıf 1): CE yutulursa iptal edilmiş onarım sonraki
                        // şarkılara/sahte negatif kayda devam ederdi.
                        runCatchingCancellable {
                            return innertubeClient.getBytes(url).takeIf { it.isNotEmpty() }
                        }
                    }
                    return null
                }

                val offlineNow = connectivityPolicy.isOfflineNow()
                val pendingUpdates = mutableListOf<LocalCoverUpdate>()
                val pendingTags = mutableListOf<PendingTagTask>()
                val newNegativeEntries = mutableMapOf<String, NegativeCacheEntry>()
                val negativeRemovals = mutableListOf<String>()

                for (song in missing) {
                    if (song.videoId.startsWith("device-audio:")) {
                        val fp = buildNegativeFingerprint(
                            filePath = song.filePath,
                            localThumbPath = song.localThumbPath,
                            localCoverPath = song.localCoverPath,
                            thumbnail = song.thumbnail,
                            thumbnailHigh = song.thumbnailHigh,
                            probedOnline = false,
                        )
                        if (isNegativelyCached(song.videoId, fp, now, negativeRemovals)) {
                            continue
                        }
                        val localId = DeviceAudioMediaId.decode(song.videoId)
                        if (localId != null) {
                            val diskPath = song.filePath?.takeIf { it.isNotBlank() && !it.startsWith("content://") }
                            val resolved = localArtworkResolver.resolve(
                                id = localId,
                                contentUri = DeviceAudioMediaId.contentUri(localId),
                                albumId = song.albumId?.toLongOrNull(),
                                filePath = diskPath,
                            )
                            if (resolved.localThumbPath != null || resolved.localCoverPath != null) {
                                if (negativeCache.remove(song.videoId) != null) {
                                    negativeRemovals += song.videoId
                                }
                                pendingUpdates += LocalCoverUpdate(
                                    videoId = song.videoId,
                                    localThumbPath = resolved.localThumbPath,
                                    localCoverPath = resolved.localCoverPath,
                                    thumbnailHigh = song.thumbnailHigh,
                                )
                            } else {
                                val entry = NegativeCacheEntry(now, fp)
                                negativeCache[song.videoId] = entry
                                newNegativeEntries[song.videoId] = entry
                            }
                        }
                        continue
                    }

                    val probedOnline = !offlineNow
                    val fp = buildNegativeFingerprint(
                        filePath = song.filePath,
                        localThumbPath = song.localThumbPath,
                        localCoverPath = song.localCoverPath,
                        thumbnail = song.thumbnail,
                        thumbnailHigh = song.thumbnailHigh,
                        probedOnline = probedOnline,
                    )
                    if (isNegativelyCached(song.videoId, fp, now, negativeRemovals)) {
                        continue
                    }

                    val coverStem = tagger.safeCoverStem(song.videoId)
                    val thumbFile = File(coversDir, "${coverStem}_thumb.jpg")
                    val coverFile = File(coversDir, "${coverStem}_cover.jpg")

                    val embeddedBytes = extractEmbeddedFromSongPath(song.filePath)

                    val rawThumb = song.thumbnailHigh?.takeIf { it.isNotBlank() } ?: song.thumbnail
                    val isHttpThumb = rawThumb.startsWith("http://") || rawThumb.startsWith("https://")
                    val highUrl = if (isHttpThumb) highResThumbnail(rawThumb) else ""
                    val lowUrl = if (isHttpThumb) lowResThumbnail(rawThumb) else ""
                    val isYouTube = isYouTubeVideoId(song.videoId)

                    var fetchedHighBytes: ByteArray? = null
                    var fetchedLowBytes: ByteArray? = null
                    if (!offlineNow) {
                        fetchedHighBytes = if (isYouTube) {
                            fetchBytes(
                                highUrl,
                                "https://i.ytimg.com/vi/${song.videoId}/maxresdefault.jpg",
                                "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg",
                            )
                        } else {
                            fetchBytes(highUrl)
                        }

                        fetchedLowBytes = if (lowUrl == highUrl && fetchedHighBytes != null) {
                            fetchedHighBytes
                        } else if (isYouTube) {
                            fetchBytes(
                                lowUrl,
                                "https://i.ytimg.com/vi/${song.videoId}/mqdefault.jpg",
                            )
                        } else {
                            fetchBytes(lowUrl)
                        }
                    }

                    val thumbMissing = !isReadableLocalCoverFile(song.localThumbPath)
                    val coverMissing = !isReadableLocalCoverFile(song.localCoverPath)

                    val effectiveHighBytes = fetchedHighBytes ?: embeddedBytes ?: fetchedLowBytes
                    val effectiveLowBytes = fetchedLowBytes ?: fetchedHighBytes ?: embeddedBytes

                    if (effectiveHighBytes != null && (!coverFile.exists() || !coverFile.isFile || coverFile.length() <= 0L)) {
                        runCatching { coverFile.writeBytes(effectiveHighBytes) }
                    }
                    if (effectiveLowBytes != null && (!thumbFile.exists() || !thumbFile.isFile || thumbFile.length() <= 0L)) {
                        runCatching { thumbFile.writeBytes(effectiveLowBytes) }
                    }

                    val resolvedThumbPath = thumbFile.takeIf { it.exists() && it.isFile && it.length() > 0L }?.absolutePath
                    val resolvedCoverPath = coverFile.takeIf { it.exists() && it.isFile && it.length() > 0L }?.absolutePath

                    val repairedAnyMissing =
                        (thumbMissing && resolvedThumbPath != null) ||
                            (coverMissing && resolvedCoverPath != null)

                    if (repairedAnyMissing) {
                        if (negativeCache.remove(song.videoId) != null) {
                            negativeRemovals += song.videoId
                        }
                        pendingUpdates += LocalCoverUpdate(
                            videoId = song.videoId,
                            localThumbPath = resolvedThumbPath,
                            localCoverPath = resolvedCoverPath,
                            thumbnailHigh = highUrl.takeIf { it.isNotBlank() } ?: song.thumbnailHigh,
                        )
                        val audioFile = song.filePath?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { File(it) }
                        val fetchedArtwork = fetchedHighBytes ?: fetchedLowBytes
                        if (audioFile != null && audioFile.exists() && audioFile.isFile && fetchedArtwork != null && embeddedBytes == null) {
                            pendingTags += PendingTagTask(
                                audioFile = audioFile,
                                artist = song.artist,
                                title = song.title,
                                album = song.albumName,
                                thumbnailUrl = highUrl.takeIf { it.isNotBlank() },
                                artworkBytes = fetchedArtwork,
                            )
                        }
                    } else {
                        val entry = NegativeCacheEntry(now, fp)
                        negativeCache[song.videoId] = entry
                        newNegativeEntries[song.videoId] = entry
                    }
                }

                if (pendingUpdates.isNotEmpty()) {
                    val batchUpdated = runCatchingCancellable {
                        libraryRepository.updateLocalCoversBatch(pendingUpdates)
                    }.isSuccess
                    if (batchUpdated) {
                        repairedThisRun = pendingUpdates.size
                        _repairedCount.update { it + repairedThisRun }
                        for (task in pendingTags) {
                            runCatchingCancellable {
                                tagger.tag(
                                    file = task.audioFile,
                                    artist = task.artist,
                                    title = task.title,
                                    album = task.album,
                                    thumbnailUrl = task.thumbnailUrl,
                                    artworkBytes = task.artworkBytes,
                                )
                            }
                        }
                    }
                }

                flushNegativeCacheChanges(newNegativeEntries, negativeRemovals)

                if (repairedThisRun > 0) {
                    Log.i(TAG, "repairMissingCovers: $repairedThisRun şarkının kapağı onarıldı")
                }
                repairedThisRun
            } finally {
                _isRepairing.value = false
            }
        }
    }

    /**
     * Yerel `device-audio:` şarkılar için eksik kapakları yerel medya deposu / gömülü
     * etiketler üzerinden onarır (ağa çıkmaz).
     */
    suspend fun repairDeviceAudioCovers(songs: List<Song>): Int = withContext(ioDispatcher) {
        if (songs.isEmpty()) return@withContext 0
        mutex.withLock {
            val now = nowMs()
            ensureNegativeCacheLoaded(now)
            val pendingUpdates = mutableListOf<LocalCoverUpdate>()
            val newNegativeEntries = mutableMapOf<String, NegativeCacheEntry>()
            val negativeRemovals = mutableListOf<String>()

            for (song in songs) {
                val localId = DeviceAudioMediaId.decode(song.videoId) ?: continue
                val thumbMissing = !isReadableLocalCoverFile(song.localThumbPath)
                val coverMissing = !isReadableLocalCoverFile(song.localCoverPath)
                if (!thumbMissing && !coverMissing) continue

                val diskPath = song.localAudioUri?.takeIf { !it.startsWith("content://") }
                val fp = buildNegativeFingerprint(
                    filePath = diskPath,
                    localThumbPath = song.localThumbPath,
                    localCoverPath = song.localCoverPath,
                    thumbnail = song.thumbnail,
                    thumbnailHigh = song.thumbnailHigh,
                    probedOnline = false,
                )
                if (isNegativelyCached(song.videoId, fp, now, negativeRemovals)) {
                    continue
                }

                val resolved = localArtworkResolver.resolve(
                    id = localId,
                    contentUri = DeviceAudioMediaId.contentUri(localId),
                    albumId = song.albumId?.toLongOrNull(),
                    filePath = diskPath,
                )
                if (resolved.localThumbPath != null || resolved.localCoverPath != null) {
                    if (negativeCache.remove(song.videoId) != null) {
                        negativeRemovals += song.videoId
                    }
                    pendingUpdates += LocalCoverUpdate(
                        videoId = song.videoId,
                        localThumbPath = resolved.localThumbPath,
                        localCoverPath = resolved.localCoverPath,
                        thumbnailHigh = song.thumbnailHigh,
                    )
                } else {
                    val entry = NegativeCacheEntry(now, fp)
                    negativeCache[song.videoId] = entry
                    newNegativeEntries[song.videoId] = entry
                }
            }

            var repaired = 0
            if (pendingUpdates.isNotEmpty()) {
                val batchUpdated = runCatchingCancellable {
                    libraryRepository.updateLocalCoversBatch(pendingUpdates)
                }.isSuccess
                if (batchUpdated) {
                    repaired = pendingUpdates.size
                    _repairedCount.update { it + repaired }
                }
            }
            flushNegativeCacheChanges(newNegativeEntries, negativeRemovals)
            repaired
        }
    }

    private fun extractEmbeddedFromSongPath(filePath: String?): ByteArray? {
        if (filePath.isNullOrBlank()) return null
        if (filePath.startsWith("content://")) {
            return runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, Uri.parse(filePath))
                    mmr.embeddedPicture?.takeIf { it.isNotEmpty() }
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
        }
        return tagger.extractEmbeddedArtwork(File(filePath))
    }

    internal companion object {
        const val TAG = "CoverRepairManager"
        private const val NEG_CACHE_PREFS = "ysiken_cover_repair_neg_cache"
        const val DEFAULT_STARTUP_DELAY_MS = 10_000L
        const val DEFAULT_ONLINE_DEBOUNCE_MS = 2_000L
        const val DEFAULT_AUTO_REPAIR_COOLDOWN_MS = 60_000L
        const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 24L * 60 * 60_000L

        internal fun isReadableLocalCoverFile(path: String?): Boolean {
            val trimmed = path?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            return when {
                trimmed.startsWith("content://") -> true
                trimmed.startsWith("file://") -> {
                    val filePath = runCatching { Uri.parse(trimmed).path }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: return false
                    File(filePath).let { it.exists() && it.isFile && it.length() > 0L }
                }
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> false
                else -> File(trimmed).let { it.exists() && it.isFile && it.length() > 0L }
            }
        }

        internal fun isYouTubeVideoId(videoId: String): Boolean =
            videoId.isNotBlank() &&
                !videoId.startsWith("vk:") &&
                !videoId.startsWith("archive:") &&
                !videoId.startsWith("shazam:") &&
                !videoId.startsWith("device-audio:") &&
                !videoId.contains(':')
    }
}

// WP-09 (sınıf 1): suspend DAO/ağ çağrılarında CancellationException yutulmaz;
// diğer hatalar eski runCatching davranışıyla yutulur/default döner.
private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
