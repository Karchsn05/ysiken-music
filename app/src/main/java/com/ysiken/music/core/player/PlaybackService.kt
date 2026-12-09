// FIX-4/2: Stream cozulunce loudness normalizasyonu uygulama
// FIX-4/3.3: Snapshot yazimini IO'ya tasima + kuyruk degismediyse yalnizca pozisyon kaydi
package com.ysiken.music.core.player
import kotlin.math.pow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.core.content.ContextCompat
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.ysiken.music.MainActivity
import com.ysiken.music.R
import com.ysiken.music.core.network.NetworkMonitor
import com.ysiken.music.core.player.auto.AutoBrowseTree
import com.ysiken.music.core.player.auto.categoryMediaItem
import com.ysiken.music.core.player.auto.songToAutoMediaItem
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.repository.MusicRepository
import com.ysiken.music.data.local.DeviceAudioMediaId
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import javax.inject.Inject

internal fun isMeaningfulPlayback(playedMs: Long, durationMs: Long): Boolean {
    return playedMs >= meaningfulPlaybackThresholdMs(durationMs)
}

internal fun meaningfulPlaybackThresholdMs(durationMs: Long): Long {
    val safeDuration = durationMs.coerceAtLeast(0L)
    return if (safeDuration in 1L until MEANINGFUL_PLAYBACK_MS) safeDuration else MEANINGFUL_PLAYBACK_MS
}

internal fun playbackSourceFor(
    videoId: String,
    currentVideoId: String?,
    currentSource: String,
    radioIds: Set<String>,
): String = when {
    videoId == currentVideoId -> currentSource
    videoId in radioIds -> "radio"
    else -> "user"
}

/**
 * P1-b (release-readiness) — persist penceresi planı (saf; unit test kontratı
 * — ReleaseAudioContractsTest). Kuyruğun TAMAMI kalıcıdır: pencere [itemCount]
 * tümünü kapsar, göreli başlangıç index'i mutlak current index'tir. Eski
 * davranış (MAX_PERSISTED_ITEMS=200, ±100'lük pencere) 500'lük kuyruğu ölüm
 * sonrası ≤200'e indiriyordu. Büyük kuyrukta boyut/binder riski her parça
 * için yalnız gerekli alanlar saklanarak ve MediaItem'ların restore'da yeniden
 * inşasıyla azaltılır.
 */
internal data class PersistWindowPlan(
    val from: Int,
    val to: Int,
    val relativeIndex: Int,
)

/** P1-b — persist penceresi: tam kuyruk (0..itemCount) + clamp'li current index. */
internal fun computePersistWindow(itemCount: Int, currentIndex: Int): PersistWindowPlan {
    if (itemCount <= 0) {
        return PersistWindowPlan(from = 0, to = 0, relativeIndex = 0)
    }
    return PersistWindowPlan(
        from = 0,
        to = itemCount,
        relativeIndex = currentIndex.coerceIn(0, itemCount - 1),
    )
}

/**
 * P1-b — restore başlangıç index'i (saf): persisted index ile track sayısı
 * uyumsuzsa güvenli clamp; boş listede 0 döner. (Eski inline
 * `coerceIn(0, restored.lastIndex)` boş listede fırlatırdı; buraya ulaşan
 * çağrı yolu zaten boş listeyi dışarıda tutar, yardımcı yine de savunmacıdır.)
 */
internal fun restoredStartIndex(persistedIndex: Int, trackCount: Int): Int {
    if (trackCount <= 0) return 0
    return persistedIndex.coerceIn(0, trackCount - 1)
}

/**
 * P2 — kuyruk penceresinin ucuz kimliği (saf; unit test kontratı —
 * PlaybackWindowCacheTest). JSON/serialize olmadan karşılaştırma sağlar.
 * Formül eski özel metotla birebir aynıdır: mediaItemCount + from + her parça
 * için sırayla videoId hash'i ve kaynak ("radio"/"user"/current) hash'i.
 */
internal fun computeQueueSignature(
    mediaIds: List<String>,
    itemCount: Int,
    from: Int,
    currentVideoId: String?,
    currentSource: String,
    radioIds: Set<String>,
): Long {
    var hash = 1125899906842597L
    hash = 31 * hash + itemCount
    hash = 31 * hash + from
    for (videoId in mediaIds) {
        hash = 31 * hash + videoId.hashCode()
        hash = 31 * hash + playbackSourceFor(
            videoId,
            currentVideoId,
            currentSource,
            radioIds,
        ).hashCode()
    }
    return hash
}

/**
 * P3 (release-readiness) — 403 retry sayacı geçiş muhasebesi (saf; unit test
 * kontratı — ReleaseAudioContractsTest). MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
 * geçişi yeni oynatma oturumu sayılır (setMediaItems ile tamamen yeni kuyruk):
 * önceki oturumda tükenen retry hakları yeni oturumu kısıtlamasın diye
 * sayaçlar sıfırlanır (eski davranış: sayaçlar servis ömrü boyunca birikirdi).
 * Diğer geçişlerde mevcut davranış korunur: yalnız girilen parçanın sayacı
 * temizlenir.
 */
internal fun apply403RetryCounterTransition(
    counters: MutableMap<String, Int>,
    transitionReason: Int,
    newVideoId: String,
) {
    if (transitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
        counters.clear()
    } else {
        counters.remove(newVideoId)
    }
}

private const val MEANINGFUL_PLAYBACK_MS = 20_000L
private const val EXTRA_PLAYBACK_SOURCE = "com.ysiken.music.playback.SOURCE"

