package com.ysiken.music.core.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.local.DeviceAudioMediaId
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import androidx.compose.runtime.Immutable
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class NowPlaying(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnail: String,
    val thumbnailHigh: String? = null,
    val localThumbPath: String? = null,
    val localCoverPath: String? = null,
    val durationSec: Long,
    val liked: Boolean = false,
    val isDownloaded: Boolean = false,
    /**
     * REV11 D — yalnız UZAK YTM izlenme sayısı (viewCount). YEREL playCount
     * (kullanıcının dinleme sayısı) ASLA buraya KARIŞMAZ (kullanıcı şikayetinin
     * kök nedeni: kütüphaneden çalınan şarkıda Song.playCount yerel sayıydı ve
     * yüzeye "izlenme sayısı" gibi yansıyordu). 0 = uzak sayı bilinmiyor VEYA
     * indirilmiş şarkıda GÖSTERME sinyali (dalga-3: isDownloaded ile birlikte
     * kullanılır — oynatıcı yüzeyinde izlenme satırı çizilmez).
     */
    val playCount: Long = 0,
)

@Immutable
data class QueueEntry(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnail: String,
    val durationSec: Long,
    val isCurrent: Boolean,
    val occurrence: Int = 0,
)

fun QueueEntry.toSong(): Song = Song(
    videoId = videoId,
    title = title,
    artist = artist,
    durationSec = durationSec,
    thumbnail = thumbnail,
)

fun NowPlaying.toSong(): Song = Song(
    videoId = videoId,
    title = title,
    artist = artist,
    durationSec = durationSec,
    thumbnail = thumbnail,
    thumbnailHigh = thumbnailHigh,
    localThumbPath = localThumbPath,
    localCoverPath = localCoverPath,
    playCount = playCount,
)

@Immutable
data class TechnicalTrackInfo(
    val videoId: String,
    val mimeType: String,
    val codec: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val loudnessDb: String,
    val cacheState: String,
)

/**
 * P1-a (release-readiness) — çevrimdışı kuyruk filtresi küçültme bilgisi:
 * kaç parça elendi, toplam istenen kaç parçaydı, kaç çalınabilir parça kaldı.
 * [PlayerConnection.offlineQueueFilteredEvent] üzerinden yayılır; tüketim
 * (görünür bildirim) UI katmanına aittir — burada yalnız olay sağlanır.
 */
@Immutable
data class OfflineQueueFilteredInfo(
    val removedCount: Int,
    val totalOriginalCount: Int,
    val playableCount: Int,
)

/**
 * Single app-scoped bridge to [PlaybackService] through a MediaController.
 * Exposes UI-friendly StateFlows (now playing, queue, position) and actions.
 */
