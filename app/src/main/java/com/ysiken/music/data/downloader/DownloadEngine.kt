package com.ysiken.music.data.downloader

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.ysiken.music.core.common.safeFileName
import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Download queue engine: max 3 concurrent downloads (the rest wait in queue),
 * live % progress via StateFlow, automatic byte-resume after network loss,
 * silent completion (no system notification spam — state lives in the app).
 */
@Singleton
class DownloadEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val tagger: AudioTagger,
    private val innertubeClient: com.ysiken.music.core.network.InnertubeClient,
    private val cacheManager: com.ysiken.music.core.player.CacheManager,
    private val playerDataSourceFactory: com.ysiken.music.core.player.PlayerDataSourceFactory,
    private val downloadQueueDao: com.ysiken.music.core.database.DownloadQueueDao,
    private val lyricsRepository: com.ysiken.music.data.lyrics.LyricsRepository,
    private val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,
    private val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    private val operationLocks = PerTaskOperationLocks()
    private val parallelism = Semaphore(MAX_CONCURRENT)
    private val globalSegmentLimiter = Semaphore(MAX_CONCURRENT_SEGMENTS)

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    /**
     * Görev J — mini oynatıcı indiriliyor kutusu için türetilmiş kuyruk durumu.
     * Gerçek [_tasks]'tan türetilir (sahte veri yok); [toQueueState] saf türetmedir.
     */
    val queueSnapshot: StateFlow<DownloadQueueState> = _tasks
        .map { it.toQueueState() }
        .stateIn(scope, SharingStarted.Eagerly, DownloadQueueState())

    /**
     * F.22 / B.8 — ağ bekleyen veya yarıda kalan kalıcı kuyruk görevlerinin sayısı.
     */
    val pendingNetworkCount: StateFlow<Int> = downloadQueueDao.allFlow()
        .map { list -> list.count { it.status in setOf("PENDING_NETWORK", "FAILED", "QUEUED") } }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Görev J — Hi-Fi görevlerinin Geri Al restore kaydı (videoId → orijinal track).
     *  Görev doğal bittiğinde (tamamlandı/başarısız) silinir; iptal edilirse kalır.
     *  A7 (rev9): enqueue/cancel/restore farklı IO thread'lerinden eriştiği için
     *  kilitsiz mutableMapOf yerine ConcurrentHashMap. */
    private val hifiTracks = ConcurrentHashMap<String, com.ysiken.music.domain.model.HiFiTrack>()

    /** A9 (rev10) — görev başına köken kaydı (videoId → hat). cancelPending*
     *  kesilen görevin kökenini [PendingDownload.origin]'e taşır; görev terminal
     *  duruma geçince (doğal bitiş / kesilme) kayıt düşülür — harita şişmez. */
    private val taskOrigins = ConcurrentHashMap<String, DownloadOrigin>()

    /** M3 — kesilen indirme görevlerinin thumbnail bilgisini restorePending'e taşır. */
    private val taskThumbnails = ConcurrentHashMap<String, String>()

    var onIdle: (() -> Unit)? = null

    init {
        cleanupOrphanedParts()
        scope.launch {
            connectivityPolicy.allowBackgroundDownload.collect { allowed ->
                if (allowed) {
                    resumePendingQueueTasks()
                }
            }
        }
    }

    private suspend fun resumePendingQueueTasks() {
        val candidates = runCatchingCancellable {
            downloadQueueDao.byStatuses(listOf("PENDING_NETWORK", "FAILED", "QUEUED", "RUNNING"))
        }.getOrDefault(emptyList())
        if (candidates.isEmpty()) return
        var enqueuedAny = false
        for (entity in candidates) {
            if (entity.retryCount >= 5) {
                deletePartFilesFor(entity.videoId)
                continue
            }
            val isAlreadyActive = mutex.withLock {
                jobs.containsKey(entity.videoId) ||
                    _tasks.value.any { it.videoId == entity.videoId && it.status in ACTIVE_STATUSES }
            }
            if (isAlreadyActive) continue
            val registered = runCatchingCancellable { libraryRepository.songById(entity.videoId) }.getOrNull()
            if (registered?.downloaded == true) {
                runCatchingCancellable { downloadQueueDao.delete(entity.videoId) }
                continue
            }
            enqueuePreferringCache(entity.toSong())
            enqueuedAny = true
        }
        if (enqueuedAny) {
            runCatching { DownloadService.start(context) }
        }
    }

    /**
     * Başlangıç temizliği (Startup Cleanup): Önceki oturumdan veya kesintilerden kalan
     * 24 saatten eski yetim `.part` geçici segment dosyalarını temizler; 24 saatten
     * yeni olan `.part.` dosyalarını byte-resume için korur.
     */
    fun cleanupOrphanedParts() {
        performStartupSweep()
    }

    fun performStartupSweep() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                val dir = File(context.cacheDir, "downloads")
                if (dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        if (file.name.endsWith(".part") || file.name.contains(".part.")) {
                            val isRecentPart = file.name.contains(".part.") &&
                                (now - file.lastModified()) < PART_FILE_RETENTION_MS
                            if (!isRecentPart) {
                                file.delete()
                            }
                        }
                    }
                }
                val stagingDir = File(tagger.musicDir, ".staging")
                if (stagingDir.exists() && stagingDir.isDirectory) {
                    stagingDir.listFiles()?.forEach { file ->
                        if (file.isFile && file.name.endsWith(".part")) {
                            if ((now - file.lastModified()) >= PART_FILE_RETENTION_MS) {
                                file.delete()
                            }
                        }
                    }
                }
                val musicDir = tagger.musicDir
                if (musicDir.exists() && musicDir.isDirectory) {
                    musicDir.listFiles()?.forEach { file ->
                        if (file.isFile && (file.name.endsWith(".tmp") || file.name.endsWith(".part"))) {
                            if ((now - file.lastModified()) >= 24 * 60 * 60 * 1000L) {
                                file.delete()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun deletePartFilesFor(videoId: String) {
        runCatching {
            val dir = File(context.cacheDir, "downloads")
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    val name = file.name
                    if (name == "$videoId.part" ||
                        name.startsWith("$videoId.part.") ||
                        name == "$videoId.tmp" ||
                        name.startsWith("$videoId.tmp.") ||
                        (name.startsWith("$videoId.") && (name.endsWith(".tmp") || name.endsWith(".part")))
                    ) {
                        file.delete()
                    }
                }
            }
            val stagingDir = File(tagger.musicDir, ".staging")
            if (stagingDir.exists()) {
                stagingDir.listFiles()?.forEach { file ->
                    val name = file.name
                    if (name == "$videoId.part" ||
                        name.startsWith("$videoId.part.") ||
                        name == "$videoId.tmp" ||
                        name.startsWith("$videoId.tmp.") ||
                        (name.startsWith("$videoId.") && (name.endsWith(".tmp") || name.endsWith(".part")))
                    ) {
                        file.delete()
                    }
                }
            }
            val musicDir = tagger.musicDir
            if (musicDir.exists()) {
                musicDir.listFiles()?.forEach { file ->
                    val name = file.name
                    if (name.startsWith("$videoId.") && (name.endsWith(".tmp") || name.endsWith(".part"))) {
                        file.delete()
                    }
                }
            }
        }
    }

    private suspend fun upsertQueueEntry(song: Song, status: String, origin: String) {
        runCatchingCancellable {
            val existing = downloadQueueDao.byVideoId(song.videoId)
            val now = System.currentTimeMillis()
            downloadQueueDao.upsert(
                com.ysiken.music.core.database.DownloadQueueEntity(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationSec = song.durationSec,
                    thumbnail = song.thumbnail,
                    thumbnailHigh = song.thumbnailHigh,
                    albumName = song.albumName,
                    artistBrowseId = song.artistBrowseId,
                    status = status,
                    origin = origin,
                    retryCount = existing?.retryCount ?: 0,
                    lastError = existing?.lastError,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )
            )
        // WP-09 (sınıf 2): kuyruk kalıcılığı hatası sessiz kalmaz (loglanır);
        // görev akışı eski davranışla sürer, CE helper'da yeniden fırlatılır.
        }.onFailure { android.util.Log.w(TAG, "Kuyruk kaydı yazılamadı: ${song.videoId}", it) }
    }

    private fun com.ysiken.music.core.database.DownloadQueueEntity.toSong(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
    )

    /**
     * B.8 — "Bağlanınca İndir": Çevrimdışıyken dokunulan veya indirilen şarkıları
     * kalıcı kuyruk tablosuna `PENDING_NETWORK` olarak yazar; arka plan indirme
     * şu an zaten serbestse doğrudan [enqueuePreferringCache] başlatır.
     */
    fun enqueueWhenConnected(song: Song) {
        scope.launch {
            if (connectivityPolicy.allowBackgroundDownloadNow()) {
                enqueuePreferringCache(song)
            } else {
                upsertQueueEntry(song, status = "PENDING_NETWORK", origin = DownloadOrigin.NETWORK.name)
            }
        }
    }

    suspend fun enqueue(request: DownloadRequest) {
        val song = request.song
        operationLocks.withLock(song.videoId) taskLock@ {
            upsertQueueEntry(song, status = "QUEUED", origin = DownloadOrigin.NETWORK.name)
            mutex.withLock queueLock@ {
                val existing = _tasks.value.firstOrNull { it.videoId == song.videoId }
                if (existing != null && existing.status in ACTIVE_STATUSES) return@taskLock
                if (jobs.containsKey(song.videoId)) return@taskLock

                _tasks.update { list ->
                    list.filterNot { it.videoId == song.videoId } +
                        DownloadTask(
                            videoId = song.videoId,
                            title = song.title,
                            artist = song.artist,
                            status = DownloadStatus.QUEUED,
                        )
                }
                taskOrigins[song.videoId] = DownloadOrigin.NETWORK
                val thumb = request.thumbnailUrl.ifBlank { song.thumbnail }
                if (thumb.isNotBlank()) taskThumbnails[song.videoId] = thumb
                jobs[song.videoId] = scope.launch {
                    parallelism.withPermit { download(song) }
                    mutex.withLock {
                        jobs.remove(song.videoId)
                        taskOrigins.remove(song.videoId)
                        taskThumbnails.remove(song.videoId)
                        if (jobs.isEmpty()) onIdle?.invoke()
                    }
                }
            }
        }
    }

    /**
     * REV11 D — indirme tetikleyicilerinin TEK gövdesi (tekil İndir / playlist
     * oto-indirme / toplu seçim indirme / satır ve kuyruk indirmeleri: hepsi
     * DownloadService → BURADAN geçer). Görev öncesi TAM-cache kontrolü:
     * şarkı önbellekte TAMSA [enqueueFromCache] hattına yönlendirilir
     * ("Kalıcı Kaydet" deseni — CacheDataSource okuması, AĞ IO YOK);
     * kısmi/eksik cache'te turbo AĞ hattı ([enqueue]) çalışır. Karar saf:
     * [enqueueRouteFor]; tam-cache ölçütü [com.ysiken.music.core.player.isFullyCachedDecision].
     */
    fun enqueuePreferringCache(song: Song) {
        scope.launch {
            val downloadQuality = settingsRepository.settings.value.downloadAudioQuality
            val cacheHit = runCatching { cacheManager.isFullyCached(song.videoId, quality = downloadQuality) }
                .getOrDefault(false)
            android.util.Log.i(
                TAG,
                "enqueuePreferringCache: ${song.videoId} cacheHit=$cacheHit quality=$downloadQuality (${song.title})",
            )
            when (enqueueRouteFor(cacheHit)) {
                EnqueueRoute.CACHE -> enqueueFromCache(song)
                EnqueueRoute.NETWORK -> enqueue(DownloadRequest(song))
            }
        }
    }

    /**
     * L-rapor §2 Alternatif C — cache'ten kalıcı kaydet: stream sırasında
     * ısınmış cache'teki şarkıyı İndirilenler'e bağlar. Paralel-OkHttp yerine
     * TEK CacheDataSource okuması (ymusic://<id> → çözümleme + key=videoId):
     * cache ısıtılmışsa ağ kullanılmaz, kısmi cache eksik baytları otomatik
     * tamamlar; devamı [tagAndRegister] ile turbo hattınkiyle birebir aynıdır.
     * Çift kayıt guard'ı: zaten indirilmiş / aktif görev varsa yok sayılır.
     */
    fun enqueueFromCache(song: Song) {
        scope.launch {
            operationLocks.withLock(song.videoId) taskLock@ {
                val registered = runCatchingCancellable { libraryRepository.songById(song.videoId) }.getOrNull()
                if (registered?.downloaded == true) {
                    runCatchingCancellable { downloadQueueDao.delete(song.videoId) }
                    return@taskLock
                }
                upsertQueueEntry(song, status = "QUEUED", origin = DownloadOrigin.CACHE.name)
                mutex.withLock queueLock@ {
                    val existing = _tasks.value.firstOrNull { it.videoId == song.videoId }
                    if (existing != null && existing.status in ACTIVE_STATUSES) return@queueLock
                    if (jobs.containsKey(song.videoId)) return@queueLock

                    _tasks.update { list ->
                        list.filterNot { it.videoId == song.videoId } +
                            DownloadTask(
                                videoId = song.videoId,
                                title = song.title,
                                artist = song.artist,
                                status = DownloadStatus.QUEUED,
                            )
                    }
                    taskOrigins[song.videoId] = DownloadOrigin.CACHE
                    if (song.thumbnail.isNotBlank()) taskThumbnails[song.videoId] = song.thumbnail
                    jobs[song.videoId] = scope.launch {
                        parallelism.withPermit { downloadFromCache(song) }
                        mutex.withLock {
                            jobs.remove(song.videoId)
                            taskOrigins.remove(song.videoId)
                            taskThumbnails.remove(song.videoId)
                            if (jobs.isEmpty()) onIdle?.invoke()
                        }
                    }
                }
            }
        }
    }

    fun cancel(videoId: String) {
        scope.launch { cancelTask(videoId) }
    }

    /**
     * Görev J — TÜM indirmeleri keser: bekleyen (QUEUED) + aktif (RUNNING) her görev.
     * Kesilen görevleri döndürür ki mini oynatıcı kutusunun 1 sn'lik "Geri Al"
     * penceresi [restorePending] ile kuyruğu geri kurabilsin.
     *
     * Aktif indirme Job.cancel() ile kesilir (mevcut [cancel] deseni); yarı inen
     * dosya temizliği mevcut catch bloklarının mevcut davranışıdır (turbo hattı:
     * .part segmentleri, cache hattı: kopyalanmamış hedef dosya).
     */
    suspend fun cancelPendingAll(): List<PendingDownload> {
        val ids = mutex.withLock {
            _tasks.value.filter { it.status in ACTIVE_STATUSES }.map { it.videoId }
        }
        val removed = ids.mapNotNull { cancelTask(it) }
        if (removed.isNotEmpty()) {
            android.util.Log.i(TAG, "cancelPendingAll: ${removed.size} görev kesildi")
        }
        return removed
    }

    /**
     * Görev P — yalnız VERİLEN videoId kümesine ait bekleyen (QUEUED) + aktif
     * (RUNNING) görevleri keser: playlist detayındaki çember-çarpı durdurma
     * tuşu bu playlistin videoId'leriyle çağırır. [cancelPendingAll] deseninin
     * filtreli hali — mutex içinde çalışır, DİĞER görevlere (başka playlistin
     * ya da tekil indirmenin) dokunmaz; COMPLETED görevler zaten kapsam dışıdır,
     * yani İNDİRİLENLER SİLİNMEZ. Kesilenler döndürülür ki çağıran isterse
     * [restorePending] ile geri kurabilsin.
     */
    suspend fun cancelPendingFor(videoIds: Set<String>): List<PendingDownload> {
        if (videoIds.isEmpty()) return emptyList()
        val ids = mutex.withLock {
            _tasks.value
                .filter { it.videoId in videoIds && it.status in ACTIVE_STATUSES }
                .map { it.videoId }
        }
        val removed = ids.mapNotNull { cancelTask(it) }
        if (removed.isNotEmpty()) {
            android.util.Log.i(TAG, "cancelPendingFor: ${removed.size} görev kesildi")
        }
        return removed
    }

    private suspend fun cancelTask(videoId: String): PendingDownload? =
        operationLocks.withLock(videoId) taskLock@ {
            // Keep re-enqueues out until the cancelled job and its cleanup are finished.
            val activeAndJob = mutex.withLock queueLock@ {
                val active = _tasks.value.firstOrNull {
                    it.videoId == videoId && it.status in ACTIVE_STATUSES
                } ?: return@queueLock null
                val activeJob = jobs.remove(videoId)
                activeJob?.cancel()
                _tasks.update { list ->
                    list.map {
                        if (it.videoId == videoId && it.status in ACTIVE_STATUSES) {
                            it.copy(status = DownloadStatus.CANCELLED)
                        } else it
                    }.pruneTerminalIfIdle()
                }
                if (jobs.isEmpty()) onIdle?.invoke()
                active to activeJob
            } ?: return@taskLock null
            val (task, job) = activeAndJob
            job?.cancelAndJoin()
            val origin = taskOrigins.remove(videoId) ?: DownloadOrigin.NETWORK
            val thumbnail = taskThumbnails.remove(videoId).orEmpty()
            deletePartFilesFor(videoId)
            runCatchingCancellable { downloadQueueDao.delete(videoId) }
            PendingDownload(task.videoId, task.title, task.artist, origin, thumbnail)
        }

    /**
     * Görev J — Geri Al: [cancelPendingAll] ile kesilen görevleri kuyruğa geri ekler.
     * YouTube hattı turbo indirmeyle yeniden kurulur; Hi-Fi görevi için kayıtlı
     * [hifiTracks] varsa orijinal [enqueueHiFi] hattı kullanılır. Halihazırda aktif
     * görev varsa enqueue guard'ları zaten yok sayar.
     * A9 (rev10): CACHE kökenli görev artık AĞ hattına değil [enqueueFromCache]
     * cache hattına döner — cache ısıtılmışsa restore 0 ağ ile tamamlanır ve
     * "Kalıcı Kaydet" niyeti korunur (karar: [restoreRouteFor], test kontratlı).
     */
    fun restorePending(items: List<PendingDownload>) {
        if (items.isEmpty()) return
        scope.launch {
            items.forEach { item ->
                val hifiTrack = hifiTracks[item.videoId]
                val song = Song(
                    videoId = item.videoId,
                    title = item.title,
                    artist = item.artist,
                    thumbnail = item.thumbnail,
                )
                when (restoreRouteFor(item, hasHifiRecord = hifiTrack != null)) {
                    RestoreRoute.HIFI -> enqueueHiFi(requireNotNull(hifiTrack))
                    RestoreRoute.CACHE -> enqueueFromCache(song)
                    RestoreRoute.NETWORK -> enqueue(DownloadRequest(song))
                }
            }
            android.util.Log.i(TAG, "restorePending: ${items.size} görev kuyruğa geri eklendi")
        }
    }

    /**
     * Universal Hi-Fi track download: downloads FLAC, 320k MP3, or WAV from
     * Archive.org or VKontakte into the music directory
     * and registers it with the local library.
     */
    fun enqueueHiFi(track: com.ysiken.music.domain.model.HiFiTrack) {
        val taskId = track.id
        hifiTracks[taskId] = track // Görev J: Geri Al restore kaydı
        scope.launch {
            operationLocks.withLock(taskId) taskLock@ {
                mutex.withLock queueLock@ {
                    if (_tasks.value.any { it.videoId == taskId && it.status in ACTIVE_STATUSES }) return@queueLock
                    if (jobs.containsKey(taskId)) return@queueLock
                    _tasks.update { list ->
                        list.filterNot { it.videoId == taskId } + DownloadTask(
                            videoId = taskId,
                            title = track.title,
                            artist = track.artist,
                            status = DownloadStatus.QUEUED,
                        )
                    }
                    jobs[taskId] = scope.launch {
                        parallelism.withPermit { downloadHiFiTrack(taskId, track) }
                        // Görev doğal bitti (tamamlandı/başarısız) → restore kaydını düşür.
                        hifiTracks.remove(taskId)
                        mutex.withLock {
                            jobs.remove(taskId)
                            if (jobs.isEmpty()) onIdle?.invoke()
                        }
                    }
                }
            }
        }
    }

    private suspend fun downloadHiFiTrack(
        taskId: String,
        track: com.ysiken.music.domain.model.HiFiTrack,
    ) = withContext(Dispatchers.IO) {
        update(taskId) { it.copy(status = DownloadStatus.RUNNING) }
        val stagingDir = java.io.File(tagger.musicDir, ".staging").apply { mkdirs() }
        val stagingFile = java.io.File(stagingDir, "$taskId.part")
        try {
            val freeTarget = tagger.musicDir.usableSpace
            val freeCache = context.cacheDir.usableSpace
            if (freeTarget < 20 * 1024 * 1024L || freeCache < 20 * 1024 * 1024L) {
                throw java.io.IOException("Yetersiz depolama alanı (ENOSPC): Hi-Fi indirme için en az 20 MB gerekli")
            }
            val artist = track.artist.ifBlank { track.source.displayName }
            val ext = track.format.ifBlank { "flac" }.lowercase()

            val written = downloadHttpFile(track.downloadUrl, stagingFile, taskId, track.extraHeaders)
            val target = java.io.File(
                tagger.musicDir,
                "${com.ysiken.music.core.common.safeFileName(artist)} - ${com.ysiken.music.core.common.safeFileName(track.title)}.$ext",
            )
            moveFileAtomically(stagingFile, target)
            val embeddedArtwork = runCatching { tagger.extractEmbeddedArtwork(target) }.getOrNull()
            val coversDir = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }
            val coverStem = tagger.safeCoverStem(taskId)
            val thumbFile = File(coversDir, "${coverStem}_thumb.jpg")
            val coverFile = File(coversDir, "${coverStem}_cover.jpg")
            if (embeddedArtwork != null && embeddedArtwork.isNotEmpty()) {
                runCatching { thumbFile.writeBytes(embeddedArtwork) }
                runCatching { coverFile.writeBytes(embeddedArtwork) }
            }
            runCatchingCancellable {
                tagger.tag(
                    file = target,
                    artist = artist,
                    title = track.title,
                    album = track.album.takeIf { it.isNotBlank() },
                    thumbnailUrl = null,
                    artworkBytes = null,
                )
            // WP-09 (sınıf 1+2): CE helper'da fırlatılır; diğer etiket hataları
            // dosyayı bozmadan loglanıp eski akışla kayıt yapılır.
            }.onFailure { android.util.Log.w(TAG, "Hi-Fi etiketleme başarısız (dosya korunarak kayıt sürer): ${track.title}", it) }

            val localThumbPath = thumbFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
            val localCoverPath = coverFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
            val resolvedThumbUri = thumbFile.takeIf { it.exists() && it.length() > 0L }
                ?.let { Uri.fromFile(it).toString() }
                .orEmpty()

            libraryRepository.addDownloaded(
                song = Song(
                    videoId = taskId,
                    title = track.title,
                    artist = artist,
                    durationSec = track.durationSec,
                    thumbnail = resolvedThumbUri,
                    localThumbPath = localThumbPath,
                    localCoverPath = localCoverPath,
                    albumName = track.album.takeIf { it.isNotBlank() },
                ),
                filePath = target.absolutePath,
                sizeBytes = target.length(),
                localThumbPath = localThumbPath,
                localCoverPath = localCoverPath,
            )
            update(taskId) { it.copy(status = DownloadStatus.COMPLETED, progress = 100) }
            android.util.Log.i(TAG, "Hi-Fi download finished: ${target.name} (${target.length()} bytes)")
        } catch (t: Throwable) {
            if (stagingFile.exists()) {
                runCatching { stagingFile.delete() }
            }
            if (t is kotlinx.coroutines.CancellationException) {
                // A1 (rev9): kanıt logu — IO döngüsü gerçekten kesildi.
                android.util.Log.i(TAG, "Hi-Fi indirme iptal edildi (ağ IO'su durduruldu): ${track.title}")
                throw t
            }
            android.util.Log.e(TAG, "Hi-Fi download failed: ${track.title}", t)
            update(taskId) { it.copy(status = DownloadStatus.FAILED, error = t.message ?: "Bilinmeyen hata") }
        } finally {
            if (stagingFile.exists()) {
                runCatching { stagingFile.delete() }
            }
        }
    }

    private suspend fun downloadHttpFile(
        url: String,
        target: File,
        taskId: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Long = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val existingBytes = if (target.exists()) target.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        val req = reqBuilder.build()
        downloadClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) throw IOException("HTTP ${resp.code}")
            // Yanıt gerçek bir ses dosyası olmalı: HTML/JSON sayfaları (t.me gibi
            // web bağlantıları) kütüphaneye "çalınmayan şarkı" olarak girmesin.
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val looksLikeFile = contentType.startsWith("audio/") ||
                contentType.startsWith("application/ogg") ||
                contentType.startsWith("application/octet-stream") ||
                contentType.startsWith("application/x-flac") ||
                contentType.startsWith("video/") ||
                contentType.isBlank()
            if (!looksLikeFile) {
                throw IOException("Kaynak indirilebilir bir ses dosyası değil ($contentType)")
            }
            val isPartial = resp.code == 206
            val shouldAppend = isPartial && existingBytes > 0L
            val body = resp.body ?: throw IOException("Boş yanıt")
            val total = if (isPartial) {
                resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: (existingBytes + body.contentLength())
            } else {
                body.contentLength()
            }
            var written = if (shouldAppend) existingBytes else 0L
            var lastReport = written
            java.io.BufferedOutputStream(FileOutputStream(target, shouldAppend), SEGMENT_BUFFER_SIZE).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(SEGMENT_BUFFER_SIZE)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        // A1 (rev9): blocking OkHttp okuması kooperatif değildi —
                        // Job.cancel dosya bitene dek işe yaramıyordu. Her chunk'ta
                        // iptal sorgulanır; "Durdur" ağ IO'sunu optimize granüllükte keser.
                        ensureActive()
                        out.write(buf, 0, read)
                        written += read
                        if (total > 0 && written - lastReport > 512 * 1024) {
                            lastReport = written
                            update(taskId) {
                                it.copy(
                                    totalBytes = total,
                                    downloadedBytes = written,
                                    progress = ((written * 100) / total).toInt().coerceIn(0, 100),
                                )
                            }
                        }
                    }
                    out.flush()
                }
            }
            if (total > 0L) {
                check(written == total) { "Eksik HTTP indirmesi: $written / $total bayt" }
            }
            written
        }
    }

    private val downloadClient: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .connectionPool(okhttp3.ConnectionPool(16, 2, java.util.concurrent.TimeUnit.MINUTES))
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        })
        .addInterceptor(com.ysiken.music.core.network.OfflineGateInterceptor { connectivityPolicy.isOfflineNow() })
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    fun clearFinished() {
        _tasks.update { list -> list.filter { it.status in ACTIVE_STATUSES } }
    }

    private suspend fun markQueueFailed(videoId: String, error: String?) {
        runCatchingCancellable {
            val existing = downloadQueueDao.byVideoId(videoId)
            val retryCount = existing?.retryCount ?: 0
            val newRetryCount = retryCount + 1
            downloadQueueDao.updateStatus(
                videoId = videoId,
                status = "FAILED",
                error = error,
                retryCount = newRetryCount,
            )
            if (newRetryCount >= 5) {
                deletePartFilesFor(videoId)
            }
        }
    }

    private suspend fun download(song: Song) = withContext(Dispatchers.IO) {
        update(song.videoId) { it.copy(status = DownloadStatus.RUNNING) }
        val downloadDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val partFiles = mutableListOf<File>()
        var finalFile: File? = null
        var mergeStarted = false
        try {
            val downloadQuality = settingsRepository.settings.value.downloadAudioQuality
            android.util.Log.i(TAG, "Starting turbo multi-stream download: ${song.title} (${song.videoId}) [quality=$downloadQuality]")
            val stream = musicRepository.resolveStream(song.videoId, audioQuality = downloadQuality).getOrThrow()
            if (!stream.isM4a) error("M4A akışı bulunamadı")

            var total = stream.contentLength
            if (total <= 0L) {
                val headReq = Request.Builder()
                    .url(stream.url)
                    .header("User-Agent", USER_AGENT)
                    .header("Range", "bytes=0-1")
                    .build()
                downloadClient.newCall(headReq).execute().use { resp ->
                    total = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                        ?: resp.header("Content-Length")?.toLongOrNull() ?: 0L
                }
            }
            if (total <= 0L) error("Dosya boyutu belirlenemedi")

            // Disk dolması (ENOSPC) ön kontrolü: cacheDir ve hedef klasör alan kontrolü
            val freeCache = context.cacheDir.usableSpace
            val freeTarget = tagger.musicDir.usableSpace
            val required = total + (10 * 1024 * 1024L) // Boyut + 10 MB güvenlik payı
            if (freeCache < required || freeTarget < required) {
                throw java.io.IOException("Yetersiz depolama alanı (ENOSPC): Gerekli ~$required bayt, Boş: cache=$freeCache, hedef=$freeTarget")
            }

            var numStreams = when {
                com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice -> {
                    if (total > 4 * 1024 * 1024) 2 else 1
                }
                total > 8 * 1024 * 1024 -> 3
                total > 2 * 1024 * 1024 -> 2
                else -> 2
            }
            if (numStreams > 1) {
                val probeResponseCode = runCatching {
                    val probe = Request.Builder()
                        .url(stream.url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept-Encoding", "identity")
                        .header("Range", "bytes=0-0")
                        .build()
                    downloadClient.newCall(probe).execute().use { response ->
                        response.code
                    }
                }.getOrNull()
                val rangeAwareStreams = streamCountForRangeSupport(numStreams, probeResponseCode)
                if (rangeAwareStreams != numStreams) {
                    android.util.Log.i(TAG, "Range unavailable; using a single download stream")
                    numStreams = rangeAwareStreams
                }
            }
            val cfgFile = File(downloadDir, "${song.videoId}.part.cfg")
            val existingPartFiles = downloadDir.listFiles()?.filter {
                it.name.startsWith("${song.videoId}.part.") && it.name != "${song.videoId}.part.cfg"
            } ?: emptyList()
            val existingIndices = existingPartFiles.mapNotNull { it.name.substringAfterLast("part.").toIntOrNull() }
            val savedConfig = if (cfgFile.exists()) runCatching { cfgFile.readText().trim() }.getOrNull() else null

            if (shouldInvalidatePartFiles(numStreams, total, savedConfig, existingIndices)) {
                existingPartFiles.forEach { runCatching { it.delete() } }
                runCatching { cfgFile.delete() }
            }
            if (!cfgFile.exists()) {
                runCatching { cfgFile.writeText(formatPartConfig(numStreams, total)) }
            }
            partFiles.add(cfgFile)
            val partSize = total / numStreams
            val downloadedBytes = java.util.concurrent.atomic.AtomicLongArray(numStreams)
            for (i in 0 until numStreams) {
                val segStart = i * partSize
                val segEnd = if (i == numStreams - 1) total - 1 else (i + 1) * partSize - 1
                val segFile = File(downloadDir, "${song.videoId}.part.$i")
                val existingBytes = if (segFile.exists()) segFile.length().coerceIn(0L, segEnd - segStart + 1) else 0L
                downloadedBytes.set(i, existingBytes)
            }

            var lastReported = -1
            var lastReportTime = 0L
            fun reportProgress(force: Boolean = false) {
                var sum = 0L
                for (i in 0 until numStreams) sum += downloadedBytes.get(i)
                val percent = progressOf(sum, total)
                val now = System.currentTimeMillis()
                if (force || (percent != lastReported && now - lastReportTime >= 50)) {
                    lastReported = percent
                    lastReportTime = now
                    update(song.videoId) {
                        it.copy(totalBytes = total, downloadedBytes = sum, progress = percent)
                    }
                }
            }

            reportProgress(force = true)

            suspend fun runSegmentDownloads(streamsCount: Int) {
                val segmentPartSize = total / streamsCount
                coroutineScope {
                    val jobs = (0 until streamsCount).map { i ->
                        val segStart = i * segmentPartSize
                        val segEnd = if (i == streamsCount - 1) total - 1 else (i + 1) * segmentPartSize - 1
                        val segFile = File(downloadDir, "${song.videoId}.part.$i")
                        partFiles.add(segFile)

                        async(Dispatchers.IO) {
                            globalSegmentLimiter.withPermit {
                                downloadSegment(
                                    url = stream.url,
                                    targetFile = segFile,
                                    startByte = segStart,
                                    endByte = segEnd,
                                    numStreams = streamsCount,
                                    onProgress = { bytesInSegment ->
                                        if (i < downloadedBytes.length()) {
                                            downloadedBytes.set(i, bytesInSegment)
                                        }
                                        reportProgress()
                                    },
                                )
                            }
                        }
                    }
                    jobs.awaitAll()
                }
            }

            // Run segment streams bounded by global segment limiter; fallback to 1 stream if Range not honored
            try {
                runSegmentDownloads(numStreams)
            } catch (e: IOException) {
                if (numStreams > 1 && e.message?.contains("Range not honored") == true) {
                    android.util.Log.w(TAG, "Server returned HTTP 200 on multi-stream segment; falling back to single stream")
                    for (i in 0 until numStreams) {
                        runCatching { File(downloadDir, "${song.videoId}.part.$i").delete() }
                    }
                    numStreams = 1
                    downloadedBytes.set(0, 0L)
                    runCatching { cfgFile.writeText(formatPartConfig(1, total)) }
                    runSegmentDownloads(1)
                } else {
                    throw e
                }
            }

            reportProgress(force = true)
            android.util.Log.i(TAG, "All $numStreams streams completed. Merging segments...")

            val actualArtist = when {
                song.artist.isNotBlank() && !song.artist.all { c -> c.isDigit() || c == ':' || c == '.' || c == '•' || c.isWhitespace() } && song.artist !in setOf("Şarkı", "Song", "Video") -> song.artist
                stream.author.isNotBlank() -> stream.author
                else -> song.artist.ifBlank { "Bilinmeyen Sanatçı" }
            }
            val actualTitle = song.title.ifBlank { stream.title }
            val actualThumb = song.thumbnail.ifBlank { stream.thumbnailUrl }

            // REV9 B5 (D-raporu K6): mevcut dosya SESSİZCE SİLİNMEZ. Hedef ad
            // videoId İÇERMEZ — aynı "Sanatçı - Başlık" adını paylaşan başka
            // videoId'nin dosyası ortaktır; eski `if (exists) delete()` o
            // kopyanın offline dosyasını öldürüyordu. Hi-Fi hattının "(2)"
            // soneki deseni buraya da uygulanır: mevcut dosya KORUNUR, yeni
            // kopya "(n)" sonekiyle iner ve DB yeni kopyaya işaretlenir.
            val baseFile = tagger.targetFile(actualArtist, actualTitle)
            baseFile.parentFile?.mkdirs()
            var resolvedTarget = baseFile
            var copyIndex = 2
            while (resolvedTarget.exists()) {
                resolvedTarget = File(
                    baseFile.parentFile,
                    baseFile.nameWithoutExtension + " ($copyIndex)." + baseFile.extension,
                )
                copyIndex++
            }
            finalFile = resolvedTarget

            // Atomik merge: segmentler geçici dosyaya kopyalanır, boyut
            // doğrulandıktan sonra hedefe yayınlanır; segment/cfg silme işi
            // yalnız yayın sonrasında yapılır (hata/iptalde resume korunur).
            mergeStarted = true
            mergeSegmentsAtomically(
                segments = (0 until numStreams).map { i -> File(downloadDir, "${song.videoId}.part.$i") },
                target = resolvedTarget,
                expectedTotalBytes = total,
                configFile = cfgFile,
            )

            android.util.Log.i(TAG, "Merged file (${resolvedTarget.length()} bytes). Tagging with HD artwork...")
            tagAndRegister(song, actualArtist, actualTitle, actualThumb, resolvedTarget)
        } catch (t: Throwable) {
            // Merge başladıysa part dosyalarını burada silme: mergeSegmentsAtomically
            // hata/iptalde segmentleri korur (resume); açık kullanıcı iptalinde
            // cancelTask zaten deletePartFilesFor çağırır.
            if (!mergeStarted && shouldDeletePartFilesOnFailure(t)) {
                partFiles.forEach { runCatching { it.delete() } }
            }
            // Merge başladıysa nihai dosyayı da silme: mergeSegmentsAtomically
            // hata/iptalde geçici (.merge.tmp) dosyayı siler ve hedefi
            // yayınlamaz (yayınlanmadıysa hedef zaten yoktur); yayın sonrası
            // (örn. tagAndRegister) hata verirse yayınlanmış dosya değerlidir
            // ve korunmalıdır — aksi halde başarıyla yayınlanan dosya silinir.
            if (!mergeStarted) {
                runCatching { if (finalFile?.exists() == true) finalFile?.delete() }
            }
            if (t is kotlinx.coroutines.CancellationException) {
                // A1 (rev9): kanıt logu — segment IO döngüsü gerçekten kesildi.
                android.util.Log.i(TAG, "İndirme iptal edildi (ağ IO'su durduruldu): ${song.title} (${song.videoId})")
                throw t
            }
            android.util.Log.e(TAG, "Download failed for ${song.title} (${song.videoId})", t)
            markQueueFailed(song.videoId, t.message)
            update(song.videoId) { it.copy(status = DownloadStatus.FAILED, error = t.message ?: "Bilinmeyen hata") }
        }
    }

    /**
     * İndirme ortak kuyruğu (turbo ve cache'ten-kaydet hatları): kapaklar +
     * AudioTagger + kütüphaneye kayıt (addDownloaded) + söz önbellekleme + cache purge.
     * L-rapor bulgu 1: kayıt tamamlandıktan sonra aynı videoId'nin cache
     * kopyası silinir — çift saklama kapanır. Room şeması DEĞİŞMEZ
     * (addDownloaded mevcut kayıt yoludur).
     */
    private suspend fun tagAndRegister(
        song: Song,
        actualArtist: String,
        actualTitle: String,
        actualThumb: String,
        finalFile: File,
    ) {
        val coversDir = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }
        val coverStem = tagger.safeCoverStem(song.videoId)
        val thumbFile = File(coversDir, "${coverStem}_thumb.jpg")
        val coverFile = File(coversDir, "${coverStem}_cover.jpg")

        val highUrl = com.ysiken.music.core.network.parser.highResThumbnail(actualThumb)
        val lowUrl = com.ysiken.music.core.network.parser.lowResThumbnail(actualThumb)
        val isYt = CoverRepairManager.isYouTubeVideoId(song.videoId)

        // Canonical i.ytimg.com/vi/<id>/ URLs always exist for any video, so they
        // serve as a bulletproof fallback when the parsed thumbnail URL 404s.
        suspend fun fetchBytes(vararg urls: String): ByteArray? {
            for (url in urls) {
                if (url.isBlank()) continue
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                // WP-09 (sınıf 1): CE yutulursa iptal edilmiş indirme kapak sonrası
                // kayda devam ederdi; diğer ağ hatalarında sonraki URL denenir.
                runCatchingCancellable { return innertubeClient.getBytes(url).takeIf { it.isNotEmpty() } }
            }
            return null
        }

        val fetchedHigh = if (isYt) {
            fetchBytes(
                highUrl,
                "https://i.ytimg.com/vi/${song.videoId}/maxresdefault.jpg",
                "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg",
            )
        } else {
            fetchBytes(highUrl)
        }

        val fetchedLow = if (lowUrl == highUrl) {
            fetchedHigh
        } else if (isYt) {
            fetchBytes(
                lowUrl,
                "https://i.ytimg.com/vi/${song.videoId}/mqdefault.jpg",
            )
        } else {
            fetchBytes(lowUrl)
        }

        val embeddedFallback = if (fetchedHigh == null && fetchedLow == null) {
            runCatching { tagger.extractEmbeddedArtwork(finalFile) }.getOrNull()
        } else null

        val highBytes = fetchedHigh ?: embeddedFallback
        val lowBytes = fetchedLow ?: highBytes

        if (highBytes != null) {
            runCatching { coverFile.writeBytes(highBytes) }
        }

        if (lowBytes != null) {
            runCatching { thumbFile.writeBytes(lowBytes) }
        }

        try {
            tagger.tag(
                file = finalFile,
                artist = actualArtist,
                title = actualTitle,
                album = song.albumName,
                thumbnailUrl = highUrl.takeIf { it.isNotBlank() },
                artworkBytes = highBytes,
            )

            val finalSong = song.copy(
                artist = actualArtist,
                title = actualTitle,
                thumbnail = lowUrl,
                thumbnailHigh = highUrl,
                localThumbPath = thumbFile.takeIf { it.exists() && it.isFile && it.length() > 0L }?.absolutePath,
                localCoverPath = coverFile.takeIf { it.exists() && it.isFile && it.length() > 0L }?.absolutePath,
            )
            libraryRepository.addDownloaded(
                song = finalSong,
                filePath = finalFile.absolutePath,
                sizeBytes = finalFile.length(),
                localThumbPath = finalSong.localThumbPath,
                localCoverPath = finalSong.localCoverPath,
            )
            // C.10: İndirmede kalıcı senkronize söz kaydı (hata olursa indirmeyi bozmaz).
            // WP-09 (sınıf 1): söz önbelleği opsiyonel kalır; CE yutulmaz.
            runCatchingCancellable {
                lyricsRepository.prefetchAndSave(song.videoId, actualTitle, actualArtist, song.durationSec)
            }
            // Kayıt tamam → cache kopyasını süpür (çift saklama biter; L-rapor §1.3).
            cacheManager.purge(song.videoId)
            runCatchingCancellable { downloadQueueDao.delete(song.videoId) }
            update(song.videoId) { it.copy(status = DownloadStatus.COMPLETED, progress = 100) }
            android.util.Log.i(TAG, "Download finished successfully: ${finalSong.title} (audio: ${finalFile.length()}B, thumb: ${thumbFile.length()}B, cover: ${coverFile.length()}B)")
        } catch (t: Throwable) {
            runCatching { if (thumbFile.exists()) thumbFile.delete() }
            runCatching { if (coverFile.exists()) coverFile.delete() }
            throw t
        }
    }

    /**
     * Cache'ten kalıcı kaydetme hattı (L-rapor §2 Alternatif C): DataSpec
     * (key=videoId) read-to-end — cache ısıtılmışsa 0 ağ, kısmi cache eksik
     * baytları CacheDataSource'tan (PlayerDataSourceFactory.create() hattı,
     * ymusic:// çözümlemeli) otomatik tamamlar. Sonrasında turbo hattınkiyle
     * birebir aynı tag+kapak+addDownloaded+purge zinciri çalışır.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun downloadFromCache(song: Song) = withContext(Dispatchers.IO) {
        update(song.videoId) { it.copy(status = DownloadStatus.RUNNING) }
        val artist = song.artist.ifBlank { "Bilinmeyen Sanatçı" }
        val title = song.title.ifBlank { song.videoId }
        val stagingDir = File(tagger.musicDir, ".staging").apply { mkdirs() }
        val stagingFile = File(stagingDir, "${song.videoId}.cache.part")
        if (stagingFile.exists()) {
            runCatching { stagingFile.delete() }
        }
        var finalFile: File? = null
        var source: DataSource? = null
        try {
            android.util.Log.i(TAG, "Cache-fed download starting: ${song.title} (${song.videoId})")
            val src: DataSource = playerDataSourceFactory.create().createDataSource()
            source = src
            val downloadQuality = settingsRepository.settings.value.downloadAudioQuality
            val dataSpec = DataSpec.Builder()
                .setUri(Uri.parse("ymusic://${song.videoId}?q=$downloadQuality"))
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
            // open() kalan uzunluğu döndürür: cache metadata clen'i (exo_len)
            // tutuyorsa tam boyut ağa hiç çıkmadan bilinir.
            val opened = src.open(dataSpec)
            val total = if (opened > 0) opened else 0L

            var written = 0L
            var lastReported = -1
            var lastReportTime = 0L
            fun reportProgress(force: Boolean = false) {
                val percent = progressOf(written, total)
                val now = System.currentTimeMillis()
                if (force || (percent != lastReported && now - lastReportTime >= 50)) {
                    lastReported = percent
                    lastReportTime = now
                    update(song.videoId) {
                        it.copy(totalBytes = total, downloadedBytes = written, progress = percent)
                    }
                }
            }
            reportProgress(force = true)

            stagingFile.parentFile?.mkdirs()
            written = copyToFileCancellable(
                target = stagingFile,
                bufferSize = 64 * 1024,
                readChunk = { buffer -> src.read(buffer, 0, buffer.size) },
                onProgress = { copiedBytes ->
                    written = copiedBytes
                    reportProgress()
                },
            )
            currentCoroutineContext().ensureActive()
            check(written > 0L) { "Cache okuması veri üretmedi" }
            if (total > 0L) {
                check(written == total) { "Eksik önbellek okuması: $written / $total bayt" }
            }
            check(written >= MIN_VALID_AUDIO_BYTES || (total in 1L..MIN_VALID_AUDIO_BYTES && written == total)) {
                "Yarım veya geçersiz önbellek dosyası: $written bayt (toplam=$total)"
            }
            val resolvedTarget = resolveCacheTargetFromStaging(
                tagger = tagger,
                stagingFile = stagingFile,
                artist = artist,
                title = title,
            )
            finalFile = resolvedTarget
            resolvedTarget.parentFile?.mkdirs()
            moveFileAtomically(stagingFile, resolvedTarget)
            reportProgress(force = true)

            tagAndRegister(
                song = song,
                actualArtist = artist,
                actualTitle = title,
                actualThumb = song.thumbnail,
                finalFile = resolvedTarget,
            )
            android.util.Log.i(TAG, "Cache-fed download finished: $title (${written}B, ${resolvedTarget.extension})")
        } catch (t: Throwable) {
            runCatching { if (stagingFile.exists()) stagingFile.delete() }
            runCatching { if (finalFile?.exists() == true) finalFile?.delete() }
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.e(TAG, "Cache-fed download failed for ${song.title} (${song.videoId})", t)
            markQueueFailed(song.videoId, t.message)
            update(song.videoId) { it.copy(status = DownloadStatus.FAILED, error = t.message ?: "Bilinmeyen hata") }
        } finally {
            runCatching { if (stagingFile.exists()) stagingFile.delete() }
            runCatching { source?.close() }
        }
    }

    /**
     * A1 (rev9) — segment döngüsü kooperatifleştirildi: gövde blocking OkHttp
     * read + Thread.sleep içerir ve suspension noktası YOKTU; Job.cancel yalnız
     * işaret koyuyor, ağ IO'su segment/attempt bitene dek sürüyordu. Artık her
     * deneme başında ve HER chunk okumasında iptal sorgulanır; "Durdur" ağ
     * IO'sunu 128KB granüllüğünde keser.
     */
    private suspend fun downloadSegment(
        url: String,
        targetFile: File,
        startByte: Long,
        endByte: Long,
        numStreams: Int = 1,
        onProgress: (Long) -> Unit,
    ) {
        // use{} lambdaları suspend olmadığından coroutineContext'e erişemez —
        // iptal kontrolü için Job referansı başta bir kez yakalanır.
        val job = currentCoroutineContext()[Job]
        val expectedLength = endByte - startByte + 1
        var written = if (targetFile.exists()) targetFile.length() else 0L
        if (written == expectedLength) {
            onProgress(written)
            return
        }
        if (written > expectedLength) {
            targetFile.delete()
            written = 0L
        }

        var attempt = 0
        while (written < expectedLength) {
            job?.ensureActive() // A1 (rev9): her segment denemesi iptale karşı kontrol
            attempt++
            try {
                val currentReqStart = startByte + written
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept-Encoding", "identity")
                    .header("Range", "bytes=$currentReqStart-$endByte")
                    .build()

                downloadClient.newCall(req).execute().use { resp ->
                    if (resp.code == 200 && (numStreams > 1 || currentReqStart > 0L)) {
                        throw IOException("Range not honored (HTTP 200) for offset $currentReqStart")
                    }
                    if (resp.code != 206 && resp.code != 200) {
                        throw IOException("HTTP ${resp.code}")
                    }
                    if (resp.code == 206) {
                        val contentRange = resp.header("Content-Range")
                        if (contentRange != null) {
                            val rangePart = contentRange.substringAfter("bytes ").substringBefore('/')
                            val actualStart = rangePart.substringBefore('-').toLongOrNull()
                            if (actualStart != null && actualStart != currentReqStart) {
                                throw IOException("Content-Range start mismatch: expected $currentReqStart, got $actualStart")
                            }
                        }
                    }
                    val shouldAppend = resp.code == 206
                    if (!shouldAppend) {
                        written = 0L
                    }
                    val body = resp.body ?: throw IOException("Empty body")
                    java.io.BufferedOutputStream(FileOutputStream(targetFile, shouldAppend), SEGMENT_BUFFER_SIZE).use { fos ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(SEGMENT_BUFFER_SIZE)
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                job?.ensureActive() // A1 (rev9): her chunk'ta iptal kontrolü
                                fos.write(buf, 0, read)
                                written += read
                                onProgress(written)
                            }
                            fos.flush()
                        }
                    }
                }
            } catch (e: Exception) {
                // A1 (rev9): CancellationException Exception alttipi olduğundan eskiden
                // retry döngüsüne düşüyor (4 deneme + Thread.sleep) ve iptali
                // geciktiriyordu. İptal işaretliyse retry'E DÜŞMEDEN fırlat.
                job?.ensureActive()
                if (e is com.ysiken.music.core.network.OfflineException) throw e
                if (numStreams > 1 && e.message?.contains("Range not honored") == true) {
                    runCatching { targetFile.delete() }
                    throw e
                }
                val isNetworkError = e is java.net.SocketException ||
                    e is java.net.UnknownHostException ||
                    e is java.net.ConnectException ||
                    e is java.net.SocketTimeoutException ||
                    e is javax.net.ssl.SSLException

                if (isNetworkError) {
                    if (connectivityPolicy.isOfflineNow()) {
                        throw com.ysiken.music.core.network.OfflineException()
                    }
                    // NetworkMonitor'ın 3000ms debounce süresinde retry haklarının ölü sokette tükenmesini engelle
                    kotlinx.coroutines.delay(1000L * attempt)
                    if (connectivityPolicy.isOfflineNow()) {
                        throw com.ysiken.music.core.network.OfflineException()
                    }
                } else {
                    kotlinx.coroutines.delay(400L * attempt)
                }

                if (attempt >= 5) throw e

                if (e.message?.contains("Server ignored Range") == true ||
                    e.message?.contains("Range not honored") == true ||
                    e.message?.contains("Content-Range start mismatch") == true
                ) {
                    if (startByte == 0L) {
                        targetFile.delete()
                        written = 0L
                    }
                } else {
                    written = if (targetFile.exists()) targetFile.length() else 0L
                }
                onProgress(written)
            }
        }
    }

    private fun update(videoId: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list ->
            // A6 (rev9): görev terminal duruma (COMPLETED/FAILED) geçtiğinde ve
            // aktif iş kalmadıysa liste otomatik temizlenir — terminal görevler
            // oturum boyunca birikmez (clearFinished'ın otomatik hali).
            list.map { if (it.videoId == videoId) transform(it) else it }.pruneTerminalIfIdle()
        }
    }

    private fun progressOf(written: Long, total: Long): Int =
        if (total <= 0) 0 else ((written * 100) / total).toInt().coerceIn(0, 100)

    companion object {
        private const val TAG = "DownloadEngine"
        private const val USER_AGENT = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; TR)"
        const val MAX_CONCURRENT = 3
        const val MAX_CONCURRENT_SEGMENTS = 6
        const val SEGMENT_BUFFER_SIZE = 256 * 1024
        const val MIN_VALID_AUDIO_BYTES = 16 * 1024L
        const val PART_FILE_RETENTION_MS = 24 * 60 * 60 * 1000L
        val ACTIVE_STATUSES = setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING)

        fun formatPartConfig(numStreams: Int, totalBytes: Long): String = "$numStreams:$totalBytes"

        fun shouldInvalidatePartFiles(
            numStreams: Int,
            totalBytes: Long,
            savedConfig: String?,
            existingPartIndices: List<Int>,
        ): Boolean {
            val expectedConfig = formatPartConfig(numStreams, totalBytes)
            if (savedConfig != null && savedConfig.trim() != expectedConfig) return true
            if (savedConfig == null && existingPartIndices.isNotEmpty()) return true
            return existingPartIndices.any { it < 0 || it >= numStreams }
        }
    }
}