/**
 * Background playback service: screen-off playback, lock screen controls,
 * media notification with a Close (X) button, auto-radio queueing.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var dataSourceFactory: PlayerDataSourceFactory
    @Inject lateinit var playbackPersistence: com.ysiken.music.data.player.PlaybackPersistence
    @Inject lateinit var feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository
    @Inject lateinit var networkMonitor: NetworkMonitor
    @Inject lateinit var playableIndex: PlayableIndex
    @Inject lateinit var offlineRadioEngine: OfflineRadioEngine
    @Inject lateinit var connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy
    @Inject lateinit var cacheManager: CacheManager

    private fun isEffectiveOffline(): Boolean = connectivityPolicy.isOfflineNow()

    private fun findNextPlayableOfflineIndex(currentIndex: Int, forward: Boolean = true): Int? {
        val p = player ?: return null
        return OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = currentIndex,
            mediaItemCount = p.mediaItemCount,
            repeatMode = p.repeatMode,
            isPlayableOffline = { id ->
                DeviceAudioMediaId.decode(id) != null || dataSourceFactory.isPlayableOffline(id)
            },
            getMediaIdAt = { p.getMediaItemAt(it).mediaId },
            forward = forward,
        )
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mediaSession: MediaLibraryService.MediaLibrarySession? = null
    private var bitmapLoader: DownsampledBitmapLoader? = null
    private var player: ExoPlayer? = null
    private val radioMutex = Mutex()
    private var radioSessionSeedId: String? = null
    private var radioLoadedForVideoId: String? = null
    private var lastRadioContinuationToken: String? = null
    private var lastTransitionIndex: Int = -1
    private val radioAddedIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private var lastActiveVideoId: String? = null
    private var lastActiveArtist: String? = null
    private var lastActiveStartTimeMs: Long = 0L
    private var lastActiveSong: com.ysiken.music.domain.model.Song? = null
    private var lastActiveSource: String = "user"
    private var activePlayedMs: Long = 0L
    private var activePlayingSinceMs: Long? = null
    private var activePlayCountRecorded: Boolean = false
    private var activePlayCountJob: Job? = null
    private var activePlayWriteJob: Job? = null
    private var volumeRampJob: Job? = null
    private var screenReceiverRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    stopWidgetProgressTicker()
                    flushWidgetProgress()
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Ekran açılışında tam reconcile: chronometer/süre/pozisyon
                    // ekran kapalıyken birikmiş sapmayı hemen düzeltir.
                    publishWidgetState(player)
                    startWidgetProgressTicker()
                }
            }
        }
    }

    /** Otomatik "Akış çözümlenemedi" kurtarması denenmiş parçalar — sonsuz döngü yasağı. */
    private val autoRetriedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val http403RetryCount = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val midTrackRetryCount = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var streamErrorRetryJob: kotlinx.coroutines.Job? = null
    private val restoreMutex = Mutex()
    private var restoreJob: Job? = null
    @Volatile private var isApplyingPersistenceRestore: Boolean = false
    @Volatile private var lastRestoredSnapshotSignature: Long? = null
    @Volatile private var sessionClearedByUser: Boolean = false

    /** Widget kalp ikonu için beğeni id cache'i — likedAll akışından beslenir. */
    @Volatile private var likedIdsCache: Set<String> = emptySet()

    /** 10-bant parametrik/grafik EQ işlemcisi — AudioSink zincirinde her zaman aktif ve bağlı tutulur. */
    private val eqProcessor = com.ysiken.music.core.player.audio.EqualizerAudioProcessor()

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        sessionClearedByUser = false
        lastRestoredSnapshotSignature = null

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            screenFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true

        // Widget kalp ikonu: beğeni id'lerini akıştan cache'le (event hook'u
        // bu cache'e bakar; collect hafif — sadece set günceller).
        serviceScope.launch {
            // B3 — projeksiyon: yalnız videoId sütunu çekilir (tam SongEntity listesi kurulmaz).
            libraryRepository.likedVideoIds().collect { ids ->
                likedIdsCache = ids.toSet()
                val currentId = player?.currentMediaItem?.mediaId
                updateNotificationCustomLayout(currentId != null && likedIdsCache.contains(currentId))
                // Uygulama içinden yapılan beğenilerde kalp ikonunu tazele
                // (player event'i tetiklenmez). PREFS yerine canlı player state'i.
                publishWidgetState(player)
            }
        }

        // FIX-4/2: stream çözümlendikten sonra loudness'ı yeniden uygula.
        // applyLoudness() geçiş anında (satır 641) streamCache henüz boşken çağrılabilir;
        // SharedFlow tetikleyicisi cache dolunca doğru kazancı uygular.
        serviceScope.launch {
            dataSourceFactory.streamResolved.collect { id ->
                val activeId = player?.currentMediaItem?.mediaId ?: return@collect
                if (id == activeId) {
                    applyLoudness(id)
                }
            }
        }

        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                // 10-bant EQ işlemcisi hatta bağlı tutulur; kapalıyken işlemci kendi içinde bypass yapar.
                val audioProcessors: Array<androidx.media3.common.audio.AudioProcessor> =
                    arrayOf(eqProcessor)
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(audioProcessors)
                    // Standart 16-bit PCM AudioTrack: donanım dekoderlerinin float PCM bozulmalarını önler
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.apply {
            // Cihaz MediaCodec dekoderlerinde (MP3/FLAC vb.) dijital çatırdama/bozulmaları önlemek için false
            setEnableAudioFloatOutput(false)
        }

        val loudnessAwarePlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory.create())
                    .setLoadErrorHandlingPolicy(
                        androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(4)
                    )
            )
            .setAudioAttributes(MUSIC_ATTRIBUTES, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .apply {
                // Dengeli tampon: Düşük segmentte 10-20 sn; standart segmentte (S23 Ultra vb.) 15-25 sn bandında dengeli yük kontrolü (şarkı başındaki 50 sn flash I/O fırtınasını önler).
                val (minBuffer, maxBuffer) = if (com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice) {
                    10_000 to 20_000
                } else {
                    15_000 to 25_000
                }
                setLoadControl(
                    androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(minBuffer, maxBuffer, 500, 1_000)
                        .setPrioritizeTimeOverSizeThresholds(false)
                        .build()
                )
            }
            .build()

        player = loudnessAwarePlayer
        loudnessAwarePlayer.addListener(playerListener)
        loudnessAwarePlayer.addListener(persistenceListener)

        serviceScope.launch {
            settingsRepository.settings
                .map { it.loudnessNormalization }
                .distinctUntilChanged()
                .collect {
                    applyLoudness(lastActiveVideoId)
                }
        }

        eqProcessor.update(settingsRepository.settings.value.eq)

        serviceScope.launch {
            settingsRepository.settings
                .map { it.eq }
                .distinctUntilChanged()
                .collect { eq ->
                    withContext(Dispatchers.Default) {
                        eqProcessor.update(eq)
                    }
                }
        }

        // Periodic position snapshot so process death loses at most ~10 s of playback.
        serviceScope.launch {
            while (isActive) {
                delay(10_000)
                if (loudnessAwarePlayer.isPlaying) persistSnapshot()
            }
        }

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val initialButtons = buildPlaybackControlButtons(isLiked = false)

        val loader = DownsampledBitmapLoader(this)
        bitmapLoader = loader
        mediaSession = MediaLibraryService.MediaLibrarySession.Builder(this, loudnessAwarePlayer, sessionCallback)
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(loader)
            .setMediaButtonPreferences(initialButtons)
            .setCustomLayout(initialButtons)
            .build()

        // R3: Restore persisted session in paused state (prepare() only, NEVER play())
        // guarded by Mutex + userCommandGeneration so reopening the app restores mini player & queue cleanly.
        restoreJob = serviceScope.launch {
            restoreQueueFromPersistenceLocked(autoPlay = false)
        }
    }

    private fun updateNotificationCustomLayout(isLiked: Boolean) {
        val buttons = buildPlaybackControlButtons(isLiked = isLiked)
        mediaSession?.setMediaButtonPreferences(buttons)
        mediaSession?.setCustomLayout(buttons)
    }

    /**
     * Canonical session teardown shared by Notification X (`COMMAND_CLOSE`),
     * Lock Screen X (`COMMAND_CLOSE`), Widget X (`ACTION_STOP`), and Mini Player swipe-down.
     */
    private fun stopAndClearSession() {
        notifyUserQueueCommand()
        sessionClearedByUser = true
        lastRestoredSnapshotSignature = null
        restoreJob?.cancel()
        restoreJob = null
        cancelIdleTimeout()
        streamErrorRetryJob?.cancel()
        streamErrorRetryJob = null
        stopWidgetProgressTicker()
        volumeRampJob?.cancel()
        volumeRampJob = null
        activePlayCountJob?.cancel()
        activePlayCountJob = null

        radioSessionSeedId = null
        radioLoadedForVideoId = null
        lastRadioContinuationToken = null
        lastTransitionIndex = -1
        radioAddedIds.clear()
        lastPersistedQueueSignature = null

        lastActiveVideoId = null
        lastActiveArtist = null
        lastActiveStartTimeMs = 0L
        lastActiveSong = null
        activePlayedMs = 0L
        activePlayingSinceMs = null
        activePlayCountRecorded = false
        autoRetriedIds.clear()
        http403RetryCount.clear()
        midTrackRetryCount.clear()
        consecutiveErrorCount = 0

        player?.let { p ->
            p.stop()
            p.clearMediaItems()
        }
        playbackPersistence.clear()
        clearWidgetToEmptyState(applicationContext)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun restoreQueueFromPersistenceLocked(
        autoPlay: Boolean,
    ): MediaSession.MediaItemsWithStartPosition? {
        val entryGeneration = userCommandGeneration.get()
        return restoreMutex.withLock {
            val currentPlayer = player ?: return@withLock null
            if (sessionClearedByUser) return@withLock null
            val snapshot = withContext(Dispatchers.IO) { playbackPersistence.load() }
                ?: return@withLock null
            if (!shouldApplyPersistedRestore(
                    entryGeneration = entryGeneration,
                    currentGeneration = userCommandGeneration.get(),
                    currentMediaItemCount = currentPlayer.mediaItemCount,
                    snapshotTrackCount = snapshot.tracks.size,
                    sessionClearedByUser = sessionClearedByUser,
                )
            ) {
                return@withLock null
            }

            radioAddedIds.addAll(
                snapshot.tracks.filter { it.source == "radio" }.map { it.videoId },
            )
            val restored = withContext(Dispatchers.IO) {
                val videoIds = snapshot.tracks.map { it.videoId }
                val localMap = videoIds.chunked(500).flatMap { chunk ->
                    libraryRepository.getSongsByIds(chunk)
                }.associateBy { it.videoId }
                snapshot.tracks.map { track ->
                    buildMediaItemWithLocal(
                        videoId = track.videoId,
                        title = track.title,
                        artist = track.artist,
                        durationSec = track.durationSec,
                        thumbnail = track.thumbnail,
                        local = localMap[track.videoId],
                    )
                }
            }
            if (!shouldApplyPersistedRestore(
                    entryGeneration = entryGeneration,
                    currentGeneration = userCommandGeneration.get(),
                    currentMediaItemCount = currentPlayer.mediaItemCount,
                    snapshotTrackCount = restored.size,
                    sessionClearedByUser = sessionClearedByUser,
                )
            ) {
                return@withLock null
            }

            val startIndex = restoredStartIndex(snapshot.index, restored.size)
            val startPos = snapshot.positionMs.coerceAtLeast(0L)
            isApplyingPersistenceRestore = true
            try {
                currentPlayer.playWhenReady = autoPlay
                currentPlayer.setMediaItems(restored, startIndex, startPos)
                currentPlayer.prepare()
                if (autoPlay) {
                    currentPlayer.play()
                } else {
                    currentPlayer.pause()
                }
            } finally {
                isApplyingPersistenceRestore = false
            }
            lastRestoredSnapshotSignature = computePersistedSnapshotSignature(snapshot)
            publishWidgetState(currentPlayer, forceStopped = !autoPlay)
            MediaSession.MediaItemsWithStartPosition(restored, startIndex, startPos)
        }
    }


    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibraryService.MediaLibrarySession? =
        mediaSession

    private val sessionCallback = object : MediaLibraryService.MediaLibrarySession.Callback {
        // Özel komutlar (CLOSE/TOGGLE_LIKE) oturumda BEYAN edilmeden controller
        // çağrılamaz — media3 aksi halde "Controller isn't allowed" ile reddeder.
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // O5: özel komutlar yalnız kendi paketimizin controller'larına ve
            // sistem medya bildirimine açılır. Dış uygulamalar standart
            // oynatıcı komutlarını alır, CLOSE/TOGGLE_LIKE göremez.
            val trusted = controller.packageName == packageName ||
                session.isMediaNotificationController(controller)
            val sessionCommands =
                if (trusted) {
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(COMMAND_CLOSE, Bundle.EMPTY))
                        .add(SessionCommand(COMMAND_TOGGLE_LIKE, Bundle.EMPTY))
                        .build()
                } else {
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                }
            val resultBuilder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
            if (session.isMediaNotificationController(controller)) {
                val currentId = player?.currentMediaItem?.mediaId
                val buttons = buildPlaybackControlButtons(
                    isLiked = currentId != null && likedIdsCache.contains(currentId),
                )
                resultBuilder
                    .setMediaButtonPreferences(buttons)
                    .setCustomLayout(buttons)
            }
            return resultBuilder.build()
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            notifyUserQueueCommand()
            sessionClearedByUser = false
            lastRestoredSnapshotSignature = null
            restoreJob?.cancel()
            // Uygulama içi akış: URI'li öğeler eski davranışla aynen geçer.
            if (mediaItems.all { it.localConfiguration?.uri != null }) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            // Android Auto / medya tarayıcısı: mediaId=videoId taşıyan, URI'siz
            // öğeler gelir. Player hattı (PlayerDataSourceFactory) URI host'undan
            // videoId okur; öğeleri mevcut buildMediaItem yolundan URI'li forma
            // çevir. Browsable kategori öğeleri de burada çocuklarına açılır.
            return serviceScope.future(Dispatchers.IO) {
                try {
                    val enriched = enrichAutoMediaItems(mediaItems, startIndex)
                    MediaSession.MediaItemsWithStartPosition(
                        enriched.items,
                        enriched.startIndex,
                        startPositionMs,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
                }
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            notifyUserQueueCommand()
            sessionClearedByUser = false
            restoreJob?.cancel()
            // Uygulama içi akış: URI'li öğeler eski davranışla aynen geçer.
            if (mediaItems.all { it.localConfiguration?.uri != null }) {
                return super.onAddMediaItems(mediaSession, controller, mediaItems)
            }
            // Android Auto kökenli URI'siz öğeler: mevcut buildMediaItem
            // hattından URI'li forma çevir (bkz. onSetMediaItems notu).
            return serviceScope.future(Dispatchers.IO) {
                try {
                    enrichAutoMediaItems(mediaItems, 0).items.toMutableList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mediaItems
                }
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            // O5: ikinci savunma katmanı — komut beyan edilse bile yabancı
            // paket/controller özel komutu çalıştıramaz.
            val trusted = controller.packageName == packageName ||
                session.isMediaNotificationController(controller)
            if (!trusted) {
                return com.google.common.util.concurrent.Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED),
                )
            }
            when (customCommand.customAction) {
                COMMAND_CLOSE -> {
                    stopAndClearSession()
                }
                COMMAND_TOGGLE_LIKE -> {
                    val item = player?.currentMediaItem
                    if (item != null && DeviceAudioMediaId.decode(item.mediaId) == null) {
                        serviceScope.launch {
                            val song = com.ysiken.music.domain.model.Song(
                                videoId = item.mediaId,
                                title = item.mediaMetadata.title?.toString().orEmpty(),
                                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                                durationSec = (item.mediaMetadata.durationMs ?: 0) / 1000,
                                thumbnail = item.mediaMetadata.artworkUri?.toString().orEmpty(),
                            )
                            val newLiked = libraryRepository.toggleLike(song)
                            // Kalp ikonu: collect'i BEKLEME — toggle'ın dönüş
                            // değeriyle cache'i anında güncelle (yarış fix'i).
                            likedIdsCache = if (newLiked) {
                                likedIdsCache + song.videoId
                            } else {
                                likedIdsCache - song.videoId
                            }
                            updateNotificationCustomLayout(newLiked)
                            publishWidgetState(player)
                        }
                    }
                }
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

    override fun onPlaybackResumption(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        notifyUserQueueCommand()
        sessionClearedByUser = false
        restoreJob?.cancel()
        return serviceScope.future(Dispatchers.IO) {
            val result = withTimeoutOrNull(3_500L) {
                restoreMutex.withLock {
                    val snapshot = playbackPersistence.load()
                    if (snapshot != null && snapshot.tracks.isNotEmpty()) {
                        val snapshotSignature = computePersistedSnapshotSignature(snapshot)
                        val alreadyLoaded = withContext(Dispatchers.Main.immediate) {
                            val currentPlayer = player
                            if (currentPlayer != null &&
                                currentPlayer.mediaItemCount > 0 &&
                                lastRestoredSnapshotSignature == snapshotSignature
                            ) {
                                val existingItems = (0 until currentPlayer.mediaItemCount).map {
                                    currentPlayer.getMediaItemAt(it)
                                }
                                MediaSession.MediaItemsWithStartPosition(
                                    existingItems,
                                    currentPlayer.currentMediaItemIndex.coerceIn(0, existingItems.lastIndex),
                                    currentPlayer.currentPosition.coerceAtLeast(0L),
                                )
                            } else {
                                null
                            }
                        }
                        if (alreadyLoaded != null) {
                            return@withLock alreadyLoaded
                        }

                        val videoIds = snapshot.tracks.map { it.videoId }
                        withContext(Dispatchers.Main.immediate) {
                            radioAddedIds.addAll(
                                snapshot.tracks.filter { it.source == "radio" }.map { it.videoId },
                            )
                        }
                        val localMap = videoIds.chunked(500).flatMap { chunk ->
                            libraryRepository.getSongsByIds(chunk)
                        }.associateBy { it.videoId }
                        val restored = snapshot.tracks.map { track ->
                            buildMediaItemWithLocal(
                                videoId = track.videoId,
                                title = track.title,
                                artist = track.artist,
                                durationSec = track.durationSec,
                                thumbnail = track.thumbnail,
                                local = localMap[track.videoId],
                            )
                        }
                        lastRestoredSnapshotSignature = snapshotSignature
                        MediaSession.MediaItemsWithStartPosition(
                            restored,
                            // P1-b — restore TAM kuyruk: persisted track'lerin tümü
                            // yukarıda 1:1 inşa edildi; index güvenli clamp'le döner.
                            restoredStartIndex(snapshot.index, restored.size),
                            snapshot.positionMs.coerceAtLeast(0),
                        )
                    } else {
                        val recent = libraryRepository.recentlyPlayed(1).first().firstOrNull()
                            ?: libraryRepository.downloadedSongs().first().firstOrNull()
                        val items = recent?.let {
                            listOf(buildMediaItem(it.videoId, it.title, it.artist, it.durationSec, it.thumbnail))
                        } ?: emptyList()
                        MediaSession.MediaItemsWithStartPosition(items, 0, 0)
                    }
                }
            }
            result ?: MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0)
        }
    }

    // --- Android Auto / medya tarayıcısı kütüphane ağacı ---
    // ROOT altında 4 kategori; kategori ve playlist:<id> çocukları
    // LibraryRepository akışlarından ilk değerle okunur (ek ağ çağrısı yok).

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        controller: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        return com.google.common.util.concurrent.Futures.immediateFuture(
            LibraryResult.ofItem(
                categoryMediaItem(AutoBrowseTree.ROOT_ID, "Ysiken Music"),
                params,
            ),
        )
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        controller: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return serviceScope.future(Dispatchers.IO) {
            try {
                LibraryResult.ofItemList(
                    pageSlice(libraryChildrenOf(parentId), page, pageSize),
                    params,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_IO, params)
            }
        }
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        controller: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        return serviceScope.future(Dispatchers.IO) {
            try {
                val item = libraryItemOf(mediaId)
                if (item != null) {
                    LibraryResult.ofItem(
                        item,
                        MediaLibraryService.LibraryParams.Builder().build(),
                    )
                } else {
                    LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LibraryResult.ofError<MediaItem>(SessionError.ERROR_IO)
            }
        }
    }
    }

    /**
     * Auto browse ağacı: parentId'ye göre çocuk liste (sayfalamasız tam liste).
     * Bilinmeyen parent için boş liste döner; tarayıcılar bunu boş klasör sayar.
     */
    private suspend fun libraryChildrenOf(parentId: String): List<MediaItem> {
        return when (parentId) {
            AutoBrowseTree.ROOT_ID -> listOf(
                categoryMediaItem(AutoBrowseTree.FAVORITES_ID, "Beğenilenler"),
                categoryMediaItem(AutoBrowseTree.DOWNLOADS_ID, "İndirilenler"),
                categoryMediaItem(AutoBrowseTree.PLAYLISTS_ID, "Çalma listeleri"),
                categoryMediaItem(AutoBrowseTree.HISTORY_ID, "Geçmiş"),
            )
            AutoBrowseTree.FAVORITES_ID ->
                libraryRepository.likedSongs().first().map { songToAutoMediaItem(it) }
            AutoBrowseTree.DOWNLOADS_ID ->
                libraryRepository.downloadedSongs().first().map { songToAutoMediaItem(it) }
            AutoBrowseTree.PLAYLISTS_ID ->
                libraryRepository.playlists().first().map { playlist ->
                    categoryMediaItem(AutoBrowseTree.playlistMediaId(playlist.id), playlist.name)
                }
            AutoBrowseTree.HISTORY_ID ->
                libraryRepository.recentlyPlayed(50).first().map { songToAutoMediaItem(it) }
            else -> {
                val playlistId = AutoBrowseTree.playlistIdOf(parentId)
                if (playlistId != null) {
                    libraryRepository.playlistSongs(playlistId).first()
                        .map { songToAutoMediaItem(it) }
                } else {
                    emptyList()
                }
            }
        }
    }

    /** Tekil öğe çözümü (onGetItem): kategori, playlist veya videoId'li şarkı; yoksa null. */
    private suspend fun libraryItemOf(mediaId: String): MediaItem? {
        return when (mediaId) {
            AutoBrowseTree.ROOT_ID ->
                categoryMediaItem(AutoBrowseTree.ROOT_ID, "Ysiken Music")
            AutoBrowseTree.FAVORITES_ID ->
                categoryMediaItem(AutoBrowseTree.FAVORITES_ID, "Beğenilenler")
            AutoBrowseTree.DOWNLOADS_ID ->
                categoryMediaItem(AutoBrowseTree.DOWNLOADS_ID, "İndirilenler")
            AutoBrowseTree.PLAYLISTS_ID ->
                categoryMediaItem(AutoBrowseTree.PLAYLISTS_ID, "Çalma listeleri")
            AutoBrowseTree.HISTORY_ID ->
                categoryMediaItem(AutoBrowseTree.HISTORY_ID, "Geçmiş")
            else -> {
                val playlistId = AutoBrowseTree.playlistIdOf(mediaId)
                if (playlistId != null) {
                    val name = libraryRepository.playlistById(playlistId)?.name
                        ?: "Çalma listesi"
                    categoryMediaItem(mediaId, name)
                } else {
                    libraryRepository.songById(mediaId)?.let { songToAutoMediaItem(it) }
                }
            }
        }
    }

    /** Sayfalama: pageSize <= 0 ise tümü; değilse page*pageSize dilimi. */
    private fun pageSlice(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (pageSize <= 0) return items
        val from = (page.coerceAtLeast(0) * pageSize).coerceAtMost(items.size)
        return items.subList(from, minOf(from + pageSize, items.size))
    }

    private data class EnrichedQueue(val items: List<MediaItem>, val startIndex: Int)

    /**
     * Auto kökenli (URI'siz) öğeleri oynatılabilir forma çevirir: browsable
     * kategoriler çocuklarına açılır, şarkılar mevcut buildMediaItem hattıyla
     * URI'li öğeye dönüşür. URI'li öğeler aynen kalır. Başlangıç indeksi,
     * orijinal işaretli öğenin genişletilmiş listedeki ilk karşılığına taşınır.
     */
    private suspend fun enrichAutoMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
    ): EnrichedQueue {
        if (mediaItems.isEmpty()) return EnrichedQueue(emptyList(), 0)
        val clampedStart = startIndex.coerceIn(0, mediaItems.lastIndex)
        val out = mutableListOf<MediaItem>()
        var newStartIndex = -1
        mediaItems.forEachIndexed { index, item ->
            if (index == clampedStart) newStartIndex = out.size
            out.addAll(expandAutoMediaItem(item))
        }
        val resolvedStart = when {
            out.isEmpty() -> 0
            newStartIndex >= 0 -> newStartIndex.coerceAtMost(out.lastIndex)
            else -> 0
        }
        return EnrichedQueue(out, resolvedStart)
    }

    private suspend fun expandAutoMediaItem(item: MediaItem, depth: Int = 0): List<MediaItem> {
        if (item.localConfiguration?.uri != null || depth > 3) return listOf(item)
        val metadata = item.mediaMetadata
        if (metadata.isBrowsable == true) {
            return libraryChildrenOf(item.mediaId)
                .flatMap { expandAutoMediaItem(it, depth + 1) }
        }
        val local = try {
            libraryRepository.songById(item.mediaId)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        return listOf(
            buildMediaItemWithLocal(
                videoId = item.mediaId,
                title = metadata.title?.toString().orEmpty(),
                artist = metadata.artist?.toString().orEmpty(),
                durationSec = (metadata.durationMs ?: 0L) / 1000L,
                thumbnail = metadata.artworkUri?.toString().orEmpty(),
                local = local,
            ),
        )
    }

    private var widgetProgressJob: Job? = null

    private fun isScreenInteractive(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false

    private fun flushWidgetProgress() {
        val current = player ?: return
        if (!current.isPlaying) return
        val duration = current.duration
        if (duration > 0L) {
            com.ysiken.music.ui.widget.MediaWidgetBridge.updateProgress(
                applicationContext,
                current.currentPosition.coerceAtLeast(0L),
                duration,
            )
        }
    }

    /**
     * Oynatıcının güncel state'ini widget'a tam render olarak yazar.
     * [forceStopped] true iken pause/stop/ended yollarında `isPlaying=false`
     * garantilenir; generation koruması eski async render'ın kazanmasını engeller.
     */
    private fun publishWidgetState(
        source: Player? = player,
        forceStopped: Boolean = false,
    ) {
        val p = source
        if (p == null) {
            if (forceStopped) {
                com.ysiken.music.ui.widget.MediaWidgetBridge.stopNow(applicationContext)
            }
            return
        }
        val durationMs = p.duration.takeIf { it > 0L } ?: 0L
        val nextTrackTitle = if (p.hasNextMediaItem()) {
            runCatching {
                p.getMediaItemAt(p.nextMediaItemIndex).mediaMetadata.title?.toString()
            }.getOrNull()
        } else {
            null
        }
        com.ysiken.music.ui.widget.MediaWidgetBridge.update(
            applicationContext,
            p.currentMediaItem?.mediaMetadata?.title?.toString(),
            p.currentMediaItem?.mediaMetadata?.artist?.toString(),
            p.currentMediaItem?.mediaMetadata?.artworkUri?.toString(),
            if (forceStopped) false else p.isPlaying,
            isLiked = likedIdsCache.contains(p.currentMediaItem?.mediaId),
            nextTrackTitle = nextTrackTitle ?: "Kuyrukta parça yok",
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = durationMs,
        )
    }

    /**
     * Servis kapanışı / task removal / controller disconnect için senkron
     * "durdu" render'ı. Chronometer'ın `started=false` almasını garanti eder.
     */
    private fun renderWidgetStoppedNow() {
        val p = player
        com.ysiken.music.ui.widget.MediaWidgetBridge.stopNow(
            applicationContext,
            positionMs = p?.currentPosition?.coerceAtLeast(0L),
            durationMs = p?.duration?.takeIf { it > 0L },
        )
    }

    private fun beginActivePlayback() {
        if (activePlayingSinceMs != null) return
        val song = lastActiveSong ?: return
        activePlayingSinceMs = SystemClock.elapsedRealtime()
        if (activePlayCountRecorded) return

        val remainingMs =
            (meaningfulPlaybackThresholdMs(song.durationSec * 1000L) - activePlayedMs).coerceAtLeast(0L)
        activePlayCountJob?.cancel()
        activePlayCountJob = serviceScope.launch {
            delay(remainingMs)
            if (player?.isPlaying == true &&
                player?.currentMediaItem?.mediaId == song.videoId &&
                currentActivePlayedMs() >= meaningfulPlaybackThresholdMs(song.durationSec * 1000L)
            ) {
                recordActivePlayCount()
            }
        }
    }

    private fun currentActivePlayedMs(): Long =
        activePlayedMs + (activePlayingSinceMs?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) } ?: 0L)

    private fun pauseActivePlayback() {
        activePlayingSinceMs?.let { startedAt ->
            activePlayedMs += (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
        }
        activePlayingSinceMs = null
        activePlayCountJob?.cancel()
        activePlayCountJob = null
        recordActivePlayCount()
    }

    private fun recordActivePlayCount() {
        val song = lastActiveSong ?: return
        if (DeviceAudioMediaId.decode(song.videoId) != null ||
            activePlayCountRecorded ||
            !isMeaningfulPlayback(activePlayedMs, song.durationSec * 1000L)
        ) return

        activePlayCountRecorded = true
        val source = lastActiveSource
        activePlayWriteJob = serviceScope.launch(Dispatchers.IO) {
            libraryRepository.recordPlay(song, source)
        }
    }

    private fun startWidgetProgressTicker() {
        if (!com.ysiken.music.ui.widget.MediaWidgetBridge.hasActiveWidgets(applicationContext)) return
        if (!isScreenInteractive()) {
            flushWidgetProgress()
            return
        }
        if (widgetProgressJob?.isActive == true) return
        widgetProgressJob = serviceScope.launch {
            var ticks = 0
            while (isActive) {
                if (!com.ysiken.music.ui.widget.MediaWidgetBridge.hasActiveWidgets(applicationContext)) break
                val p = player
                if (p == null || !p.isPlaying) {
                    // Ticker dururken son bir kez "durdu" tam render'ı gönder.
                    publishWidgetState(p, forceStopped = true)
                    break
                }
                if (!isScreenInteractive()) {
                    flushWidgetProgress()
                    break
                }
                val pos = p.currentPosition
                val dur = p.duration
                if (dur > 0L) {
                    ticks++
                    if (ticks % WIDGET_FULL_RECONCILE_TICKS == 0) {
                        // 1 Hz kısmi güncelleme yerine periyodik tam reconcile:
                        // chronometer base'i ve süre metni yeniden senkronlanır.
                        publishWidgetState(p)
                    } else {
                        com.ysiken.music.ui.widget.MediaWidgetBridge.updateProgress(
                            applicationContext,
                            pos.coerceAtLeast(0L),
                            dur
                        )
                    }
                }
                delay(1000L)
            }
        }
    }

    private fun stopWidgetProgressTicker() {
        widgetProgressJob?.cancel()
        widgetProgressJob = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            com.ysiken.music.ui.widget.MediaWidgetProvider.ACTION_PLAY_PAUSE -> {
                player?.let { p ->
                    if (p.playbackState == Player.STATE_IDLE) {
                        p.prepare()
                        p.play()
                    } else if (p.isPlaying) {
                        p.pause()
                    } else {
                        p.play()
                    }
                }
            }
            com.ysiken.music.ui.widget.MediaWidgetProvider.ACTION_STOP -> {
                stopAndClearSession()
            }
            com.ysiken.music.ui.widget.MediaWidgetProvider.ACTION_NEXT -> {
                player?.let { p ->
                    if (p.hasNextMediaItem()) p.seekToNextMediaItem() else p.seekToDefaultPosition()
                }
            }
            com.ysiken.music.ui.widget.MediaWidgetProvider.ACTION_PREV -> {
                player?.let { p ->
                    if (p.currentPosition > 3000L || !p.hasPreviousMediaItem()) p.seekTo(0L) else p.seekToPreviousMediaItem()
                }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private var idleJob: Job? = null

    /**
     * FIX-4/3.3 — Son yazılan kuyruk penceresinin imzası. İmza değişmediyse
     * tam kuyruk JSON'u yeniden üretilmez; yalnızca index/pozisyon yazılır.
     * Tek IO thread'i ile yazımlar sıraya alınır (eski kuyruğun yeni kuyruğu
     * ezmesi engellenir).
     */
    @Volatile
    private var lastPersistedQueueSignature: Long? = null

    /** P2 (perf-audit) — pencere öğelerini timeline kimliği değişene kadar tutar. */
    private val queueWindowCache = PlaybackWindowCache<MediaItem>()

    /**
     * Servis yıkılsa bile son snapshot'ın tamamlanması için bağımsız IO scope.
     * `serviceScope.cancel()` bu scope'u etkilemez; işler kısa ömürlüdür.
     */
    private val snapshotScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private fun cancelIdleTimeout() {
        idleJob?.cancel()
        idleJob = null
    }

    private fun startIdleTimeout() {
        idleJob?.cancel()
        idleJob = serviceScope.launch {
            delay(15 * 60 * 1000L) // 15 dakika boşta kalma süresi
            val p = player
            if (p != null && !p.isPlaying && !p.playWhenReady) {
                android.util.Log.i("PlaybackService", "15 dakikalık boşta kalma süresi doldu, servis sonlandırılıyor.")
                stopSelf()
            }
        }
    }

    private val persistenceListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // Snapshot on every pause so the saved position is fresh when the
            // process dies with the app in background.
            if (!isPlaying) {
                stopWidgetProgressTicker()
                persistSnapshot()
                // Pause/stop/şarkı bitişi: chronometer'ı started=false ile durdur.
                publishWidgetState(player, forceStopped = true)
                startIdleTimeout()
            } else {
                cancelIdleTimeout()
                startWidgetProgressTicker()
            }
        }
    }

    /**
     * FIX-4/3.3 — 10 sn'lik periyodik turda kuyruk değişmediyse tam JSON yerine
     * yalnızca [com.ysiken.music.data.player.PlaybackPersistence.savePosition]
     * çalışır. Kuyruk değiştiğinde main thread'de sadece MediaItem referansları
     * toplanır; map + JSON serialize + SharedPreferences yazımı IO'da yapılır.
     */
    private fun persistSnapshot() {
        if (sessionClearedByUser) return
        val current = player ?: return
        val itemCount = current.mediaItemCount
        if (itemCount == 0) return

        // P1-b — TAM kuyruk persist: pencere artık kuyruğun tümünü kapsar
        // (eski MAX_PERSISTED_ITEMS=200 / ±100'lük pencere kaldırıldı; 500'lük
        // kuyruk process-death sonrası ≤200'e iniyordu). Büyük kuyrukta
        // boyut/binder riski her parça için yalnız gerekli alanlar saklanarak
        // ve MediaItem'ların onPlaybackResumption'da yeniden inşasıyla
        // azaltılır. Safe yardımcı: computePersistWindow (kontrat testli).
        val window = computePersistWindow(itemCount, current.currentMediaItemIndex)
        val from = window.from
        val to = window.to
        val currentPos = current.currentPosition.coerceAtLeast(0)
        val relativeIndex = window.relativeIndex

        val currentVideoId = current.currentMediaItem?.mediaId
        val currentSource = lastActiveSource
        val radioIds = radioAddedIds.toSet()
        // P2 (perf-audit) — pencere öğeleri timeline kimliği değişmedikçe
        // önbellekten gelir: 10 sn'lik boş turlarda ve şarkı geçişlerinde N adet
        // getMediaItemAt yeniden koşmaz; değişen kuyrukta öğeler imza ve persist
        // listesi için İKİ kez okunmaz.
        val windowSnapshot = queueWindowCache.snapshotFor(
            timelineIdentity = current.currentTimeline,
            itemCount = itemCount,
            from = from,
            to = to,
            idOf = { item -> item.mediaId },
            readItem = { index -> current.getMediaItemAt(index) },
        )
        val signature = computeQueueSignature(
            mediaIds = windowSnapshot.mediaIds,
            itemCount = itemCount,
            from = from,
            currentVideoId = currentVideoId,
            currentSource = currentSource,
            radioIds = radioIds,
        )
        if (signature == lastPersistedQueueSignature) {
            // Kuyruk aynı: tam kuyruk JSON üretimi ve serialize tamamen atlanır.
            snapshotScope.launch {
                if (sessionClearedByUser) return@launch
                runCatching { playbackPersistence.savePosition(relativeIndex, currentPos) }
            }
            return
        }

        // Kuyruk değişti: öğeler önbellekten gelir (main thread'de yeniden binder
        // okuması yok); map + serialize IO'da yapılır.
        lastPersistedQueueSignature = signature
        val items = windowSnapshot.items

        snapshotScope.launch {
            if (sessionClearedByUser) return@launch
            val written = runCatching {
                val tracks = items.map { item ->
                    com.ysiken.music.data.player.PlaybackPersistence.PersistedTrack(
                        videoId = item.mediaId,
                        title = item.mediaMetadata.title?.toString().orEmpty(),
                        artist = item.mediaMetadata.artist?.toString().orEmpty(),
                        durationSec = (item.mediaMetadata.durationMs ?: 0) / 1000,
                        thumbnail = item.mediaMetadata.artworkUri?.toString().orEmpty(),
                        source = playbackSourceFor(
                            item.mediaId,
                            currentVideoId,
                            currentSource,
                            radioIds,
                        ),
                    )
                }
                if (sessionClearedByUser) return@launch
                playbackPersistence.save(
                    com.ysiken.music.data.player.PlaybackPersistence.PersistedPlayback(
                        tracks = tracks,
                        index = relativeIndex,
                        positionMs = currentPos,
                        savedAt = System.currentTimeMillis(),
                    ),
                )
            }.isSuccess
            // Yazım başarısızsa imzayı sıfırla; sonraki turda tam snapshot yeniden denenir.
            if (!written) lastPersistedQueueSignature = null
        }
    }

    private var consecutiveErrorCount = 0

    @androidx.annotation.VisibleForTesting
    internal fun getPlayerForTest(): Player? = player

    @androidx.annotation.VisibleForTesting
    internal fun dispatchPlayerErrorForTest(error: androidx.media3.common.PlaybackException) {
        playerListener.onPlayerError(error)
    }

    private val playerListener = object : Player.Listener {

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // Klip merge hattının kök neden teşhisi için (geçici log — §4.4 temizliğinde bakılır)
            android.util.Log.w("PlaybackService", "player error: ${error.errorCodeName}: ${error.cause?.message}", error)

            val p = player ?: return
            val item = p.currentMediaItem
            val videoId = item?.mediaId.orEmpty()
            val scheme = item?.localConfiguration?.uri?.scheme
            val isRemoteStream = scheme == PlayerDataSourceFactory.SCHEME ||
                scheme == PlayerDataSourceFactory.MERGE_SCHEME
            val networkState = connectivityPolicy.currentState()
            val decision = classifyMidTrackRecovery(
                errorCode = error.errorCode,
                httpResponseCode = extractHttpResponseCode(error),
                causeMessages = collectCauseMessages(error),
                isRemoteStream = isRemoteStream,
                networkState = networkState,
                attemptCount = if (videoId.isNotBlank()) midTrackRetryCount.getOrDefault(videoId, 0) else 0,
                maxRetries = MAX_MID_TRACK_RETRIES,
                playWhenReady = p.playWhenReady,
            )

            when (decision.action) {
                MidTrackRecoveryAction.PAUSE_AND_AWAIT_NETWORK -> {
                    if (videoId.isNotBlank()) {
                        midTrackRetryCount[videoId] = decision.nextAttemptCount
                    }
                    val shouldPlay = decision.preservePlayWhenReady
                    val savedPos = p.currentPosition.coerceAtLeast(0L)
                    p.pause()
                    streamErrorRetryJob?.cancel()
                    streamErrorRetryJob = serviceScope.launch {
                        val regainedNetwork = withTimeoutOrNull(TRANSIENT_OFFLINE_WAIT_MS) {
                            connectivityPolicy.state.first {
                                it != com.ysiken.music.core.network.EffectiveNetworkState.OFFLINE_AUTO
                            }
                        }
                        val current = player ?: return@launch
                        if (videoId.isNotBlank() && current.currentMediaItem?.mediaId != videoId) return@launch
                        if (regainedNetwork == com.ysiken.music.core.network.EffectiveNetworkState.OFFLINE_FORCED) {
                            skipAfterUnrecoverableOffline(current)
                            return@launch
                        }
                        if (regainedNetwork != null && videoId.isNotBlank()) {
                            dataSourceFactory.invalidate(videoId)
                            val pos = maxOf(savedPos, current.currentPosition.coerceAtLeast(0L))
                            if (pos > 0L) current.seekTo(pos)
                            current.prepare()
                            if (shouldPlay) current.play()
                        }
                    }
                    return
                }
                MidTrackRecoveryAction.RETRY_IN_PLACE -> {
                    if (videoId.isNotBlank()) {
                        midTrackRetryCount[videoId] = decision.nextAttemptCount
                        val httpCode = extractHttpResponseCode(error)
                        if (httpCode == 403 || httpCode == 410) {
                            http403RetryCount[videoId] = decision.nextAttemptCount
                        }
                        if (decision.invalidateUrl) {
                            dataSourceFactory.invalidate(videoId)
                        }
                        if (decision.clearIncompleteCache) {
                            cacheManager.clearIncomplete(videoId)
                        }
                        val shouldPlay = decision.preservePlayWhenReady
                        val savedPos = p.currentPosition.coerceAtLeast(0L)
                        streamErrorRetryJob?.cancel()
                        streamErrorRetryJob = serviceScope.launch {
                            delay(decision.retryDelayMs)
                            val current = player ?: return@launch
                            if (current.currentMediaItem?.mediaId != videoId) return@launch
                            if (current.playbackState == Player.STATE_READY || current.isPlaying) return@launch
                            android.util.Log.w(
                                "PlaybackService",
                                "mid-track recovery retry: $videoId (attempt=${decision.nextAttemptCount}, clearCache=${decision.clearIncompleteCache}, shouldPlay=$shouldPlay)",
                            )
                            if (decision.invalidateUrl) {
                                dataSourceFactory.invalidate(videoId)
                            }
                            if (decision.clearIncompleteCache) {
                                cacheManager.clearIncomplete(videoId)
                            }
                            val pos = maxOf(savedPos, current.currentPosition.coerceAtLeast(0L))
                            if (pos > 0L) {
                                current.seekTo(pos)
                            }
                            current.prepare()
                            if (shouldPlay) {
                                current.play()
                            }
                        }
                        return
                    }
                }
                MidTrackRecoveryAction.SKIP_NEXT -> Unit
            }

            if (!isEffectiveOffline() && maybeAutoRetryResolveError(error)) {
                return
            }

            // Cross-track Circuit Breaker: aynı parçadaki yerinde kurtarma denemeleri (RETRY_IN_PLACE /
            // maybeAutoRetryResolveError) sayacı artırmaz; kurtarma tükendikten sonra ardışık
            // 4 parça başarısız olursa sonsuz atlama döngüsünü kesmek için oynatıcı durdurulur.
            consecutiveErrorCount++
            if (consecutiveErrorCount >= MAX_CONSECUTIVE_TRACK_ERRORS) {
                android.util.Log.e("PlaybackService", "Circuit breaker: 4 ardışık hata, oynatıcı durduruluyor")
                consecutiveErrorCount = 0
                p.pause()
                return
            }

            if (isEffectiveOffline()) {
                skipAfterUnrecoverableOffline(p)
                return
            }

            if (p.hasNextMediaItem()) {
                val shouldPlay = p.playWhenReady
                android.util.Log.w("PlaybackService", "Akış/dosya hatası kurtarılamadı, sıradaki parçaya geçiliyor: ${p.currentMediaItem?.mediaId} (playWhenReady=$shouldPlay)")
                p.seekToNextMediaItem()
                p.prepare()
                if (shouldPlay) {
                    p.play()
                }
            } else {
                // Sırada başka parça kalmadı veya son parçada hata alındı:
                // Offline radyo veya ara sıra genişletme (allowIntermediate = true) ile kuyruğu genişlet
                val vid = p.currentMediaItem?.mediaId.orEmpty().ifEmpty { lastActiveVideoId.orEmpty() }
                if (vid.isNotEmpty()) {
                    serviceScope.launch {
                        maybeLoadRadio(vid, allowIntermediate = true)
                        if (p.hasNextMediaItem()) {
                            val shouldPlay = p.playWhenReady
                            p.seekToNextMediaItem()
                            p.prepare()
                            if (shouldPlay) {
                                p.play()
                            }
                        }
                    }
                }
            }
        }

        private fun skipAfterUnrecoverableOffline(p: Player) {
            p.currentMediaItem?.let { _offlineBlockedEvents.tryEmit(songOf(it)) }
            val nextIndex = findNextPlayableOfflineIndex(p.currentMediaItemIndex, forward = true)
            if (nextIndex != null) {
                val shouldPlay = p.playWhenReady
                p.seekTo(nextIndex, 0L)
                p.prepare()
                if (shouldPlay) {
                    p.play()
                }
            } else {
                // Kuyruk sonu ve kalan parça yok: yerel radyo ile genişletmeyi dene
                serviceScope.launch {
                    val vid = p.currentMediaItem?.mediaId.orEmpty()
                    maybeLoadRadio(vid, allowIntermediate = true)
                    val postRadioNext = findNextPlayableOfflineIndex(p.currentMediaItemIndex, forward = true)
                    if (postRadioNext != null) {
                        val shouldPlay = p.playWhenReady
                        p.seekTo(postRadioNext, 0L)
                        p.prepare()
                        if (shouldPlay) {
                            p.play()
                        }
                    } else {
                        p.pause()
                    }
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                consecutiveErrorCount = 0
                player?.currentMediaItem?.mediaId?.let {
                    autoRetriedIds.remove(it)
                    http403RetryCount.remove(it)
                    midTrackRetryCount.remove(it)
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                // Şarkı başarıyla çalmaya başladığında hata sayacı sıfırlanır
                consecutiveErrorCount = 0
                beginActivePlayback()
            } else {
                pauseActivePlayback()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            pauseActivePlayback()
            val prevId = lastActiveVideoId
            val prevArtist = lastActiveArtist
            val prevStart = lastActiveStartTimeMs
            if (!prevId.isNullOrBlank() && DeviceAudioMediaId.decode(prevId) == null && prevStart > 0L) {
                val elapsed = System.currentTimeMillis() - prevStart
                if (elapsed < 20_000L) {
                    feedbackRepository.recordSkip(prevId, prevArtist.orEmpty())
                } else {
                    feedbackRepository.recordPlay(prevId, prevArtist.orEmpty())
                }
            }

            val item = mediaItem ?: return
            val videoId = item.mediaId
            if (!isApplyingPersistenceRestore) {
                sessionClearedByUser = false
            }
            // P3 — yeni oynatma oturumu (PLAYLIST_CHANGED) http403RetryCount'ı
            // sıfırlar; diğer geçişlerde yalnız girilen parçanın sayacı temizlenir.
            apply403RetryCounterTransition(http403RetryCount, reason, videoId)
            apply403RetryCounterTransition(midTrackRetryCount, reason, videoId)

            val p = player
            val currentIndex = p?.currentMediaItemIndex ?: -1
            val forward = when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> true
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> {
                    lastTransitionIndex = -1
                    true
                }
                else -> lastTransitionIndex < 0 || currentIndex >= lastTransitionIndex
            }
            lastTransitionIndex = currentIndex

            if (isEffectiveOffline() &&
                DeviceAudioMediaId.decode(videoId) == null &&
                !dataSourceFactory.isPlayableOffline(videoId)
            ) {
                _offlineBlockedEvents.tryEmit(songOf(item))
                lastActiveVideoId = null
                lastActiveSong = null
                activePlayedMs = 0L
                activePlayCountRecorded = false
                lastActiveStartTimeMs = 0L
                // FAZ 1: onMediaItemTransition içindeki reaktif seekTo kaldırıldı.
                // Reaktif seekTo doğrudan yeni bir transition tetikleyip forward yönünü tersine çeviriyor
                // ve iki parça arasında bouncing sekme döngüsü yaratıyordu.
                // Atlatma ve hata yönetimi onPlayerError hattındaki circuit breaker'a devredilmiştir.
                return
            }

            val song = songOf(item)
            val source = if (videoId in radioAddedIds) "radio" else "user"

            lastActiveVideoId = videoId
            lastActiveArtist = song.artist
            lastActiveSong = song
            lastActiveSource = source
            activePlayedMs = 0L
            activePlayCountRecorded = false
            lastActiveStartTimeMs = System.currentTimeMillis()

            applyLoudness(videoId)
            updateNotificationCustomLayout(likedIdsCache.contains(videoId))

            serviceScope.launch {
                if (!isApplyingPersistenceRestore && DeviceAudioMediaId.decode(videoId) == null) {
                    maybeLoadRadio(videoId)
                }
                persistSnapshot()
            }
            if (player?.isPlaying == true) beginActivePlayback()
        }


        /** Medya widget'ı event-driven güncelleme (3 boyut + palet + seekbar köprüsü). */
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_TRACKS_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                )
            ) {
                if (player.isPlaying) {
                    startWidgetProgressTicker()
                } else {
                    stopWidgetProgressTicker()
                }
                updateNotificationCustomLayout(likedIdsCache.contains(player.currentMediaItem?.mediaId))
                publishWidgetState(player)
            }
        }

        /**
         * "Akış çözümlenemedi" (Innertube playability red'i → ResolvingDataSource
         * IOException) ExoPlayer'ı ERROR'a düşürür; kullanıcıya "şarkı
         * başlatılamıyor" yaşanmasın diye red'ten ~6 sn sonra AYNI parça bir
         * kez otomatik yeniden hazırlanır (visitorData tazelemesi Innertube
         * player() içinde yapılır). Sonsuz döngü YASAK: her parça için en
         * fazla 1 otomatik deneme — [autoRetriedIds] işaretler, sonrası
         * kullanıcıya bırakılır.
         */
        private fun maybeAutoRetryResolveError(error: androidx.media3.common.PlaybackException): Boolean {
            val p = player ?: return false
            val item = p.currentMediaItem ?: return false
            val videoId = item.mediaId
            if (videoId.isBlank() || videoId in autoRetriedIds) return false
            val uri = item.localConfiguration?.uri ?: return false
            // Yalnız uzak akışlar (ymusic / ymusic-merge) — dosya/indirme hataları buraya girmez.
            val scheme = uri.scheme
            if (scheme != PlayerDataSourceFactory.SCHEME &&
                scheme != PlayerDataSourceFactory.MERGE_SCHEME
            ) return false
            val isHttpExpireOrForbidden = generateSequence(error as Throwable?) { it.cause }.any { cause ->
                when (cause) {
                    is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException ->
                        cause.responseCode == 403 || cause.responseCode == 410
                    else -> {
                        val msg = cause.message.orEmpty()
                        msg.contains("Response code: 403") ||
                            msg.contains("Response code: 410") ||
                            msg.contains("403 Forbidden", ignoreCase = true) ||
                            msg.contains("410 Gone", ignoreCase = true)
                    }
                }
            } || error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS

            val causeChain = generateSequence(error as Throwable?) { it.cause }
                .mapNotNull { it.message }
                .toList()
            val isResolveFailure = causeChain.any {
                it.contains("Akış çözümlenemedi") || it.contains("Uygun ses akışı yok")
            }

            if (!isResolveFailure && !isHttpExpireOrForbidden) return false

            if (isHttpExpireOrForbidden) {
                val retryCount = http403RetryCount.getOrDefault(videoId, 0)
                if (retryCount >= 2) return false
                http403RetryCount[videoId] = retryCount + 1
            } else {
                if (videoId in autoRetriedIds) return false
                autoRetriedIds.add(videoId)
            }

            // Süresi dolmuş akış URL'sini önbellekten temizle ki taze YouTube stream URL'si çözülsün
            dataSourceFactory.invalidate(videoId)

            val shouldPlay = p.playWhenReady
            streamErrorRetryJob?.cancel()
            streamErrorRetryJob = serviceScope.launch {
                val delayMs = if (isHttpExpireOrForbidden) {
                    if ((http403RetryCount[videoId] ?: 1) > 1) 1000L else 300L
                } else {
                    AUTO_RETRY_DELAY_MS
                }
                delay(delayMs)
                val current = player ?: return@launch
                if (current.currentMediaItem?.mediaId != videoId) return@launch
                if (current.playbackState == Player.STATE_READY || current.isPlaying) return@launch
                android.util.Log.w("PlaybackService", "auto retry stream error (403/resolve): $videoId (attempt ${http403RetryCount[videoId] ?: 1})")
                dataSourceFactory.invalidate(videoId)
                val pos = current.currentPosition
                if (pos > 0) {
                    current.seekTo(pos)
                }
                current.prepare()
                if (shouldPlay) {
                    current.play()
                }
            }
            return true
        }

    }

    private suspend fun maybeLoadRadio(videoId: String, allowIntermediate: Boolean = false) {
        if (DeviceAudioMediaId.decode(videoId) != null) return
        if (!settingsRepository.settings.value.autoplayRadio) return
        val preCurrent = player ?: return
        if (preCurrent.repeatMode == Player.REPEAT_MODE_ONE) return
        val isNearEnd = preCurrent.currentMediaItemIndex >= preCurrent.mediaItemCount - 2
        if (!isNearEnd && !allowIntermediate) return

        radioMutex.withLock {
            val current = player ?: return@withLock
            if (!settingsRepository.settings.value.autoplayRadio) return@withLock
            if (current.repeatMode == Player.REPEAT_MODE_ONE) return@withLock
            val stillNearEnd = current.currentMediaItemIndex >= current.mediaItemCount - 2
            if (!stillNearEnd && !allowIntermediate) return@withLock

            val selection = selectRadioSessionSeed(
                videoId = videoId,
                isRadioAddedTrack = videoId in radioAddedIds,
                allowIntermediate = allowIntermediate,
                currentSessionSeedId = radioSessionSeedId,
                currentLoadedForVideoId = radioLoadedForVideoId,
                currentContinuationToken = lastRadioContinuationToken,
            )
            if (!selection.shouldLoad) return@withLock
            val effectiveSeedId = selection.effectiveSeedId ?: return@withLock
            radioSessionSeedId = selection.nextSessionSeedId
            radioLoadedForVideoId = selection.nextLoadedForVideoId
            lastRadioContinuationToken = selection.nextContinuationToken

            val existing = (0 until current.mediaItemCount).mapTo(mutableSetOf()) { current.getMediaItemAt(it).mediaId }

            if (isEffectiveOffline()) {
                val localRadioSongs = offlineRadioEngine.generateLocalRadio(effectiveSeedId, existing, limit = 12)
                if (localRadioSongs.isNotEmpty()) {
                    val p = player ?: return@withLock
                    if (p.mediaItemCount == 0 || (!allowIntermediate && radioLoadedForVideoId != effectiveSeedId)) return@withLock
                    val additions = withContext(Dispatchers.IO) {
                        val localMap = libraryRepository.getSongsByIds(localRadioSongs.map { it.videoId }).associateBy { it.videoId }
                        localRadioSongs.map { song ->
                            buildMediaItemWithLocal(
                                videoId = song.videoId,
                                title = song.title,
                                artist = song.artist,
                                durationSec = song.durationSec,
                                thumbnail = song.thumbnail,
                                local = localMap[song.videoId],
                            )
                        }
                    }
                    additions.forEach { radioAddedIds.add(it.mediaId) }
                    p.addMediaItems(additions)
                    android.util.Log.i("RadioSeed", "maybeLoadRadio(offline): seed=$effectiveSeedId added=${additions.size}")
                }
                return@withLock
            }

            var followUpPages = 0
            while (true) {
                val page = try {
                    withContext(Dispatchers.IO) {
                        val token = lastRadioContinuationToken
                        val result = if (!token.isNullOrBlank()) {
                            musicRepository.radioPage(effectiveSeedId, continuation = token)
                        } else {
                            musicRepository.radioPage(effectiveSeedId)
                        }
                        if (result.songs.isEmpty() && !token.isNullOrBlank()) {
                            musicRepository.radioPage(effectiveSeedId)
                        } else {
                            result
                        }
                    }
                // WP-09: iptal yutulmaz; çevrimdışı fallback yalnız gerçek radyo hatalarında.
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    android.util.Log.w("RadioSeed", "maybeLoadRadio: online radio error ($t), falling back to offlineRadioEngine")
                    radioSessionSeedId = null
                    radioLoadedForVideoId = null
                    lastRadioContinuationToken = null
                    val localRadioSongs = offlineRadioEngine.generateLocalRadio(effectiveSeedId, existing, limit = 12)
                    if (localRadioSongs.isNotEmpty()) {
                        val p = player ?: return@withLock
                        if (p.mediaItemCount == 0) return@withLock
                        val additions = withContext(Dispatchers.IO) {
                            val localMap = libraryRepository.getSongsByIds(localRadioSongs.map { it.videoId }).associateBy { it.videoId }
                            localRadioSongs.map { song ->
                                buildMediaItemWithLocal(
                                    videoId = song.videoId,
                                    title = song.title,
                                    artist = song.artist,
                                    durationSec = song.durationSec,
                                    thumbnail = song.thumbnail,
                                    local = localMap[song.videoId],
                                )
                            }
                        }
                        additions.forEach { radioAddedIds.add(it.mediaId) }
                        p.addMediaItems(additions)
                        android.util.Log.i("RadioSeed", "maybeLoadRadio(fallback): seed=$effectiveSeedId added=${additions.size}")
                    }
                    return@withLock
                }

                // Stale guard: Ağ isteği sırasında tohum değiştiyse veya oynatıcı kapandıysa ekleme yapma (Y6)
                val p = player ?: return@withLock
                if (p.mediaItemCount == 0 || (!allowIntermediate && radioLoadedForVideoId != effectiveSeedId)) return@withLock

                lastRadioContinuationToken = page.continuation

                val additions = withContext(Dispatchers.IO) {
                    val filteredSongs = page.songs
                        .filter { it.videoId !in existing }
                        .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) || feedbackRepository.isHighSkipRatio(it.videoId, it.artist) }
                    if (filteredSongs.isEmpty()) {
                        emptyList()
                    } else {
                        val localMap = filteredSongs.map { it.videoId }
                            .chunked(500)
                            .flatMap { chunk -> libraryRepository.getSongsByIds(chunk) }
                            .associateBy { it.videoId }
                        filteredSongs.map {
                            buildMediaItemWithLocal(
                                videoId = it.videoId,
                                title = it.title,
                                artist = it.artist,
                                durationSec = it.durationSec,
                                thumbnail = it.thumbnail,
                                local = localMap[it.videoId],
                            )
                        }
                    }
                }
                if (additions.isNotEmpty()) {
                    additions.forEach { radioAddedIds.add(it.mediaId) }
                    p.addMediaItems(additions)
                    android.util.Log.i("RadioSeed", "maybeLoadRadio: seed=$effectiveSeedId added=${additions.size} hasContinuation=${page.continuation != null}")
                    break
                }
                if (page.continuation.isNullOrBlank() || followUpPages >= MAX_RADIO_CONTINUATION_FOLLOWUPS) {
                    if (lastRadioContinuationToken == null) {
                        // R-2 onarımı: Şarkı eklenemedi ve devam token'ı yoksa kalıcı kilitlenmeyi önlemek için tohumu sıfırla
                        radioLoadedForVideoId = null
                        radioSessionSeedId = null
                    }
                    break
                }
                followUpPages++
            }
        }
    }


    private fun songOf(item: MediaItem): com.ysiken.music.domain.model.Song {
        val metadata = item.mediaMetadata
        return com.ysiken.music.domain.model.Song(
            videoId = item.mediaId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            durationSec = metadata.durationMs?.div(1000) ?: 0,
            thumbnail = metadata.artworkUri?.toString().orEmpty(),
        )
    }

    private fun buildMediaItemWithLocal(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
        thumbnail: String,
        local: com.ysiken.music.core.database.SongEntity?,
    ): MediaItem {
        val indexedFile = if (::playableIndex.isInitialized) playableIndex.localFileOf(videoId) else null
        val uri = when {
            DeviceAudioMediaId.decode(videoId) != null ->
                DeviceAudioMediaId.contentUri(DeviceAudioMediaId.decode(videoId)!!)
            indexedFile != null -> Uri.fromFile(indexedFile)
            local?.downloaded == true && !local.filePath.isNullOrBlank() -> {
                val localFile = File(local.filePath)
                if (localFile.exists() && localFile.isFile && localFile.length() >= 16 * 1024L) {
                    Uri.fromFile(localFile)
                } else {
                    Uri.parse("${PlayerDataSourceFactory.SCHEME}://$videoId")
                }
            }
            else -> {
                val mode = ""
                Uri.parse("${PlayerDataSourceFactory.SCHEME}://$videoId$mode")
            }
        }
        return MediaItem.Builder()
            .setMediaId(videoId)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setArtworkUri(
                        resolvePreferredArtworkUri(
                            localCoverPath = local?.localCoverPath,
                            localThumbPath = local?.localThumbPath,
                            thumbnailHigh = null,
                            thumbnail = thumbnail,
                        )
                    )
                    .setDurationMs(durationSec * 1000)
                    .build()
            )
            .build()
    }

    private suspend fun buildMediaItem(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
        thumbnail: String,
    ): MediaItem = withContext(Dispatchers.IO) {
        val local = libraryRepository.songById(videoId)
        buildMediaItemWithLocal(videoId, title, artist, durationSec, thumbnail, local)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val current = player
        // Ayar anahtarı (kural 22): varsayılan DEVAM — kullanıcı recents'ten
        // kapatınca müzik sürer; kapatılırsa oynatma durur ve servis sökülür.
        if (!settingsRepository.settings.value.continueAfterTaskRemoved &&
            current != null && current.playWhenReady && current.mediaItemCount > 0
        ) {
            current.pause()
            // Servis kapanmadan önce widget'a senkron "durdu" durumunu yaz.
            renderWidgetStoppedNow()
            stopSelf()
            return
        }
        if (current == null || !current.playWhenReady || current.mediaItemCount == 0) {
            renderWidgetStoppedNow()
            stopSelf()
        }
    }

    /**
     * YouTube ITU-R BS.1770 / EBU R128 loudnessDb değerini ExoPlayer ses hattına bağlar.
     * loudnessDb > 0 ise parça hedeften yüksek seslidir; kırpılmayı önlemek için kazanç düşürülür:
     * gain = 10^(-loudnessDb / 20.0), [0.1f, 1.0f] aralığına kelepçelenir.
     */
    private fun applyLoudness(videoId: String?) {
        val p = player ?: return
        val enabled = settingsRepository.settings.value.loudnessNormalization
        if (!enabled || videoId.isNullOrBlank()) {
            rampVolumeTo(p, 1.0f, durationMs = 50L)
            return
        }
        val loudnessDb = dataSourceFactory.getCachedLoudnessDb(videoId)
        if (loudnessDb != null) {
            val targetVolume = calculateLoudnessGain(loudnessDb, enabled)
            rampVolumeTo(p, targetVolume, durationMs = 50L)
            android.util.Log.i("PlaybackService", "Loudness normalization applied: videoId=$videoId, loudnessDb=$loudnessDb, volume=$targetVolume")
        } else {
            // VOL-TRAP-06: İndirilmiş veya loudnessDb henüz önbellekte olmayan şarkılarda
            // sesin önceki şarkının kısılma oranında takılı kalmasını önlemek için derhal 1.0f'e eşitle.
            // 3 sn'lik CPU meşgul-bekleme döngüsü (delay(100)) kaldırılır.
            rampVolumeTo(p, 1.0f, durationMs = 50L)
        }
    }

    /**
     * DAC DC adımı tıkırtılarını (clicks/pops) önleyen 50ms pürüzsüz doğrusal kazanç rampası.
     */
    private fun rampVolumeTo(p: ExoPlayer, targetVolume: Float, durationMs: Long = 50L) {
        volumeRampJob?.cancel()
        val startVolume = p.volume
        if (kotlin.math.abs(startVolume - targetVolume) < 0.01f || durationMs <= 0L) {
            p.volume = targetVolume
            return
        }
        val steps = 10
        val stepDelayMs = (durationMs / steps).coerceAtLeast(1L)
        volumeRampJob = serviceScope.launch {
            val volumeDelta = targetVolume - startVolume
            for (i in 1..steps) {
                delay(stepDelayMs)
                val progress = i.toFloat() / steps
                p.volume = startVolume + (volumeDelta * progress)
            }
            p.volume = targetVolume
        }
    }

    override fun onDestroy() {
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        cancelIdleTimeout()
        stopWidgetProgressTicker()
        restoreJob?.cancel()
        restoreJob = null
        streamErrorRetryJob?.cancel()
        streamErrorRetryJob = null
        // Player release edilmeden önce son pozisyon/süre ile isPlaying=false
        // render'ını senkron uygula (chronometer started=false); kullanıcı X ile kapattıysa widget boş kalır.
        if (!sessionClearedByUser) {
            renderWidgetStoppedNow()
        }
        volumeRampJob?.cancel()
        volumeRampJob = null
        if (!sessionClearedByUser) {
            persistSnapshot()
        }
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        bitmapLoader?.shutdown()
        bitmapLoader = null
        player = null
        eqProcessor.reset()
        serviceScope.cancel()
        isRunning = false
        super.onDestroy()
    }

    companion object {
        /** Widget soğuk-açılış refresh'i yalnız servis gerçekten çalışıyorsa bağlanır. */
        @Volatile
        var isRunning: Boolean = false
            private set

        private val userCommandGeneration = java.util.concurrent.atomic.AtomicLong(0L)

        internal fun notifyUserQueueCommand(): Long = userCommandGeneration.incrementAndGet()
        internal fun currentUserQueueCommandGeneration(): Long = userCommandGeneration.get()

        const val COMMAND_CLOSE = "com.ysiken.music.CLOSE"

        /** Widget favori butonu: liked durumu serviste güncellenir, hook widget'ı tazeler. */
        const val COMMAND_TOGGLE_LIKE = "com.ysiken.music.TOGGLE_LIKE"

        /** B8 — Çevrimdışıyken çalınamayan bir parçaya geçildiğinde UI katmanına bildirim yayını. */
        private val _offlineBlockedEvents =
            kotlinx.coroutines.flow.MutableSharedFlow<com.ysiken.music.domain.model.Song>(extraBufferCapacity = 8)
        val offlineBlockedEvents: kotlinx.coroutines.flow.SharedFlow<com.ysiken.music.domain.model.Song> =
            _offlineBlockedEvents

        private val MUSIC_ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        private const val MAX_RADIO_CONTINUATION_FOLLOWUPS = 2
        /** 1 Hz kısmi güncelleme; 30 sn'de bir tam reconcile (chronometer/süre tazeleme). */
        private const val WIDGET_FULL_RECONCILE_TICKS = 30
        /** Otomatik akış-kurtarma başlangıç gecikmesi: hızlı yerinde kurtarma. */
        private const val AUTO_RETRY_DELAY_MS = 1_000L
        private const val MAX_MID_TRACK_RETRIES = 3
        private const val MAX_CONSECUTIVE_TRACK_ERRORS = 4
        private const val TRANSIENT_OFFLINE_WAIT_MS = 15_000L
    }
}