@OptIn(UnstableApi::class)
@Singleton
class PlayerConnection @Inject constructor(
    @ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
    private val dataSourceFactory: PlayerDataSourceFactory,
    private val playableIndex: PlayableIndex,
    private val connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy,
    private val playbackPersistence: com.ysiken.music.data.player.PlaybackPersistence,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val queueMutex = Mutex()

    val offlineBlockedSongEvent = kotlinx.coroutines.flow.MutableSharedFlow<Song>(extraBufferCapacity = 8)

    /**
     * P1-a — çevrimdışı kuyruk filtresi kuyruğu küçülttüğünde (en az bir parça
     * elendiğinde) [OfflineQueueFilteredInfo] yayılır. Hiç eleme yoksa yayın
     * yapılmaz; kuyruk sessizce küçültülemez. Tüketim UI katmanına aittir.
     */
    val offlineQueueFilteredEvent = kotlinx.coroutines.flow.MutableSharedFlow<OfflineQueueFilteredInfo>(extraBufferCapacity = 8)

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _queue = MutableStateFlow<List<QueueEntry>>(emptyList())
    val queue: StateFlow<List<QueueEntry>> = _queue.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    val controllerFlow = MutableStateFlow<MediaController?>(null)
    val controller: MediaController? get() = controllerFlow.value

    private val connectionMutex = Mutex()
    private val disconnectEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private var disconnectCheckJob: Job? = null
    private var initialConnectJob: Job? = null

    @Volatile
    @androidx.annotation.VisibleForTesting
    internal var ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO

    /** FAZ1 — önceki-tuşu geçmiş yığını: benzersiz mediaId'ler, en yeni SONDA.
     *  Shuffle açıkken previous() "rastgele geri" yerine buradaki son şarkıya
     *  döner; ~100 kayıtla sınırlıdır (uzun oturumda bellek şişmez). */
    private val playbackHistoryCursor = PlaybackHistoryCursor()
    @Volatile private var isNavigatingBackward = false
    // B5 — P-AJAN'ın PlaybackHistoryCursor entegrasyonu için gerekli declares:
    // oynatma geçmişi (mediaId yığını) ve kapasite eşiği. PlayerConnection'ın
    // kendi durumu; seekToHistoryPrevious/seekBackward tarafından kullanılır.
    private var lastNextMs = 0L
    private var lastPreviousClickMs = 0L



    private fun releaseController(c: MediaController?) {
        if (c == null) return
        try {
            c.removeListener(listener)
        } catch (e: Exception) {
            android.util.Log.w("PlayerConnection", "Error removing listener from controller", e)
        }
        try {
            c.release()
        } catch (e: Exception) {
            android.util.Log.w("PlayerConnection", "Error releasing controller", e)
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            handleControllerDisconnected(controller)
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun handleControllerDisconnectedForTest(disconnected: MediaController? = null) {
        handleControllerDisconnected(disconnected)
    }

    @androidx.annotation.VisibleForTesting
    internal fun cancelInitialConnectForTest() {
        initialConnectJob?.cancel()
        initialConnectJob = null
    }

    @androidx.annotation.VisibleForTesting
    internal fun isDisconnectCheckActiveForTest(): Boolean = disconnectCheckJob?.isActive == true

    @androidx.annotation.VisibleForTesting
    internal fun seedSessionStateForTest(
        nowPlaying: NowPlaying?,
        queue: List<QueueEntry>,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean = true,
    ) {
        _nowPlaying.value = nowPlaying
        _queue.value = queue
        _positionMs.value = positionMs
        _durationMs.value = durationMs
        _isPlaying.value = isPlaying
    }

    private fun handleControllerDisconnected(disconnected: MediaController?) {
        android.util.Log.w("PlayerConnection", "MediaController disconnected from PlaybackService")
        releaseController(disconnected)
        if (disconnected != null && controllerFlow.value === disconnected) {
            controllerFlow.value = null
        }
        _isPlaying.value = false
        _isBuffering.value = false

        val epoch = disconnectEpoch.incrementAndGet()
        val lastPosMs = _positionMs.value.takeIf { it > 0L }
        val lastDurMs = _durationMs.value.takeIf { it > 0L }
        disconnectCheckJob?.cancel()
        disconnectCheckJob = scope.launch(ioDispatcher) {
            val hasPersisted = playbackPersistence.hasPersistedSession() && playbackPersistence.load() != null
            if (!isActive || disconnectEpoch.get() != epoch || controllerFlow.value != null) {
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (!isActive || disconnectEpoch.get() != epoch || controllerFlow.value != null) {
                    return@withContext
                }
                if (!hasPersisted) {
                    _nowPlaying.value = null
                    _queue.value = emptyList()
                    _positionMs.value = 0L
                    _durationMs.value = 0L
                    lastResolvedMediaId = null
                    clearWidgetToEmptyState(context)
                } else {
                    // Servis ölmüş/yeniden başlıyor olsa bile widget "çalıyor"da kalmasın:
                    // son bilinen konum/süre ile senkron isPlaying=false render'ı.
                    com.ysiken.music.ui.widget.MediaWidgetBridge.stopNow(
                        context,
                        positionMs = lastPosMs,
                        durationMs = lastDurMs,
                    )
                }
            }
        }
    }

    /**
     * Rebinds to [PlaybackService] when returning to foreground if the controller
     * was disconnected due to idle timeout or task removal.
     */
    fun reconnectIfNeeded() {
        if (controller?.isConnected == true) return
        scope.launch {
            try {
                ensureConnected()
            // WP-09: iptal yutulmaz.
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                android.util.Log.w("PlayerConnection", "reconnectIfNeeded failed", e)
            }
        }
    }

    suspend fun ensureConnected(): MediaController {
        controller?.let { if (it.isConnected) return it }
        return connectionMutex.withLock {
            controller?.let { if (it.isConnected) return it }
            val oldController = controllerFlow.value
            if (oldController != null) {
                controllerFlow.value = null
                releaseController(oldController)
            }
            var builtController: MediaController? = null
            try {
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                val newController = MediaController.Builder(context, token)
                    .setListener(controllerListener)
                    .buildAsync()
                    .await()
                builtController = newController
                newController.addListener(listener)
                disconnectEpoch.incrementAndGet()
                disconnectCheckJob?.cancel()
                disconnectCheckJob = null
                controllerFlow.value = newController
                refreshAll()
                newController
            } catch (e: Exception) {
                builtController?.let { releaseController(it) }
                throw e
            }
        }
    }

    fun release() {
        initialConnectJob?.cancel()
        initialConnectJob = null
        tickerJob?.cancel()
        tickerCollectorJob?.cancel()
        tickerCollectorJob = null
        refreshJob?.cancel()
        refreshJob = null
        pendingRefreshPlan = null
        disconnectEpoch.incrementAndGet()
        disconnectCheckJob?.cancel()
        disconnectCheckJob = null
        val c = controllerFlow.value
        controllerFlow.value = null
        releaseController(c)
        _isPlaying.value = false
    }

    /**
     * REV11 D — UZAK YTM izlenme sayacı: yalnız [applyRemotePlayCount]
     * (şarkı-başına viewCount isteği) yazar. play() artık Song.playCount'ı
     * BURAYA YAZMAZ: kütüphaneden çalınan şarkıda o alan yerel dinleme sayısı
     * taşır ve yüzeye "izlenme sayısı" gibi yansıyordu (kullanıcı şikayetinin
     * kök nedeni; 2026-10-02 mimari notu güncel kodda doğrulandı).
     */
    @Volatile private var ytPlayCount: Long = 0
    @Volatile private var ytPlayCountVideoId: String = ""

    /** Şarkı-başına viewCount isteğinin sonucu — oynatıcıyı tazeleyerek yansır. */
    fun applyRemotePlayCount(videoId: String, count: Long) {
        if (count <= 0 || _nowPlaying.value?.videoId != videoId) return
        ytPlayCount = count
        ytPlayCountVideoId = videoId
        // P0 (perf-audit) — yalnız yüzey sayısı değişir; kuyruk rescan'i gerekmez.
        applyRefresh(PlayerRefreshPlan(refreshNowPlaying = true))
    }

    init {
        startPositionTicker()
        initialConnectJob = scope.launch {
            try {
                ensureConnected()
            // WP-09: iptal yutulmaz.
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                android.util.Log.e("PlayerConnection", "Initial connection to PlaybackService failed", e)
            }
        }
        scope.launch {
            PlaybackService.offlineBlockedEvents.collect { blockedSong ->
                offlineBlockedSongEvent.tryEmit(blockedSong)
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _shuffleEnabled.value = shuffleModeEnabled
            if (shuffleModeEnabled) {
                playbackHistoryCursor.clearForward()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _isBuffering.value = playbackState == Player.STATE_BUFFERING
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _repeatMode.value = repeatMode
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val mediaId = mediaItem?.mediaId.orEmpty()
            if (isNavigatingBackward) {
                playbackHistoryCursor.onBackward(mediaId)
                isNavigatingBackward = false
                android.util.Log.i("P-HIST", "backward $mediaId")
            } else {
                playbackHistoryCursor.onPlaybackStarted(mediaId)
                android.util.Log.i("P-HIST", "push $mediaId")
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                if (com.ysiken.music.data.jam.JamGate.isHost && com.ysiken.music.data.jam.JamGate.hasGuest) {
                    com.ysiken.music.data.jam.JamGate.onHostAutoTransition?.invoke()
                }
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {
                _positionMs.value = player.currentPosition.coerceAtLeast(0)
            }
            // P0 (perf-audit) — seçici yenileme: tam kuyruk rescan'i yalnız
            // TIMELINE_CHANGED'de yapılır; sık gelen state/metadata olayları
            // kuyruğu binder'dan yeniden okumaz. Ardışık olaylar debounce
            // penceresinde tek turda birleştirilir.
            planPlayerRefresh(
                timelineChanged = events.contains(Player.EVENT_TIMELINE_CHANGED),
                mediaItemTransition = events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION),
                metadataChanged = events.contains(Player.EVENT_MEDIA_METADATA_CHANGED),
                playbackStateChanged = events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED),
                isPlayingChanged = events.contains(Player.EVENT_IS_PLAYING_CHANGED),
                shuffleModeChanged = events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED),
                repeatModeChanged = events.contains(Player.EVENT_REPEAT_MODE_CHANGED),
            )?.let { scheduleRefresh(it) }
        }
    }

    private var pendingRefreshPlan: PlayerRefreshPlan? = null
    private var refreshJob: Job? = null

    /**
     * P0 — ardışık PLAYER olaylarını ([PlayerRefreshPlan.merge]) tek bir seçici
     * yenilemede birleştirir. Kuyruk UI'sı en fazla [PLAYER_REFRESH_DEBOUNCE_MS]
     * gecikir; tam rescan yalnız gerçek kuyruk değişiminde koşar.
     */
    private fun scheduleRefresh(plan: PlayerRefreshPlan) {
        pendingRefreshPlan = pendingRefreshPlan?.merge(plan) ?: plan
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            delay(PLAYER_REFRESH_DEBOUNCE_MS)
            val merged = pendingRefreshPlan ?: return@launch
            pendingRefreshPlan = null
            applyRefresh(merged)
        }
    }

    private var tickerCollectorJob: Job? = null
    private var tickerJob: Job? = null
    private var lastResolvedMediaId: String? = null
    @Volatile private var cachedThumbMediaId: String? = null
    @Volatile private var cachedThumbPath: String? = null
    @Volatile private var cachedCoverMediaId: String? = null
    @Volatile private var cachedCoverPath: String? = null

    private fun startPositionTicker() {
        if (tickerCollectorJob != null) return
        tickerCollectorJob = scope.launch {
            _isPlaying.collect { playing ->
                tickerJob?.cancel()
                if (playing) {
                    tickerJob = scope.launch {
                        while (isActive) {
                            val c = controller
                            if (c != null && c.isPlaying) {
                                _positionMs.value = c.currentPosition.coerceAtLeast(0)
                                _durationMs.value = c.duration.takeIf { it > 0 } ?: 0
                            }
                            delay(500)
                        }
                    }
                }
            }
        }
    }

    private fun refreshAll() {
        applyRefresh(PLAYER_REFRESH_FULL)
    }

    /**
     * P0 (perf-audit) — plan bayraklarına göre YALNIZ gerekli alanları tazeler.
     * Tam kuyruk rescan'i (`rescanQueue`) tek pahalı adımdır ve yalnız
     * gerçek kuyruk değişiminde (`TIMELINE_CHANGED`) koşar.
     */
    private fun applyRefresh(plan: PlayerRefreshPlan) {
        val c = controller ?: return
        if (plan.transport) {
            _isPlaying.value = c.isPlaying
            _isBuffering.value = c.playbackState == Player.STATE_BUFFERING
            _durationMs.value = c.duration.takeIf { it > 0 } ?: 0
            _positionMs.value = c.currentPosition.coerceAtLeast(0)
        }
        if (plan.shuffleMode) _shuffleEnabled.value = c.shuffleModeEnabled
        if (plan.repeatMode) _repeatMode.value = c.repeatMode
        if (plan.rescanQueue) {
            rescanQueue(c)
        } else {
            if (plan.syncQueueCurrentIndex) syncQueueCurrentIndex(c)
            if (plan.patchCurrentQueueEntry) patchCurrentQueueEntry(c)
        }
        if (plan.refreshNowPlaying) refreshNowPlaying(c)
    }

    /**
     * P0 — tam kuyruk rescan'i. Yalnız TIMELINE_CHANGED (gerçek kuyruk
     * değişimi) ve controller yeniden bağlandığında çağrılır.
     */
    private fun rescanQueue(c: MediaController) {
        val count = c.mediaItemCount
        val currentIdx = c.currentMediaItemIndex
        // Tek geçiş: her öğe için getMediaItemAt (binder) bir kez çağrılır.
        // Önceki kod aynı öğeleri 3 kez okuyor ve her öğe için QueueOps.ordinalOf
        // ile kuyruğu baştan tarıyordu → O(N²) + 3N IPC (kalabalık kuyrukta
        // ana iş parçacığında jank). Ordinal tek geçişte HashMap ile sayılır.
        val items = (0 until count).map { c.getMediaItemAt(it) }
        val currentQueue = _queue.value
        val queueUnchanged = currentQueue.size == count && (0 until count).all { index ->
            val oldItem = currentQueue[index]
            val mediaItem = items[index]
            oldItem.videoId == mediaItem.mediaId &&
                oldItem.isCurrent == (index == currentIdx) &&
                oldItem.title == mediaItem.mediaMetadata.title?.toString().orEmpty() &&
                oldItem.artist == mediaItem.mediaMetadata.artist?.toString().orEmpty()
        }
        if (!queueUnchanged) {
            val occurrences = HashMap<String, Int>(count)
            _queue.value = items.mapIndexed { index, item ->
                val metadata = item.mediaMetadata
                val id = item.mediaId.orEmpty()
                val occurrence = occurrences[id] ?: 0
                occurrences[id] = occurrence + 1
                QueueEntry(
                    videoId = item.mediaId,
                    title = metadata.title?.toString().orEmpty(),
                    artist = metadata.artist?.toString().orEmpty(),
                    thumbnail = metadata.artworkUri?.toString().orEmpty(),
                    durationSec = (metadata.durationMs ?: 0) / 1000,
                    isCurrent = index == currentIdx,
                    occurrence = occurrence,
                )
            }
        }
    }

    /**
     * P0 — MEDIA_ITEM_TRANSITION: tam rescan yerine yalnız `isCurrent`
     * işaretleri taşınır (tek geçiş, bellek içi). Yerel kuyruk controller
     * boyutuyla uyuşmuyorsa tam rescan'e düşülür.
     */
    private fun syncQueueCurrentIndex(c: MediaController) {
        val currentIndex = c.currentMediaItemIndex
        val entries = _queue.value
        if (entries.size != c.mediaItemCount || currentIndex !in entries.indices) {
            rescanQueue(c)
            return
        }
        markCurrentQueueEntry(entries, currentIndex)?.let { _queue.value = it }
    }

    /**
     * P0 — MEDIA_METADATA_CHANGED: yalnız ÇALAN kuyruk girdisi tazelenir
     * (tek `getMediaItemAt`, N değil). Yerel girdi controller'daki mediaId ile
     * uyuşmuyorsa tam rescan'e düşülür.
     */
    private fun patchCurrentQueueEntry(c: MediaController) {
        val currentIndex = c.currentMediaItemIndex
        val entries = _queue.value
        if (entries.size != c.mediaItemCount || currentIndex !in entries.indices) {
            rescanQueue(c)
            return
        }
        val item = c.getMediaItemAt(currentIndex)
        val old = entries[currentIndex]
        if (old.videoId != item.mediaId) {
            rescanQueue(c)
            return
        }
        val metadata = item.mediaMetadata
        val updated = old.copy(
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            thumbnail = metadata.artworkUri?.toString().orEmpty(),
            durationSec = (metadata.durationMs ?: 0) / 1000,
        )
        if (updated != old) {
            _queue.value = entries.toMutableList().also { it[currentIndex] = updated }
        }
    }

    private fun refreshNowPlaying(c: MediaController) {
        val current = c.currentMediaItem
        if (current == null) {
            _nowPlaying.value = null
            lastResolvedMediaId = null
        } else {
            val mediaId = current.mediaId
            val metadata = current.mediaMetadata
            val prevNow = _nowPlaying.value
            val isSameMedia = prevNow?.videoId == mediaId
            val thumbPath = if (cachedThumbMediaId == mediaId) {
                cachedThumbPath
            } else if (isSameMedia) {
                prevNow?.localThumbPath
            } else {
                null
            }
            val coverPath = if (cachedCoverMediaId == mediaId) {
                cachedCoverPath
            } else if (isSameMedia) {
                prevNow?.localCoverPath
            } else {
                null
            }
            val thumbRaw = metadata.artworkUri?.toString().orEmpty()
            _nowPlaying.value = NowPlaying(
                videoId = mediaId,
                title = metadata.title?.toString().orEmpty(),
                artist = metadata.artist?.toString().orEmpty(),
                thumbnail = thumbRaw,
                thumbnailHigh = thumbRaw.takeIf { it.isNotBlank() }?.let { com.ysiken.music.core.network.parser.highResThumbnail(it) },
                localThumbPath = thumbPath,
                localCoverPath = coverPath,
                durationSec = (metadata.durationMs ?: 0) / 1000,
                liked = if (isSameMedia) prevNow.liked else false,
                isDownloaded = current.localConfiguration?.uri?.scheme == "file",
                playCount = if (isSameMedia) prevNow.playCount else 0,
            )
            if (lastResolvedMediaId != mediaId) {
                lastResolvedMediaId = mediaId
                scope.launch(ioDispatcher) {
                    val coversDir = File(context.filesDir, "covers")
                    val diskThumb = File(coversDir, "${mediaId}_thumb.jpg")
                        .takeIf(::isReadableLocalFile)
                        ?.absolutePath
                    val diskCover = File(coversDir, "${mediaId}_cover.jpg")
                        .takeIf(::isReadableLocalFile)
                        ?.absolutePath
                    cachedThumbMediaId = mediaId
                    cachedThumbPath = diskThumb
                    cachedCoverMediaId = mediaId
                    cachedCoverPath = diskCover
                    val entity = libraryRepository.songById(mediaId)
                    val liked = entity?.liked ?: false
                    val entityThumb = entity?.localThumbPath?.takeIf(::isReadableLocalFile) ?: diskThumb
                    val entityCover = entity?.localCoverPath?.takeIf(::isReadableLocalFile) ?: diskCover
                    // REV11 D — yüzeydeki izlenme sayısı yalnız UZAK YTM sayısıdır:
                    // yerel entity.playCount fallback'i KALDIRILDI (kuyrukla otomatik
                    // geçişte yüzeyi kullanıcının dinleme sayısıyla kirletiyordu) ve
                    // indirilmiş şarkıda uzak sayı GÖNDERİLMEZ (gösterme sinyali = 0;
                    // dalga-3 UI adımı isDownloaded + playCount==0 hattını kullanır).
                    val displayCount = viewCountForSurface(
                        ytmCount = ytPlayCount,
                        ytmCountVideoId = ytPlayCountVideoId,
                        currentVideoId = mediaId,
                        downloaded = entity?.downloaded == true,
                    )
                    // Kanıt günlüğü (REV11 D): indirilmiş şarkıda uzak sayı yüzeye
                    // GÖNDERİLMEZ — bastırma anında loglanır (dalga-3 UI adımına net hat).
                    if (entity?.downloaded == true && ytPlayCount > 0 &&
                        ytPlayCountVideoId == mediaId
                    ) {
                        android.util.Log.i(
                            "PlayCountSurface",
                            "uzak-sayi-bastirildi (indirilmis): $mediaId ytmCount=$ytPlayCount",
                        )
                    }
                    _nowPlaying.update {
                        it?.takeIf { n -> n.videoId == mediaId }?.copy(
                            liked = liked,
                            localThumbPath = entityThumb,
                            localCoverPath = entityCover,
                            playCount = displayCount,
                        ) ?: it
                    }
                }
            }
        }
    }

    fun play(songs: List<Song>, startIndex: Int = 0, queueTitle: String? = null) {
        playInternal(songs, startIndex, queueTitle)
    }

    private fun playInternal(songs: List<Song>, startIndex: Int, queueTitle: String?): Boolean {
        // Jam misafir kilidi: hostken karşı taraf kendi başına şarkı AÇAMAZ —
        // yalnız host'un yansıttığı çalınır (JamController aynalaması gate'i
        // geçici kapatarak geçer).
        if (com.ysiken.music.data.jam.JamGate.guestLock) {
            android.util.Log.i("Jam", "Misafir modunda şarkı açma engellendi - öneri menüsü tetikleniyor")
            val target = songs.getOrNull(startIndex)
            if (target != null) {
                com.ysiken.music.data.jam.JamGate.onGuestSongAttempt?.invoke(target)
            }
            return false
        }
        if (com.ysiken.music.data.jam.JamGate.isHost) {
            val intercepted = com.ysiken.music.data.jam.JamGate.onHostPlay?.invoke(songs, startIndex) == true
            if (intercepted) return false
        }
        if (songs.isEmpty()) return false

        var effectiveSongs = songs
        var effectiveStartIndex = startIndex.coerceIn(0, songs.lastIndex)

        // D.15 & B8 — Çevrimdışıyken çalınamayan şarkıları ele veya tekil şarkıda bildirim yayınla
        if (connectivityPolicy.isOfflineNow()) {
            if (songs.size == 1) {
                val single = songs[0]
                if (single.localAudioUri == null && !playableIndex.isPlayable(single.videoId)) {
                    android.util.Log.i("PlayerConnection", "Offline blocked single song: ${single.videoId} (${single.title})")
                    offlineBlockedSongEvent.tryEmit(single)
                    return false
                }
            } else {
                // P1 (perf-audit) — videoId→localAudioUri tek geçişte haritalanır
                // (O(N)). Eski `songs.firstOrNull { it.videoId == id }` her parça
                // için tüm listeyi tarıyordu → O(N²) ana iş parçacığı maliyeti.
                val localAudioUris = OfflinePlaybackHelper.localAudioUriByVideoId(songs)
                val filtered = OfflinePlaybackHelper.filterPlayableQueue(
                    songs = songs,
                    startIndex = effectiveStartIndex,
                    isPlayableOffline = { id ->
                        localAudioUris[id] != null || playableIndex.isPlayable(id)
                    },
                )
                if (filtered.songs.isEmpty()) {
                    val requested = songs.getOrNull(effectiveStartIndex)
                    android.util.Log.i("PlayerConnection", "Offline blocked queue: 0 playable out of ${songs.size}")
                    if (requested != null) {
                        offlineBlockedSongEvent.tryEmit(requested)
                    }
                    return false
                }
                if (filtered.filteredOutCount > 0) {
                    android.util.Log.i(
                        "PlayerConnection",
                        "Offline filtered queue: ${filtered.songs.size}/${filtered.totalOriginalCount} playable (newStart=${filtered.startIndex})",
                    )
                    // P1-a — küçültme artık SESSİZ değil: elenen/toplam/kalan
                    // sayıları olayla yüzeye taşınır (UI tüketimi ayrı birim).
                    offlineQueueFilteredInfoOf(filtered)?.let { offlineQueueFilteredEvent.tryEmit(it) }
                    effectiveSongs = filtered.songs
                    effectiveStartIndex = filtered.startIndex
                }
            }
        }

        android.util.Log.i("PlayerConnection", "play() called with ${effectiveSongs.size} songs, startIndex=$effectiveStartIndex, controllerReady=${controller != null}")
        val target = effectiveSongs.getOrNull(effectiveStartIndex) ?: return false
        // REV11 D — Song.playCount artık ytPlayCount'a SEED EDİLMEZ: arama
        // satırından gelen Song'da alan YTM sayısı, kütüphane/indirilen
        // satırından gelen Song'da yerel dinleme sayısı taşır (ikisi aynı
        // alandan okunamayacağı için); yüzey sayısı yalnız PlayerViewModel'in
        // şarkı-başına viewCount isteğinden (applyRemotePlayCount) gelir.
        val playSongs = effectiveSongs.toList()
        PlaybackService.notifyUserQueueCommand()
        if (controller == null) {
            android.util.Log.w("PlayerConnection", "MediaController not ready yet, queuing play after connection")
            scope.launch {
                queueMutex.withLock {
                    try {
                        val items = playSongs.toMediaItems()
                        val readyController = controller?.takeIf { it.isConnected } ?: ensureConnected()
                        isNavigatingBackward = false
                        playbackHistoryCursor.clear()
                        readyController.setMediaItems(items, effectiveStartIndex.coerceIn(0, items.lastIndex), 0)
                        readyController.prepare()
                        readyController.play()
                        android.util.Log.i("PlayerConnection", "Playback started via reconnected controller")
                    // WP-09: iptal yutulmaz.
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        android.util.Log.e("PlayerConnection", "Playback start failed after reconnect", e)
                    }
                }
            }
            return true
        }
        if (effectiveSongs.isEmpty()) return false
        scope.launch {
            queueMutex.withLock {
                try {
                    val activeController = controller?.takeIf { it.isConnected } ?: ensureConnected()
                    // Resolve this against the timeline after all earlier play requests,
                    // not against a controller state that may soon be replaced.
                    // 1 şarkılık yeni radyo/oynatma başlatmalarında yalnız kuyrukta zaten
                    // tek şarkı varsa erken çık; eski kuyruk varsa temizlenmelidir.
                    if (playSongs.size == 1 &&
                        activeController.mediaItemCount == 1 &&
                        activeController.currentMediaItem?.mediaId == target.videoId
                    ) {
                        if (!activeController.isPlaying) activeController.play()
                        return@withLock
                    }
                    val items = playSongs.toMediaItems()
                    val freshController = controller?.takeIf { it.isConnected } ?: activeController
                    isNavigatingBackward = false
                    playbackHistoryCursor.clear()
                    freshController.setMediaItems(items, effectiveStartIndex.coerceIn(0, items.lastIndex), 0)
                    freshController.prepare()
                    freshController.play()
                    android.util.Log.i("PlayerConnection", "Playback started successfully")
                // WP-09: iptal yutulmaz.
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    android.util.Log.e("PlayerConnection", "Playback start failed", e)
                }
            }
        }
        return true
    }

    /**
     * FAZ1 — "Karışık Çal": rastgele bir başlangıç parçası seçer ve shuffle
     * modunu açar. Eski çağrı yerleri listenin kopyasını karıştırıp 0. index'i
     * çalıyordu; burada kuyruk ORİJİNAL sırayla yüklenir (1. şarkı zorlanmaz).
     */
    fun shufflePlay(songs: List<Song>, title: String? = null) {
        if (songs.isEmpty()) return
        val randomIndex = kotlin.random.Random.nextInt(songs.size)
        if (!playInternal(songs, startIndex = randomIndex, queueTitle = title)) return
        setShuffle(true)
    }

    /**
     * Mini bar dismiss & widget/notification close parity: stops playback, clears queue,
     * wipes [PlaybackPersistence], and resets UI/widget state immediately.
     */
    fun stopAndClear() {
        scheduledPlayJob?.cancel()
        disconnectEpoch.incrementAndGet()
        disconnectCheckJob?.cancel()
        disconnectCheckJob = null
        PlaybackService.notifyUserQueueCommand()
        playbackHistoryCursor.clear()
        playbackPersistence.clear()

        val c = controller
        if (c != null && c.isConnected) {
            runCatching {
                c.sendCustomCommand(
                    androidx.media3.session.SessionCommand(
                        PlaybackService.COMMAND_CLOSE,
                        android.os.Bundle.EMPTY,
                    ),
                    android.os.Bundle.EMPTY,
                )
            }
            runCatching {
                c.stop()
                c.clearMediaItems()
            }
        } else {
            clearWidgetToEmptyState(context)
        }

        _nowPlaying.value = null
        _queue.value = emptyList()
        _positionMs.value = 0L
        _durationMs.value = 0L
        _isPlaying.value = false
        _isBuffering.value = false
        lastResolvedMediaId = null
    }

    fun addToQueue(song: Song) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (connectivityPolicy.isOfflineNow() && !playableIndex.isPlayable(song.videoId)) {
            android.util.Log.i("PlayerConnection", "Offline blocked addToQueue: ${song.videoId} (${song.title})")
            offlineBlockedSongEvent.tryEmit(song)
            return
        }
        PlaybackService.notifyUserQueueCommand()
        scope.launch {
            val item = song.toMediaItem()
            queueMutex.withLock { controller?.addMediaItem(item) }
        }
    }

    fun addAllToQueue(songs: List<Song>) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (songs.isEmpty()) return
        val effectiveSongs = if (connectivityPolicy.isOfflineNow()) {
            val playable = songs.filter { it.localAudioUri != null || playableIndex.isPlayable(it.videoId) }
            if (playable.isEmpty()) {
                songs.firstOrNull()?.let { offlineBlockedSongEvent.tryEmit(it) }
                return
            }
            playable
        } else {
            songs
        }
        PlaybackService.notifyUserQueueCommand()
        scope.launch {
            queueMutex.withLock {
                val c = controller ?: return@withLock
                val existingIds = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toSet()
                val deduplicated = effectiveSongs.filter { it.videoId !in existingIds }
                if (deduplicated.isNotEmpty()) {
                    val items = deduplicated.toMediaItems()
                    c.addMediaItems(items)
                }
            }
        }
    }

    /**
     * FAZ1 — "Sıradaki Çal": parçayı ÇALAN parçanın hemen ardına ekler.
     * Kuyruk boşsa 0. indekse eklenir ve çalma başlar; controller hazır
     * değilse güvenli çıkış (no-op).
     */
    fun playNext(song: Song) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (connectivityPolicy.isOfflineNow() && song.localAudioUri == null && !playableIndex.isPlayable(song.videoId)) {
            android.util.Log.i("PlayerConnection", "Offline blocked playNext: ${song.videoId} (${song.title})")
            offlineBlockedSongEvent.tryEmit(song)
            return
        }
        val c = controller ?: return
        PlaybackService.notifyUserQueueCommand()
        scope.launch {
            val item = song.toMediaItem()
            queueMutex.withLock {
                if (c.mediaItemCount == 0) {
                    c.addMediaItem(item)
                    c.prepare()
                    c.play()
                    return@withLock
                }
                val insertAt = QueueOps.resolvePlayNextIndex(c.currentMediaItemIndex, c.mediaItemCount)
                c.addMediaItem(insertAt, item)
            }
        }
    }

    /**
     * FAZ1 — "Radyoyu Başlat" (kuyruk 3-nokta menüsü, Mod A): [videoId] kuyrukta
     * çözümlenir, o parçaya geçilir, SONRASI kesilir ve radyo parçaları TEK
     * SEFERDE hemen arkasına yerleşir. Çağıran sözleşmesi: radyo ÖNCE başarıyla
     * çekilir; boş/hatalı sonuçta bu fonksiyon HİÇ çağrılmaz (kuyruk bozulmaz).
     * Parça artık kuyrukta yoksa no-op'tur.
     */
    fun playRadioFrom(videoId: String, radioSongs: List<Song>, occurrence: Int = 0) {
        if (radioSongs.isEmpty()) return
        val effectiveSongs = if (connectivityPolicy.isOfflineNow()) {
            radioSongs.filter { it.localAudioUri != null || playableIndex.isPlayable(it.videoId) }
        } else {
            radioSongs
        }
        if (effectiveSongs.isEmpty()) return
        val c = controller ?: return
        scope.launch {
            val items = effectiveSongs.toMediaItems()
            queueMutex.withLock {
                val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId.orEmpty() }
                val index = QueueOps.findRemovalIndex(ids, videoId, occurrence)
                if (index < 0) {
                    android.util.Log.i("QueueExtend", "Radyoyu Başlat no-op: $videoId kuyrukta yok")
                    return@withLock
                }
                val selectedItem = c.getMediaItemAt(index)
                val isCurrentlyPlaying = (index == c.currentMediaItemIndex)

                if (isCurrentlyPlaying) {
                    // Mevcut çalan şarkı: kesintisiz devam et, sıranın arkasını ve üstünü temizle
                    if (index + 1 < c.mediaItemCount) {
                        c.removeMediaItems(index + 1, c.mediaItemCount)
                    }
                    if (index > 0) {
                        c.removeMediaItems(0, index)
                    }
                    c.addMediaItems(1, items)
                } else {
                    // Sıradaki başka bir şarkıdan radyo: sırayı sıfırla, şarkıyı başa al ve radyoyu arkasına kur
                    c.setMediaItems(listOf(selectedItem) + items, 0, 0L)
                    c.prepare()
                }
                c.play()
                android.util.Log.i("QueueExtend", "Radyoyu Başlat yerleşti: $videoId üstü ve altı temizlendi, +${items.size} radyo şarkısı kuruldu")
            }
        }
    }

    /**
     * Radyo moduna göre mevcut çalan şarkıdan sonraki kuyruğu taze parçalarla değiştirir.
     */
    fun replaceUpcomingWithRadio(radioSongs: List<Song>) {
        if (radioSongs.isEmpty()) return
        val effectiveSongs = if (connectivityPolicy.isOfflineNow()) {
            radioSongs.filter { it.localAudioUri != null || playableIndex.isPlayable(it.videoId) }
        } else {
            radioSongs
        }
        if (effectiveSongs.isEmpty()) return
        val c = controller ?: return
        scope.launch {
            val items = effectiveSongs.toMediaItems()
            queueMutex.withLock {
                val currentIndex = c.currentMediaItemIndex
                val count = c.mediaItemCount
                if (currentIndex < 0 || currentIndex >= count) return@withLock
                if (currentIndex + 1 < count) {
                    c.removeMediaItems(currentIndex + 1, count)
                }
                c.addMediaItems(currentIndex + 1, items)
                android.util.Log.i("RadioMode", "Kuyruk radyo modu ile güncellendi: +${items.size} şarkı")
            }
        }
    }


    /**
     * Kuyruktan KİMLİKLE silme (Görev C, REV11 2026-10-07 — komşu-silme fix'i).
     * [videoId]'nin [ordinal]. tekrarı zaman çizelgesinde ÇÖZÜMLENİR ve o
     * index silinir; parça yoksa NO-OP. Eski index-tabanlı silmenin kök
     * hatası: çift-teyit/bayat-index'te AYNI index iki kez siliniyordu ve
     * ikincisi KOMŞU şarkıya düşüyordu (c_repro1_komsu_silme.mp4). Kimlik
     * çözümlemesiyle ikinci çağrı "zaten yok" bulur → komşuya sıçrama
     * imkânsız. (Ayrıntı: QueueOps dokümanı.)
     */
    fun removeFromQueue(videoId: String, ordinal: Int = 0) {
        val c = controller ?: return
        scope.launch {
            queueMutex.withLock {
                val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId.orEmpty() }
                val index = QueueOps.findRemovalIndex(ids, videoId, ordinal)
                if (index < 0) {
                    android.util.Log.i("PlayerConnection", "Kuyruktan çıkarma no-op: $videoId#$ordinal zaten yok")
                    return@withLock
                }
                if (index == c.currentMediaItemIndex) {
                    if (c.mediaItemCount <= 1) {
                        c.stop()
                        c.clearMediaItems()
                        return@withLock
                    } else if (c.hasNextMediaItem()) {
                        c.seekToNextMediaItem()
                    } else if (c.hasPreviousMediaItem()) {
                        c.seekToPreviousMediaItem()
                    }
                }
                android.util.Log.i("PlayerConnection", "Kuyruktan çıkarma: $videoId#$ordinal -> index $index")
                c.removeMediaItem(index)
            }
        }
    }

    fun moveQueueItem(from: Int, to: Int) {
        val c = controller ?: return
        if (!QueueOps.isValidMove(c.mediaItemCount, from, to)) {
            android.util.Log.w("PlayerConnection", "moveQueueItem invalid: from=$from to=$to count=${c.mediaItemCount}")
            return
        }
        scope.launch {
            queueMutex.withLock {
                if (QueueOps.isValidMove(c.mediaItemCount, from, to)) {
                    c.moveMediaItem(from, to)
                }
            }
        }
    }

    private var sleepTimerJob: Job? = null
    private val _sleepTimerSecondsRemaining = MutableStateFlow<Long?>(null)
    val sleepTimerSecondsRemaining: StateFlow<Long?> = _sleepTimerSecondsRemaining.asStateFlow()

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _sleepTimerSecondsRemaining.value = null
            return
        }
        sleepTimerJob = scope.launch {
            var remaining = minutes * 60L
            _sleepTimerSecondsRemaining.value = remaining
            while (remaining > 0) {
                delay(1000L)
                remaining--
                _sleepTimerSecondsRemaining.value = remaining
            }
            controller?.pause()
            _sleepTimerSecondsRemaining.value = null
        }
    }

    fun setSleepTimerEndOfSong() {
        sleepTimerJob?.cancel()
        val currentId = nowPlaying.value?.videoId.orEmpty()
        _sleepTimerSecondsRemaining.value = -1L // Marker: End of song
        sleepTimerJob = scope.launch {
            nowPlaying.collect { current ->
                if (current != null && current.videoId != currentId) {
                    controller?.pause()
                    _sleepTimerSecondsRemaining.value = null
                    sleepTimerJob?.cancel()
                }
            }
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerSecondsRemaining.value = null
    }

    fun clearQueueKeepCurrent() {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        val c = controller ?: return
        scope.launch {
            queueMutex.withLock {
                val count = c.mediaItemCount
                val currentIdx = c.currentMediaItemIndex
                if (count <= 1 || currentIdx < 0) return@withLock
                for (i in (count - 1) downTo (currentIdx + 1)) {
                    c.removeMediaItem(i)
                }
                for (i in (currentIdx - 1) downTo 0) {
                    c.removeMediaItem(i)
                }
            }
        }
    }

    fun deduplicateQueue() {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        val c = controller ?: return
        scope.launch {
            queueMutex.withLock {
                val count = c.mediaItemCount
                val currentIdx = c.currentMediaItemIndex
                if (count <= 1) return@withLock
                val seen = mutableSetOf<String>()
                val toRemove = mutableListOf<Int>()
                val currentId = if (currentIdx in 0 until count) c.getMediaItemAt(currentIdx).mediaId.orEmpty() else ""
                if (currentId.isNotBlank()) seen.add(currentId)

                for (i in 0 until count) {
                    if (i == currentIdx) continue
                    val id = c.getMediaItemAt(i).mediaId.orEmpty()
                    if (id.isNotBlank() && !seen.add(id)) {
                        toRemove.add(i)
                    }
                }
                for (i in toRemove.asReversed()) {
                    c.removeMediaItem(i)
                }
            }
        }
    }

    fun shuffleUpcomingQueue() {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (controller == null) return
        scope.launch {
            queueMutex.withLock {
                val c = controller ?: return@withLock
                val count = c.mediaItemCount
                val currentIdx = c.currentMediaItemIndex
                if (currentIdx < 0 || currentIdx >= count - 2) return@withLock
                val shuffledItems = ((currentIdx + 1) until count)
                    .map { c.getMediaItemAt(it) }
                    .shuffled()
                c.replaceMediaItems(currentIdx + 1, count, shuffledItems)
            }
        }
    }

    fun getTechnicalTrackInfo(): TechnicalTrackInfo {
        val np = nowPlaying.value
        val vid = np?.videoId.orEmpty()
        val c = controller
        val tracks = c?.currentTracks
        var mime = "N/A"
        var codec = "N/A"
        var bitrate = 0
        var sampleRate = 0
        tracks?.groups?.forEach { group ->
            if (group.type != C.TRACK_TYPE_AUDIO) return@forEach
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val format = group.getTrackFormat(i)
                    format.sampleMimeType?.let { mime = it }
                    format.codecs?.let { codec = it }
                    if (format.bitrate > 0) bitrate = format.bitrate / 1000
                    if (format.sampleRate > 0) sampleRate = format.sampleRate
                }
            }
        }
        val loudnessDb = if (vid.isNotBlank()) {
            dataSourceFactory.getCachedLoudnessDb(vid)?.let { "$it LUFS" } ?: "N/A"
        } else {
            "N/A"
        }
        val isOff = np?.isDownloaded == true || (vid.isNotBlank() && playableIndex.isPlayable(vid))
        val cacheStr = if (isOff) "İndirilmiş (Çevrimdışı / Disk)" else "Ağ Akışı (Dinamik / Önbellek)"
        return TechnicalTrackInfo(
            videoId = vid.ifBlank { "Yok" },
            mimeType = mime,
            codec = codec,
            bitrateKbps = bitrate,
            sampleRateHz = sampleRate,
            loudnessDb = loudnessDb,
            cacheState = cacheStr,
        )
    }

    fun seekTo(index: Int, positionMs: Long = 0) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        _positionMs.value = positionMs.coerceAtLeast(0)
        controller?.seekTo(index, positionMs)
    }

    fun seekTo(positionMs: Long) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (com.ysiken.music.data.jam.JamGate.isHost) {
            val intercepted = com.ysiken.music.data.jam.JamGate.onHostSeek?.invoke(positionMs) == true
            if (intercepted) return
        }
        _positionMs.value = positionMs.coerceAtLeast(0)
        controller?.seekTo(positionMs)
    }

    fun directPlay() {
        controller?.play()
        _isPlaying.value = true
    }

    fun directPause(positionMs: Long? = null) {
        scheduledPlayJob?.cancel()
        val c = controller ?: return
        c.pause()
        if (positionMs != null && positionMs >= 0) {
            c.seekTo(positionMs)
            _positionMs.value = positionMs
        }
        _isPlaying.value = false
    }

    fun directSeekTo(positionMs: Long) {
        val c = controller ?: return
        val pos = positionMs.coerceAtLeast(0)
        _positionMs.value = pos
        c.seekTo(pos)
    }

    @Volatile private var lastTogglePlayPauseMs: Long = 0L
    @Volatile private var lastToggleLikeMs: Long = 0L

    fun togglePlayPause() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTogglePlayPauseMs < 250L) return
        lastTogglePlayPauseMs = now
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (com.ysiken.music.data.jam.JamGate.isHost) {
            val intercepted = com.ysiken.music.data.jam.JamGate.onHostTogglePlayPause?.invoke() == true
            if (intercepted) return
        }
        val c = controller ?: return
        // isPlaying, STATE_BUFFERING sırasında false olduğu için eski kontrol
        // "duraklat" tıklamasını play()'e çeviriyordu; kullanıcı bufferlanan
        // parçayı iptal edemiyordu. Karar playWhenReady üzerinden verilir;
        // STATE_ENDED'da play() ile yeniden başlatma davranışı korunur.
        val wantsPlay = c.playWhenReady && c.playbackState != Player.STATE_ENDED
        if (wantsPlay) c.pause() else c.play()
    }

    fun stop() {
        stopAndClear()
    }

    fun next() {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (com.ysiken.music.data.jam.JamGate.isHost) {
            val intercepted = com.ysiken.music.data.jam.JamGate.onHostNext?.invoke() == true
            if (intercepted) return
        }
        // 100ms switch debounce: hızlı 150ms ardışık tıklamaları yutmaz.
        val now = SystemClock.elapsedRealtime()
        if (now - lastNextMs < 100L) return
        lastNextMs = now
        val c = controller ?: return
        isNavigatingBackward = false
        android.util.Log.i("P-NEXT", "step next-media-item")

        // Shuffle açıkken gerçek geçmiş forward yığınını takip et; shuffle kapalıyken
        // veya forward boşsa doğrudan kuyruk akışını izle (ping-pong döngüsünü engeller).
        val isShuffle = c.shuffleModeEnabled || _shuffleEnabled.value
        if (isShuffle) {
            val targetMediaId = playbackHistoryCursor.forwardTarget()
            if (targetMediaId != null) {
                val count = c.mediaItemCount
                for (i in 0 until count) {
                    if (c.getMediaItemAt(i).mediaId == targetMediaId) {
                        playbackHistoryCursor.onForward(targetMediaId)
                        c.seekTo(i, 0L)
                        return
                    }
                }
            }
        }
        if (c.hasNextMediaItem()) {
            c.seekToNextMediaItem()
        } else {
            if (c.repeatMode == Player.REPEAT_MODE_ALL) {
                c.seekTo(0, 0L)
            } else if (settingsRepository.settings.value.autoplayRadio) {
                // Otomatik radyo açık ve kuyruk sonundayız: arka planda radyonun yüklenmesini bekle ve geç
                scope.launch {
                    val currentCount = c.mediaItemCount
                    val currentIndex = c.currentMediaItemIndex
                    _isBuffering.value = true
                    val extended = withTimeoutOrNull(3500L) {
                        while (isActive && c.mediaItemCount <= currentCount) {
                            delay(100L)
                        }
                        true
                    }
                    _isBuffering.value = false
                    if (extended == true && c.mediaItemCount > currentIndex + 1) {
                        c.seekTo(currentIndex + 1, 0L)
                    }
                }
            }
        }
    }

    fun previous(force: Boolean = false) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        if (com.ysiken.music.data.jam.JamGate.isHost) {
            val intercepted = com.ysiken.music.data.jam.JamGate.onHostPrevious?.invoke(force) == true
            if (intercepted) return
        }
        val c = controller ?: return
        val now = SystemClock.elapsedRealtime()
        val isDoubleTap = now - lastPreviousClickMs < 500L
        lastPreviousClickMs = now

        if (!force && !isDoubleTap && c.currentPosition > 3000) {
            isNavigatingBackward = false
            c.seekTo(0)
            return
        }
        isNavigatingBackward = true
        android.util.Log.i("P-PREV", "step prev-media-item")

        // Shuffle açıkken gerçek geçmişe (playbackHistoryCursor) dön; shuffle kapalıyken
        // doğrudan ExoPlayer kuyruk akışını izle (kuyruktan sapmayı engeller).
        // PlaybackHistoryCursor güncellemesi tek kaynaktan (onMediaItemTransition) yapılır;
        // burada ikinci kez onBackward çağrılmaz (çift geri adım ve A <-> B ping-pong önleme).
        val isShuffle = c.shuffleModeEnabled || _shuffleEnabled.value
        if (isShuffle) {
            val targetMediaId = playbackHistoryCursor.previousTarget()
            if (targetMediaId != null) {
                val count = c.mediaItemCount
                val currentIdx = c.currentMediaItemIndex
                for (i in 0 until count) {
                    if (c.getMediaItemAt(i).mediaId == targetMediaId) {
                        if (i == currentIdx) {
                            isNavigatingBackward = false
                            c.seekTo(0L)
                        } else {
                            c.seekTo(i, 0L)
                        }
                        return
                    }
                }
            }
        }
        if (c.hasPreviousMediaItem()) {
            c.seekToPreviousMediaItem()
        } else {
            isNavigatingBackward = false
            c.seekTo(0L)
        }
    }

    private var scheduledPlayJob: Job? = null

    /** FAZ1 — geçmiş yığınına yaz (tepe ile aynıysa ekleme; ~100 kapasite). */
    /**
     * Milisaniyelik senkronize başlatma:
     * Parçayı yükler, duraklatılmış biçimde hazırlar (buffering).
     * [startEpochMs] anına kadar bekler ve tam o milisaniyede çalmayı başlatır.
     */
    fun prepareAndSchedulePlay(
        songs: List<Song>,
        startIndex: Int = 0,
        startEpochMs: Long,
        positionMs: Long = 0L,
    ) {
        if (songs.getOrNull(startIndex) == null) return
        PlaybackService.notifyUserQueueCommand()
        // REV11 D — ytPlayCount seed'i kaldırıldı (play() gövdesindeki notla aynı).
        scope.launch {
            try {
                scheduledPlayJob?.cancel()
                val c = ensureConnected()
                val items = songs.toMediaItems()
                c.pause()
                c.setMediaItems(items, startIndex.coerceIn(0, items.lastIndex), positionMs)
                c.prepare()
                scheduledPlayJob = launchScheduledPlay(c, startEpochMs, positionMs)
            // WP-09: iptal yutulmaz.
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                android.util.Log.e("PlayerConnection", "prepareAndSchedulePlay failed", e)
            }
        }
    }

    /** Loads a new item at the requested position without starting playback. */
    fun preparePaused(
        songs: List<Song>,
        startIndex: Int = 0,
        positionMs: Long = 0L,
    ) {
        if (songs.getOrNull(startIndex) == null) return
        PlaybackService.notifyUserQueueCommand()
        scope.launch {
            try {
                scheduledPlayJob?.cancel()
                val c = ensureConnected()
                c.pause()
                c.setMediaItems(songs.toMediaItems(), startIndex.coerceIn(0, songs.lastIndex), positionMs)
                c.prepare()
                c.pause()
                _isPlaying.value = false
            // WP-09: iptal yutulmaz.
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                android.util.Log.e("PlayerConnection", "preparePaused failed", e)
            }
        }
    }

    /**
     * Zaten yüklü parçayı duraklatmadan devam ettirir (Epoch zamanlı).
     */
    fun scheduleResumeAt(startEpochMs: Long) {
        val c = controller ?: return
        scheduledPlayJob?.cancel()
        scheduledPlayJob = launchScheduledPlay(c, startEpochMs, c.currentPosition)
    }

    /**
     * Belirli milisaniyede durdurur ve konumu eşitler.
     */
    fun pauseAt(positionMs: Long? = null) {
        scheduledPlayJob?.cancel()
        val c = controller ?: return
        c.pause()
        if (positionMs != null && positionMs >= 0) {
            c.seekTo(positionMs)
        }
    }

    /**
     * Belirli konuma sarıp verilen Epoch anında çalmayı devam ettirir.
     */
    fun seekAndSchedulePlay(positionMs: Long, startEpochMs: Long) {
        val c = controller ?: return
        scheduledPlayJob?.cancel()
        c.pause()
        c.seekTo(positionMs)
        scheduledPlayJob = launchScheduledPlay(c, startEpochMs, positionMs)
    }

    fun seekToNextScheduled(startEpochMs: Long) {
        val c = controller ?: return
        scheduledPlayJob?.cancel()
        c.pause()
        c.seekToNextMediaItem()
        scheduledPlayJob = launchScheduledPlay(c, startEpochMs, 0L)
    }

    fun seekToPreviousScheduled(startEpochMs: Long, force: Boolean = true) {
        val c = controller ?: return
        scheduledPlayJob?.cancel()
        c.pause()
        if (!force && c.currentPosition > 3000) {
            c.seekTo(0)
        } else {
            c.seekToPreviousMediaItem()
        }
        scheduledPlayJob = launchScheduledPlay(c, startEpochMs, 0L)
    }

    private fun launchScheduledPlay(
        c: MediaController,
        startEpochMs: Long,
        positionMs: Long,
    ): Job = scope.launch {
        // STATE_READY KİLİDİ:
        // Parça c.prepare() edildikten sonra doğrudan oynatmak yerine
        // ÖNCE oynatıcının c.playbackState == Player.STATE_READY olmasını bekler.
        // Böylece cihazlardan biri erken diğeri geç arabellek yaptığında
        // 0.2 - 0.3 sn erken başlama/gecikme farkı ve oynatılamama sorunu tamamen önlenir.
        withTimeoutOrNull(10_000L) {
            while (c.playbackState != Player.STATE_READY && isActive) {
                delay(50)
            }
        }
        if (!isActive) return@launch

        if (startEpochMs <= 0L) {
            if (positionMs > 0) {
                c.seekTo(positionMs)
                _positionMs.value = positionMs
            }
            c.play()
            _isPlaying.value = true
            return@launch
        }

        val now = System.currentTimeMillis()
        if (now < startEpochMs) {
            if (positionMs > 0 && kotlin.math.abs(c.currentPosition - positionMs) > 200) {
                c.seekTo(positionMs)
                _positionMs.value = positionMs
            }
            val remaining = startEpochMs - now
            if (remaining > 0) {
                delay(remaining)
            }
            if (isActive) {
                c.play()
                _isPlaying.value = true
            }
        } else {
            // Eğer cihazın interneti lead time'dan uzun sürdüyse ve startEpochMs geçmişse:
            val lateMs = now - startEpochMs
            val targetPos = (positionMs + lateMs).coerceAtLeast(0L)
            c.seekTo(targetPos)
            _positionMs.value = targetPos
            c.play()
            _isPlaying.value = true
        }
    }

    fun setShuffle(enabled: Boolean) {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        _shuffleEnabled.value = enabled
        controller?.shuffleModeEnabled = enabled
        if (enabled) {
            playbackHistoryCursor.clearForward()
        }
    }

    fun cycleRepeatMode() {
        if (com.ysiken.music.data.jam.JamGate.guestLock) return
        val nextMode = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatMode.value = nextMode
        controller?.repeatMode = nextMode
    }

    fun toggleLike() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastToggleLikeMs < 350L) return
        lastToggleLikeMs = now
        val current = _nowPlaying.value ?: return
        if (DeviceAudioMediaId.decode(current.videoId) != null) return
        scope.launch(Dispatchers.IO) {
            val song = Song(
                videoId = current.videoId,
                title = current.title,
                artist = current.artist,
                durationSec = current.durationSec,
                thumbnail = current.thumbnail,
            )
            val liked = libraryRepository.toggleLike(song)
            _nowPlaying.update { it?.takeIf { n -> n.videoId == current.videoId }?.copy(liked = liked) ?: it }
        }
    }

    private suspend fun List<Song>.toMediaItems(): List<MediaItem> = withContext(ioDispatcher) {
        if (isEmpty()) return@withContext emptyList()
        val ids = map { it.videoId }
        val localEntities = ids.chunked(500).flatMap { chunk ->
            libraryRepository.getSongsByIds(chunk)
        }
        val localMap = localEntities.associateBy { it.videoId }
        map { song -> song.toMediaItemWithLocal(localMap[song.videoId]) }
    }

    private fun Song.toMediaItemWithLocal(local: SongEntity?): MediaItem {
        val deviceAudioId = DeviceAudioMediaId.decode(videoId)
        val streamUri = Uri.parse("${PlayerDataSourceFactory.SCHEME}://$videoId")
        val indexedFile = playableIndex.localFileOf(videoId)
        val uri = if (deviceAudioId != null) {
            localAudioUri?.let(Uri::parse) ?: DeviceAudioMediaId.contentUri(deviceAudioId)
        } else if (indexedFile != null) {
            Uri.fromFile(indexedFile)
        } else if (local?.downloaded == true && !local.filePath.isNullOrBlank()) {
            val localFile = File(local.filePath)
            if (localFile.exists() && localFile.isFile && localFile.length() >= 16 * 1024L) {
                Uri.fromFile(localFile)
            } else {
                android.util.Log.w("PlayerConnection", "Yerel dosya eksik, akışa düşülüyor: $videoId")
                streamUri
            }
        } else {
            streamUri
        }
        val artworkUri = resolvePreferredArtworkUri(
            localCoverPath = local?.localCoverPath,
            localThumbPath = local?.localThumbPath,
            thumbnailHigh = thumbnailHigh,
            thumbnail = thumbnail,
        )

        return MediaItem.Builder()
            .setMediaId(videoId)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setArtworkUri(artworkUri)
                    .setDurationMs(durationSec * 1000)
                    .build()
            )
            .build()
    }

    /** Akıllı çevrimdışı öncelik: indirilen şarkı yerel dosyadan, diğerleri akıştan çalar.
     *  REV10 A5 — "İndirildi" işaretli şarkının dosyası diskte YOKSA (kullanıcı/
     *  sistem silmiş) çalma HATASI yerine akışa düşülür (log kanıtı; açılış
     *  reconcile'u satırı da temizler). */
    private suspend fun Song.toMediaItem(): MediaItem = withContext(ioDispatcher) {
        val local = libraryRepository.songById(videoId)
        toMediaItemWithLocal(local)
    }
}