/**
 * B9 & F.23 — Byte-resume koruma kararı (saf; unit test kontratı):
 * Yalnızca açık iptal ([kotlinx.coroutines.CancellationException]) durumunda `.part`
 * segment dosyaları silinir; ağ kopması / IO hatasında (OfflineException, IOException vb.)
 * `.part` dosyaları korunur ki bağlantı geri geldiğinde HTTP Range ile kaldığı bayttan
 * devam edebilsin.
 */
internal fun shouldDeletePartFilesOnFailure(throwable: Throwable): Boolean =
    throwable is kotlinx.coroutines.CancellationException

internal fun streamCountForRangeSupport(requestedStreams: Int, probeResponseCode: Int?): Int =
    if (requestedStreams > 1 && probeResponseCode != 206) 1 else requestedStreams

internal class PerTaskOperationLocks {
    private class Entry {
        val mutex = Mutex()
        var references = 0
    }

    private val guard = Any()
    private val entries = mutableMapOf<String, Entry>()

    suspend fun <T> withLock(videoId: String, action: suspend () -> T): T {
        val entry = synchronized(guard) {
            entries.getOrPut(videoId) { Entry() }.also { it.references++ }
        }
        try {
            return entry.mutex.withLock { action() }
        } finally {
            synchronized(guard) {
                entry.references--
                if (entry.references == 0 && entries[videoId] === entry) {
                    entries.remove(videoId)
                }
            }
        }
    }
}