/**
 * FIX-4/2: Test edilebilir saf loudness kazanc fonksiyonu.
 */
internal fun calculateLoudnessGain(loudnessDb: Double?, enabled: Boolean): Float {
    if (!enabled || loudnessDb == null) return 1.0f
    return java.lang.Math.pow(10.0, -loudnessDb / 20.0).toFloat().coerceIn(0.1f, 1.0f)
}

internal data class RadioSessionSelection(
    val effectiveSeedId: String?,
    val nextSessionSeedId: String?,
    val nextLoadedForVideoId: String?,
    val nextContinuationToken: String?,
    val shouldLoad: Boolean,
)

internal fun selectRadioSessionSeed(
    videoId: String,
    isRadioAddedTrack: Boolean,
    allowIntermediate: Boolean,
    currentSessionSeedId: String?,
    currentLoadedForVideoId: String?,
    currentContinuationToken: String?,
): RadioSessionSelection {
    if (isRadioAddedTrack && !currentSessionSeedId.isNullOrBlank()) {
        if (!currentContinuationToken.isNullOrBlank() || allowIntermediate) {
            // Radyo tarafından eklenen parçaya geçildiğinde aktif oturum tohumu ve
            // continuation token korunur (her geçişte başa dönmeyi önler).
            return RadioSessionSelection(
                effectiveSeedId = currentSessionSeedId,
                nextSessionSeedId = currentSessionSeedId,
                nextLoadedForVideoId = currentSessionSeedId,
                nextContinuationToken = currentContinuationToken,
                shouldLoad = true,
            )
        }
        if (currentLoadedForVideoId == videoId) {
            return RadioSessionSelection(
                effectiveSeedId = null,
                nextSessionSeedId = currentSessionSeedId,
                nextLoadedForVideoId = currentLoadedForVideoId,
                nextContinuationToken = null,
                shouldLoad = false,
            )
        }
        return RadioSessionSelection(
            effectiveSeedId = videoId,
            nextSessionSeedId = videoId,
            nextLoadedForVideoId = videoId,
            nextContinuationToken = null,
            shouldLoad = true,
        )
    }
    if (!allowIntermediate && currentLoadedForVideoId == videoId && currentContinuationToken == null) {
        return RadioSessionSelection(
            effectiveSeedId = null,
            nextSessionSeedId = currentSessionSeedId,
            nextLoadedForVideoId = currentLoadedForVideoId,
            nextContinuationToken = null,
            shouldLoad = false,
        )
    }
    val seedChanged = currentSessionSeedId != videoId
    return RadioSessionSelection(
        effectiveSeedId = videoId,
        nextSessionSeedId = videoId,
        nextLoadedForVideoId = videoId,
        nextContinuationToken = if (seedChanged) null else currentContinuationToken,
        shouldLoad = true,
    )
}