/** P0 (perf-audit) — ardışık PLAYER olaylarını birleştiren kısa debounce penceresi (ms). */
private const val PLAYER_REFRESH_DEBOUNCE_MS = 48L

/**
 * REV11 D — oynatıcı yüzeyine gidecek izlenme sayısı kararı (saf; unit test
 * kontratı — PlayCountSurfaceContractTest):
 *
 * 1. Yerel [SongEntity.playCount] (kullanıcının dinleme sayısı) ASLA döndürülmez —
 *    fonksiyon yerel sayıyı hiçbir parametreyle almaz; kök-cause fallback'i
 *    ("ytmCount yoksa entity.playCount") yapısal olarak imkânsız hale gelir.
 * 2. Uzak YTM sayısı yalnız AYNI şarkı için geçerlidir; kuyrukla otomatik geçişte
 *    (videoId uyuşmaz) 0 döner — önceki şarkının sayısı yeni şarkıya sızmaz.
 * 3. İndirilmiş şarkıda uzak sayı BASTIRILIR (0 = gösterme sinyali; kullanıcı
 *    kararı — oynatıcı yüzeyinde izlenme sayısı çizilmez, dalga-3 UI adımı
 *    NowPlaying.isDownloaded ile aynı hattı kullanır).
 */
internal fun viewCountForSurface(
    ytmCount: Long,
    ytmCountVideoId: String,
    currentVideoId: String,
    downloaded: Boolean,
): Long {
    if (downloaded) return 0
    if (ytmCountVideoId != currentVideoId) return 0
    return ytmCount.coerceAtLeast(0)
}