/**
 * Dosyayı atomik olarak hedefe taşır (aynı dosya sisteminde önce `ATOMIC_MOVE`,
 * desteklenmezse düz `REPLACE_EXISTING` move'a düşer).
 */
internal fun moveFileAtomically(source: File, target: File) {
    val srcPath = source.toPath()
    val dstPath = target.toPath()
    try {
        java.nio.file.Files.move(
            srcPath,
            dstPath,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
        java.nio.file.Files.move(
            srcPath,
            dstPath,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    }
}

/**
 * Segmentleri geçici dosyaya kopyalayıp boyut doğrulamasından SONRA atomik
 * olarak hedefe yayınlar; segmentler ve yapılandırma dosyası YALNIZ yayın
 * başarılı olduktan sonra silinir. Hata/iptalde geçici dosya silinir,
 * segmentler ve yapılandırma dosyası korunur (byte-resume mümkün kalır).
 *
 * [onBeforeSegment] her segmentten önce çağrılır (test/iptal kancası).
 */
internal suspend fun mergeSegmentsAtomically(
    segments: List<File>,
    target: File,
    expectedTotalBytes: Long,
    configFile: File? = null,
    bufferSize: Int = 64 * 1024,
    onBeforeSegment: (Int) -> Unit = {},
) {
    require(expectedTotalBytes > 0L) { "expectedTotalBytes pozitif olmalı: $expectedTotalBytes" }
    require(bufferSize > 0) { "bufferSize pozitif olmalı: $bufferSize" }
    val targetFile = target.absoluteFile
    targetFile.parentFile?.mkdirs()
    val tmp = File(targetFile.parentFile, "${targetFile.name}.merge.tmp")
    var published = false
    try {
        var written = 0L
        java.io.BufferedOutputStream(FileOutputStream(tmp), bufferSize).use { out ->
            segments.forEachIndexed { index, segment ->
                onBeforeSegment(index)
                currentCoroutineContext().ensureActive()
                segment.inputStream().use { input ->
                    val buffer = ByteArray(bufferSize)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        written += read
                    }
                }
            }
            out.flush()
        }
        check(written == expectedTotalBytes) {
            "Birleştirilen boyut uyuşmuyor: $written != $expectedTotalBytes"
        }
        moveFileAtomically(tmp, targetFile)
        published = true
    } catch (t: Throwable) {
        if (!published) {
            runCatching { tmp.delete() }
        }
        throw t
    }
    // Yayın tamam: artık segmentler ve cfg güvenle silinebilir.
    runCatching { configFile?.delete() }
    segments.forEach { segment -> runCatching { segment.delete() } }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun copyToFileCancellable(
    target: File,
    bufferSize: Int,
    readChunk: (ByteArray) -> Int,
    onProgress: (Long) -> Unit,
): Long {
    var written = 0L
    try {
        java.io.BufferedOutputStream(FileOutputStream(target), bufferSize).use { output ->
            val buffer = ByteArray(bufferSize)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = readChunk(buffer)
                currentCoroutineContext().ensureActive()
                if (read == C.RESULT_END_OF_INPUT) break
                if (read > 0) {
                    currentCoroutineContext().ensureActive()
                    output.write(buffer, 0, read)
                    written += read
                    onProgress(written)
                }
            }
            output.flush()
        }
        return written
    } catch (t: Throwable) {
        runCatching { target.delete() }
        throw t
    }
}

/**
 * Akış sayısı veya toplam bayt değiştiğinde eski .part segmentlerinin ofset kaymasına
 * ve M4A dosya bozulmasına yol açmasını engeller (saf; unit test kontratı).
 */
internal fun formatPartConfig(numStreams: Int, totalBytes: Long): String = "$numStreams:$totalBytes"

internal fun shouldInvalidatePartFiles(
    numStreams: Int,
    totalBytes: Long,
    savedConfig: String?,
    existingPartIndices: List<Int>,
): Boolean {
    val expectedConfig = formatPartConfig(numStreams, totalBytes)
    if (savedConfig != null && savedConfig.trim() != expectedConfig) return true
    if (savedConfig == null && existingPartIndices.isNotEmpty()) return true
    return existingPartIndices.any { it < 0 || it >= numStreams }
}

/** A9 (rev10) — indirme görevinin köken hattı: NETWORK = turbo YouTube hattı
 *  (resolve + paralel segment), CACHE = cache'ten kalıcı kaydet hattı
 *  (CacheDataSource okuması — L-rapor §2 Alternatif C). */
enum class DownloadOrigin { NETWORK, CACHE }

/** REV11 D — enqueue yönlendirme rotası: CACHE = cache'ten kalıcı kaydet
 *  (ağ IO'suz okuma), NETWORK = turbo YouTube hattı (paralel segment). */
internal enum class EnqueueRoute { CACHE, NETWORK }

/**
 * REV11 D — indirme görevi öncesi hat kararı (saf; unit test kontratı —
 * EnqueueRouteDecisionTest): şarkı önbellekte TAMSA cache hattı
 * (ağ IO'suz — "Kalıcı Kaydet" deseni), kısmi/eksik cache'te normal AĞ hattı.
 */
internal fun enqueueRouteFor(fullyCached: Boolean): EnqueueRoute =
    if (fullyCached) EnqueueRoute.CACHE else EnqueueRoute.NETWORK

/** Görev J — kuyruk kutusunun tek satırlık öğesi: videoId + başlık; artist,
 *  restorePending'in YouTube hattını sadeliği bozmadan yeniden kurabilmesi için.
 *  A9 (rev10): origin — kesilen görevin geldiği hat; restore'un cache-hattından
 *  kesilen görevi AĞ yerine CACHE hattıyla geri kurabilmesi için taşınır
 *  (varsayılan NETWORK — origin'siz kurucu kullanan eski çağıranlar uyumludur). */
data class PendingDownload(
    val videoId: String,
    val title: String,
    val artist: String = "",
    val origin: DownloadOrigin = DownloadOrigin.NETWORK,
    val thumbnail: String = "",
)

/** A9 (rev10) — restore yönlendirme kararı (saf; unit test kontratı):
 *  Hi-Fi restore kaydı en yüksek öncelikli (orijinal Hi-Fi hattı birebir kurulur);
 *  CACHE kökenli görev cache-hattına, kalan herkes turbo AĞ hattına döner. */
internal fun restoreRouteFor(item: PendingDownload, hasHifiRecord: Boolean): RestoreRoute = when {
    hasHifiRecord -> RestoreRoute.HIFI
    item.origin == DownloadOrigin.CACHE -> RestoreRoute.CACHE
    else -> RestoreRoute.NETWORK
}

/** A9 (rev10) — restorePending'in bir görev için kurduğu hattın kararı. */
internal enum class RestoreRoute { NETWORK, CACHE, HIFI }

/** Görev J — mini oynatıcı indiriliyor kutusunun tükettiği kuyruk durumu.
 *  [currentTitle] = o an indirilen şarkı (MAX_CONCURRENT paralelde en eski başlayan),
 *  [pending] = kuyrukta bekleyenler (QUEUED, kuyruk sırası korunur). */
data class DownloadQueueState(
    val pending: List<PendingDownload> = emptyList(),
    val currentTitle: String? = null,
    val currentProgress: Int = 0,
) {
    /** Kutucuğun görünür olması gereken durum: kuyrukta iş var. */
    val isActive: Boolean get() = currentTitle != null || pending.isNotEmpty()
}

/**
 * Görev J — ACTIVE görevlerden kutu durumu türetme (saf; unit test kontratı).
 * COMPLETED/FAILED/CANCELLED kutuya sızmaz; RUNNING'lerden yalnız İLKİ "o an
 * indirilen" olur, kalan paralel görevler bitene kadar görünümde mevcut/özet
 * satırının yerini devralır; QUEUED'lar sırada sayılır.
 */
internal fun List<DownloadTask>.toQueueState(): DownloadQueueState {
    val active = filter { it.status in DownloadEngine.ACTIVE_STATUSES }
    val current = active.firstOrNull { it.status == DownloadStatus.RUNNING }
    return DownloadQueueState(
        pending = active
            .filter { it.status == DownloadStatus.QUEUED }
            .map { PendingDownload(it.videoId, it.title, it.artist) },
        currentTitle = current?.title,
        currentProgress = current?.progress ?: 0,
    )
}

/**
 * A6 (rev9) — kuyruk IDLE'a düştüyse terminal görevleri düşürür (auto-prune;
 * saf türetme — unit test kontratı). Aktif (QUEUED/RUNNING) görev varken
 * listeye DOKUNMAZ: terminal kayıtlar yalnız hiç aktif iş kalmadığında
 * temizlenir. Böylece `_tasks` ve "Kuyrukta N" sayacı oturum boyunca şişmez.
 */
internal fun List<DownloadTask>.pruneTerminalIfIdle(): List<DownloadTask> {
    if (isEmpty()) return this
    if (any { it.status in DownloadEngine.ACTIVE_STATUSES }) return this
    return emptyList()
}

/** A6 (rev9) — bildirim sayacı: yalnız ACTIVE (QUEUED/RUNNING) görevler sayılır
 *  (saf türetme — unit test kontratı). */
internal fun List<DownloadTask>.activeTaskCount(): Int =
    count { it.status in DownloadEngine.ACTIVE_STATUSES }

/**
 * Resolves the destination file in [AudioTagger.musicDir] using the real container
 * magic bytes from [stagingFile] (so WebM/Opus or OGG streams cached under
 * METERED_DATA_SAVER receive `.webm`/`.ogg` instead of `.m4a`) and throws
 * [IOException] if the staging payload is empty, truncated, or non-audio (e.g. HTML).
 */
internal fun resolveCacheTargetFromStaging(
    tagger: AudioTagger,
    stagingFile: File,
    artist: String,
    title: String,
): File {
    val detectedFormat = tagger.validateAudioFile(stagingFile)
    val baseFile = tagger.targetFile(artist, title, detectedFormat.extension)
    baseFile.parentFile?.mkdirs()
    var resolvedTarget = baseFile
    var copyIndex = 2
    while (resolvedTarget.exists() && resolvedTarget.length() > 0) {
        resolvedTarget = File(
            baseFile.parentFile,
            baseFile.nameWithoutExtension + " ($copyIndex)." + baseFile.extension,
        )
        copyIndex++
    }
    return resolvedTarget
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