/**
 * R3 — Bildirim ve kilit ekranı özel komut düğmeleri (Media3 1.9.4):
 * `X` kapatma düğmesi her zaman ilk sırada (`SLOT_FORWARD_SECONDARY` + `SLOT_OVERFLOW`)
 * konumlandırılır ki tek veya çift özel yuva sunan SystemUI yüzeylerinde `X` görünür kalsın.
 */
@OptIn(UnstableApi::class)
internal fun buildPlaybackControlButtons(isLiked: Boolean): ImmutableList<CommandButton> {
    val closeButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setDisplayName("Kapat")
        .setSessionCommand(SessionCommand(PlaybackService.COMMAND_CLOSE, Bundle.EMPTY))
        .setCustomIconResId(R.drawable.ic_close)
        .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build()

    val likeButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setDisplayName(if (isLiked) "Beğenildi" else "Beğen")
        .setSessionCommand(SessionCommand(PlaybackService.COMMAND_TOGGLE_LIKE, Bundle.EMPTY))
        .setCustomIconResId(if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build()

    return ImmutableList.of(closeButton, likeButton)
}

internal fun computePersistedSnapshotSignature(
    snapshot: com.ysiken.music.data.player.PlaybackPersistence.PersistedPlayback,
): Long {
    var hash = 1469598103934665603L
    hash = 31L * hash + snapshot.index
    hash = 31L * hash + snapshot.tracks.size
    for (track in snapshot.tracks) {
        hash = 31L * hash + track.videoId.hashCode()
        hash = 31L * hash + track.source.hashCode()
    }
    return hash
}

internal fun shouldApplyPersistedRestore(
    entryGeneration: Long,
    currentGeneration: Long,
    currentMediaItemCount: Int,
    snapshotTrackCount: Int,
    sessionClearedByUser: Boolean,
): Boolean {
    if (sessionClearedByUser) return false
    if (entryGeneration != currentGeneration) return false
    if (currentMediaItemCount > 0) return false
    if (snapshotTrackCount <= 0) return false
    return true
}

internal enum class MidTrackRecoveryAction {
    RETRY_IN_PLACE,
    SKIP_NEXT,
    PAUSE_AND_AWAIT_NETWORK,
}

internal data class MidTrackRecoveryDecision(
    val action: MidTrackRecoveryAction,
    val invalidateUrl: Boolean = false,
    val clearIncompleteCache: Boolean = false,
    val retryDelayMs: Long = 0L,
    val nextAttemptCount: Int = 0,
    val preservePlayWhenReady: Boolean = true,
)

internal fun extractHttpResponseCode(error: Throwable?): Int? {
    for (cause in generateSequence(error) { it.cause }) {
        if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            return cause.responseCode
        }
        val msg = cause.message.orEmpty()
        val match = Regex("""(?:Response code:\s*|HTTP\s+)(\d{3})""").find(msg)
        if (match != null) {
            return match.groupValues[1].toIntOrNull()
        }
        if (msg.contains("403 Forbidden", ignoreCase = true)) return 403
        if (msg.contains("410 Gone", ignoreCase = true)) return 410
        if (msg.contains("416", ignoreCase = true) && msg.contains("Range", ignoreCase = true)) return 416
    }
    return null
}

