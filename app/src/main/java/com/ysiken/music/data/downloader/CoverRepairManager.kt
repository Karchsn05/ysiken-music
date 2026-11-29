package com.ysiken.music.data.downloader

import android.content.Context
import android.util.Log
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.parser.highResThumbnail
import com.ysiken.music.core.network.parser.lowResThumbnail
import com.ysiken.music.di.ApplicationScope
import com.ysiken.music.domain.repository.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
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
class CoverRepairManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val innertubeClient: InnertubeClient,
    private val tagger: AudioTagger,
    private val connectivityPolicy: ConnectivityPolicy,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private val mutex = Mutex()

    private val _isRepairing = MutableStateFlow(false)
    val isRepairing: StateFlow<Boolean> = _isRepairing.asStateFlow()

    private val _repairedCount = MutableStateFlow(0)
    val repairedCount: StateFlow<Int> = _repairedCount.asStateFlow()

    init {
        appScope.launch(Dispatchers.IO) {
            connectivityPolicy.isEffectiveOffline
                .filter { isOffline -> !isOffline }
                .collect {
                    runCatching { repairMissingCovers() }
                }
        }
    }

    /**
     * Eksik kapak görsellerini tarar ve onarır.
     * @return bu çalışmada başarıyla onarılan şarkı sayısı
     */
    suspend fun repairMissingCovers(): Int = withContext(Dispatchers.IO) {
        if (connectivityPolicy.isOfflineNow()) return@withContext 0
        mutex.withLock {
            if (connectivityPolicy.isOfflineNow()) return@withLock 0
            _isRepairing.value = true
            var repairedThisRun = 0
            try {
                val downloaded = runCatching { libraryRepository.downloadedSongsOnce() }
                    .getOrDefault(emptyList())
                val missing = downloaded.filter { song ->
                    val thumbMissing = song.localThumbPath.isNullOrBlank() || !File(song.localThumbPath).exists()
                    val coverMissing = song.localCoverPath.isNullOrBlank() || !File(song.localCoverPath).exists()
                    thumbMissing || coverMissing
                }
                if (missing.isEmpty()) return@withLock 0

                val coversDir = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }

                suspend fun fetchBytes(vararg urls: String): ByteArray? {
                    for (url in urls) {
                        if (url.isBlank()) continue
                        runCatching {
                            return innertubeClient.getBytes(url).takeIf { it.isNotEmpty() }
                        }
                    }
                    return null
                }

                for (song in missing) {
                    if (connectivityPolicy.isOfflineNow()) break

                    val thumbMissing = song.localThumbPath.isNullOrBlank() || !File(song.localThumbPath).exists()
                    val coverMissing = song.localCoverPath.isNullOrBlank() || !File(song.localCoverPath).exists()
                    val thumbFile = File(coversDir, "${song.videoId}_thumb.jpg")
                    val coverFile = File(coversDir, "${song.videoId}_cover.jpg")

                    val rawThumb = song.thumbnailHigh?.takeIf { it.isNotBlank() } ?: song.thumbnail
                    val highUrl = highResThumbnail(rawThumb)
                    val lowUrl = lowResThumbnail(rawThumb)

                    val highBytes = fetchBytes(
                        highUrl,
                        "https://i.ytimg.com/vi/${song.videoId}/maxresdefault.jpg",
                        "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg",
                    )

                    if (highBytes != null) {
                        runCatching { coverFile.writeBytes(highBytes) }
                    }

                    val lowBytes = if (lowUrl == highUrl && highBytes != null) {
                        highBytes
                    } else {
                        fetchBytes(
                            lowUrl,
                            "https://i.ytimg.com/vi/${song.videoId}/mqdefault.jpg",
                        )
                    }

                    if (lowBytes != null) {
                        runCatching { thumbFile.writeBytes(lowBytes) }
                    } else if (highBytes != null) {
                        runCatching { thumbFile.writeBytes(highBytes) }
                    }

                    if (highBytes == null && lowBytes != null && !coverFile.exists()) {
                        runCatching { coverFile.writeBytes(lowBytes) }
                    }

                    val resolvedThumbPath = thumbFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
                    val resolvedCoverPath = coverFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath

                    if (resolvedThumbPath != null || resolvedCoverPath != null || thumbMissing || coverMissing) {
                        val updated = runCatching {
                            libraryRepository.updateLocalCovers(
                                videoId = song.videoId,
                                // The DAO coalesces null values, so an unresolved stale path
                                // must be overwritten with an empty value rather than null.
                                localThumbPath = resolvedThumbPath ?: if (thumbMissing) "" else null,
                                localCoverPath = resolvedCoverPath ?: if (coverMissing) "" else null,
                                thumbnailHigh = highUrl.takeIf { it.isNotBlank() } ?: song.thumbnailHigh,
                            )
                        }.isSuccess

                        val audioFile = song.filePath?.takeIf { it.isNotBlank() }?.let { File(it) }
                        val artwork = highBytes ?: lowBytes
                        if (updated && audioFile != null && audioFile.exists() && artwork != null) {
                            runCatching {
                                tagger.tag(
                                    file = audioFile,
                                    artist = song.artist,
                                    title = song.title,
                                    album = song.albumName,
                                    thumbnailUrl = highUrl.takeIf { it.isNotBlank() },
                                    artworkBytes = artwork,
                                )
                            }
                        }

                        if (updated && (resolvedThumbPath != null || resolvedCoverPath != null)) {
                            repairedThisRun++
                            _repairedCount.update { it + 1 }
                        }
                    }
                }
                if (repairedThisRun > 0) {
                    Log.i(TAG, "repairMissingCovers: $repairedThisRun şarkının kapağı onarıldı")
                }
                repairedThisRun
            } finally {
                _isRepairing.value = false
            }
        }
    }

    private companion object {
        const val TAG = "CoverRepairManager"
    }
}