/**
 * P1-a (release-readiness) — offline kuyruk filtresi olay kararı (saf; unit
 * test kontratı — ReleaseAudioContractsTest). [filtered] sonucu en az bir
 * parça elediyse kullanıcıya ulaştırılacak [OfflineQueueFilteredInfo]'yu
 * kurar; hiç eleme yoksa null döner (olay yayınlanmaz, kuyruk küçülmemiştir).
 */
internal fun offlineQueueFilteredInfoOf(
    filtered: OfflinePlaybackHelper.FilteredOfflineQueue,
): OfflineQueueFilteredInfo? {
    if (filtered.filteredOutCount <= 0) return null
    return OfflineQueueFilteredInfo(
        removedCount = filtered.filteredOutCount,
        totalOriginalCount = filtered.totalOriginalCount,
        playableCount = filtered.songs.size,
    )
}

internal fun isReadableLocalFile(file: File): Boolean =
    file.exists() && file.isFile && file.length() > 0L

internal fun isReadableLocalFile(path: String): Boolean {
    if (path.isBlank()) return false
    return isReadableLocalFile(File(path))
}

internal fun resolvePreferredArtworkUri(
    localCoverPath: String?,
    localThumbPath: String?,
    thumbnailHigh: String?,
    thumbnail: String,
): Uri? =
    localCoverPath?.takeIf(::isReadableLocalFile)?.let { Uri.fromFile(File(it)) }
        ?: localThumbPath?.takeIf(::isReadableLocalFile)?.let { Uri.fromFile(File(it)) }
        ?: thumbnailHigh?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        ?: thumbnail.takeIf { it.isNotBlank() }?.let(Uri::parse)

internal fun clearWidgetToEmptyState(context: Context) {
    com.ysiken.music.ui.widget.MediaWidgetBridge.update(
        context = context,
        title = null,
        artist = null,
        cover = null,
        isPlaying = false,
        isLiked = false,
        positionMs = 0L,
        durationMs = 0L,
        nextTrackTitle = "",
    )
}