internal fun collectCauseMessages(error: Throwable?): List<String> =
    generateSequence(error) { it.cause }
        .mapNotNull { it.message }
        .toList()

internal fun midTrackRetryDelayMs(attemptCount: Int, isHttpAuthExpire: Boolean): Long {
    if (isHttpAuthExpire) {
        return if (attemptCount <= 0) 300L else 1_000L
    }
    return when (attemptCount.coerceAtLeast(0)) {
        0 -> 500L
        1 -> 1_200L
        else -> 2_000L
    }
}

internal fun classifyMidTrackRecovery(
    errorCode: Int,
    httpResponseCode: Int?,
    causeMessages: List<String>,
    isRemoteStream: Boolean,
    networkState: com.ysiken.music.core.network.EffectiveNetworkState,
    attemptCount: Int,
    maxRetries: Int = 3,
    playWhenReady: Boolean,
): MidTrackRecoveryDecision {
    if (networkState == com.ysiken.music.core.network.EffectiveNetworkState.OFFLINE_FORCED) {
        return MidTrackRecoveryDecision(
            action = MidTrackRecoveryAction.SKIP_NEXT,
            preservePlayWhenReady = playWhenReady,
        )
    }

    if (networkState == com.ysiken.music.core.network.EffectiveNetworkState.OFFLINE_AUTO) {
        return if (isRemoteStream && attemptCount < maxRetries) {
            MidTrackRecoveryDecision(
                action = MidTrackRecoveryAction.PAUSE_AND_AWAIT_NETWORK,
                invalidateUrl = false,
                clearIncompleteCache = false,
                retryDelayMs = midTrackRetryDelayMs(attemptCount, isHttpAuthExpire = false),
                nextAttemptCount = attemptCount + 1,
                preservePlayWhenReady = playWhenReady,
            )
        } else {
            MidTrackRecoveryDecision(
                action = MidTrackRecoveryAction.SKIP_NEXT,
                preservePlayWhenReady = playWhenReady,
            )
        }
    }

    if (!isRemoteStream) {
        return MidTrackRecoveryDecision(
            action = MidTrackRecoveryAction.SKIP_NEXT,
            preservePlayWhenReady = playWhenReady,
        )
    }

    val is416 = errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
        httpResponseCode == 416
    val isParseError = errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
    val isHttpAuthExpire = httpResponseCode == 403 || httpResponseCode == 410 ||
        causeMessages.any {
            it.contains("Response code: 403") ||
                it.contains("Response code: 410") ||
                it.contains("403 Forbidden", ignoreCase = true) ||
                it.contains("410 Gone", ignoreCase = true)
        }
    val isHttpStatusRecoverable = errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        (httpResponseCode != null && (httpResponseCode >= 500 || httpResponseCode == 408 || httpResponseCode == 429))
    val isNetworkOrIo = errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
        causeMessages.any {
            it.contains("timeout", ignoreCase = true) ||
                it.contains("Canceled", ignoreCase = true) ||
                it.contains("EOF", ignoreCase = true) ||
                it.contains("Socket", ignoreCase = true)
        }
    val isResolveFailure = causeMessages.any {
        it.contains("Akış çözümlenemedi") || it.contains("Uygun ses akışı yok")
    }

    val isRecoverable = is416 || isParseError || isHttpAuthExpire ||
        isHttpStatusRecoverable || isNetworkOrIo || isResolveFailure
    if (!isRecoverable) {
        return MidTrackRecoveryDecision(
            action = MidTrackRecoveryAction.SKIP_NEXT,
            preservePlayWhenReady = playWhenReady,
        )
    }

    val effectiveMax = if (isHttpAuthExpire && !is416 && !isParseError) {
        minOf(maxRetries, 2)
    } else {
        maxRetries
    }
    if (attemptCount >= effectiveMax) {
        return MidTrackRecoveryDecision(
            action = MidTrackRecoveryAction.SKIP_NEXT,
            preservePlayWhenReady = playWhenReady,
        )
    }

    return MidTrackRecoveryDecision(
        action = MidTrackRecoveryAction.RETRY_IN_PLACE,
        invalidateUrl = true,
        clearIncompleteCache = is416 || isParseError,
        retryDelayMs = midTrackRetryDelayMs(attemptCount, isHttpAuthExpire = isHttpAuthExpire),
        nextAttemptCount = attemptCount + 1,
        preservePlayWhenReady = playWhenReady,
    )
}
