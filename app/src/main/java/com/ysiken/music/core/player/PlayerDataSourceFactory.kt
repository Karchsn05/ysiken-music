// FIX-4/2: Stream cozulunce SharedFlow ile PlaybackService loudness tetikleme
package com.ysiken.music.core.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import com.ysiken.music.domain.model.PlayerStream
import com.ysiken.music.domain.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.NetworkMonitor
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

internal class TtlSingleFlightCache<K : Any, V : Any>(
    private val ttlMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val expiresAt: Long)

    private val values = java.util.concurrent.ConcurrentHashMap<K, Entry<V>>()
    private val inFlight = java.util.concurrent.ConcurrentHashMap<K, kotlinx.coroutines.CompletableDeferred<V>>()

    suspend fun get(key: K, resolve: suspend () -> V): V {
        evictExpired(now())
        values[key]?.let { return it.value }

        val promise = kotlinx.coroutines.CompletableDeferred<V>()
        val existing = inFlight.putIfAbsent(key, promise)
        if (existing != null) return existing.await()

        try {
            val value = resolve()
            values[key] = Entry(value, now() + ttlMs)
            promise.complete(value)
            return value
        } catch (error: Throwable) {
            promise.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(key, promise)
        }
    }

    fun evictExpired(at: Long = now()) {
        values.entries.removeIf { it.value.expiresAt <= at }
    }

    fun removeIf(predicate: (K) -> Boolean) {
        values.keys.removeIf(predicate)
    }

    fun clear() = values.clear()

    val valuesSnapshot: Collection<V>
        get() {
            evictExpired(now())
            return values.values.map { it.value }
        }

    internal val size: Int
        get() {
            evictExpired(now())
            return values.size
        }
}

/**
 * DataSource that lazily resolves `ymusic://<videoId>` URIs into a real audio
 * stream URL at open-time, wrapping it with CacheDataSource (keyed by format and
 * quality, then mapped back to the playable videoId by CacheManager).
 * Downloaded songs pass through as plain file URIs untouched.
 */
@OptIn(UnstableApi::class)
@Singleton
class PlayerDataSourceFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val cacheManager: CacheManager,
    private val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
    private val libraryRepository: Lazy<com.ysiken.music.domain.repository.LibraryRepository>,
    private val networkMonitor: NetworkMonitor,
    private val playableIndex: PlayableIndex,
    private val connectivityPolicy: ConnectivityPolicy,
    private val innertubeClient: com.ysiken.music.core.network.InnertubeClient? = null,
) {
    // FIX-4/2: stream çözümlenince loudness yeniden uygulamak için tetikleyici
    private val _streamResolved = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 16)
    val streamResolved: kotlinx.coroutines.flow.SharedFlow<String> = _streamResolved.asSharedFlow()
    private val resolutionScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    fun getCachedLoudnessDb(videoId: String): Double? {
        return streamCache.valuesSnapshot
            .firstOrNull { it.videoId == videoId && it.loudnessDb != null }
            ?.loudnessDb
    }

    fun isPlayableOffline(videoId: String): Boolean = playableIndex.isPlayable(videoId)

    private fun findLocalFile(videoId: String): File? = playableIndex.localFileOf(videoId)

    fun create(): DataSource.Factory = DataSource.Factory {
        val upstreamHttpFactory: DataSource.Factory = if (innertubeClient != null) {
            val client = resolveStreamingHttpClient(innertubeClient)
            androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(client)
                .setUserAgent(null)
        } else {
            DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
        }
        ResolvingDataSource(
            defaultFactory = DefaultDataSource.Factory(context),
            cacheFactory = CacheDataSource.Factory()
                .setCache(cacheManager.cache)
                .setUpstreamDataSourceFactory(upstreamHttpFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR),
            offlineCacheFactory = CacheDataSource.Factory()
                .setCache(cacheManager.cache)
                .setUpstreamDataSourceFactory(null)
                .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE),
            resolveToCache = ::resolveToCache,
            lookupLocalFile = ::findLocalFile,
            isPlayableOffline = ::isPlayableOffline,
            isOffline = { connectivityPolicy.isOfflineNow() },
            onStreamClosed = playableIndex::notifyStreamClosed,
            getAudioQualityName = { settingsRepository.settings.value.audioQuality },
            fullyCachedKeys = cacheManager::fullyCachedKeys,
            trackCacheKey = { cacheManager.trackKeys(listOf(it)) },
            resolveUserAgent = { url -> resolveStreamUserAgent(url, innertubeClient) },
            resolutionScope = resolutionScope,
        )
    }


    @OptIn(UnstableApi::class)
    private class ResolvingDataSource(
        private val defaultFactory: DataSource.Factory,
        private val cacheFactory: CacheDataSource.Factory,
        private val offlineCacheFactory: CacheDataSource.Factory,
        private val resolveToCache: suspend (String, Boolean, String) -> PlayerStream,
        private val lookupLocalFile: (String) -> File?,
        private val isPlayableOffline: (String) -> Boolean,
        private val isOffline: () -> Boolean,
        private val onStreamClosed: (String) -> Unit,
        private val getAudioQualityName: () -> String,
        private val fullyCachedKeys: (String) -> List<String>,
        private val trackCacheKey: (String) -> Unit,
        private val resolveUserAgent: (String) -> String,
        private val resolutionScope: kotlinx.coroutines.CoroutineScope,
    ) : BaseDataSource(/* isNetwork = */ true) {

        private var upstream: DataSource? = null
        private var resolvedUri: Uri? = null
        private var activeVideoId: String? = null
        @Volatile
        private var resolutionFuture: java.util.concurrent.CompletableFuture<PlayerStream>? = null
        @Volatile
        private var resolutionJob: kotlinx.coroutines.Job? = null

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val uri = dataSpec.uri
            if (uri.scheme != SCHEME) {
                val delegate = defaultFactory.createDataSource()
                upstream = delegate
                try {
                    val opened = delegate.open(dataSpec)
                    resolvedUri = uri
                    transferStarted(dataSpec)
                    return opened
                } catch (e: Throwable) {
                    try { delegate.close() } catch (_: Throwable) {}
                    upstream = null
                    resolvedUri = null
                    throw e
                }
            }

            val videoId = uri.host ?: uri.path?.trimStart('/')
                ?: throw IOException("Geçersiz akış adresi")
            activeVideoId = videoId

            if (isOffline() && !isPlayableOffline(videoId)) {
                throw IOException("Çevrimdışı mod: Parça indirilmemiş")
            }

            // OFFLINE FIRST: Yerel disk dosyası varsa ağa çıkmadan doğrudan çal
            val localFile = lookupLocalFile(videoId)
            if (localFile != null) {
                android.util.Log.i("PlayerDataSourceFactory", "Offline-first hit: videoId=$videoId -> ${localFile.absolutePath}")
                val fileUri = Uri.fromFile(localFile)
                val fileSpec = dataSpec.buildUpon()
                    .setUri(fileUri)
                    .build()
                val delegate = defaultFactory.createDataSource()
                upstream = delegate
                resolvedUri = fileUri
                try {
                    val opened = delegate.open(fileSpec)
                    transferStarted(dataSpec)
                    return opened
                } catch (e: Throwable) {
                    try { delegate.close() } catch (_: Throwable) {}
                    upstream = null
                    resolvedUri = null
                    throw e
                }
            }

            // Klip modu uri'de taşınır: ymusic://<id>?v=1
            val wantVideo = uri.getQueryParameter("v") == "1"
            val requestedQuality = uri.getQueryParameter("q") ?: getAudioQualityName()

            // OFFLINE CACHE HIT: Şarkı ExoPlayer SimpleCache içinde %100 tam mevcutsa ağa çıkmadan doğrudan önbellekten çal
            val completeKeys = fullyCachedKeys(videoId)
            val cachedKey = selectFullyCachedPlaybackKey(
                keys = completeKeys,
                videoId = videoId,
                audioQuality = requestedQuality,
                wantVideo = wantVideo,
                allowFallbackAudio = isOffline(),
            )
            if (cachedKey != null && (isOffline() || !wantVideo)) {
                var cacheDelegate: DataSource? = null
                try {
                    val cachedUri = Uri.parse("https://cache.local/$videoId")
                    val cachedSpec = DataSpec.Builder()
                        .setUri(cachedUri)
                        .setPosition(dataSpec.position)
                        .setLength(dataSpec.length)
                        .setKey(cachedKey)
                        .build()
                    val delegate = offlineCacheFactory.createDataSource()
                    cacheDelegate = delegate
                    val opened = delegate.open(cachedSpec)
                    upstream = delegate
                    resolvedUri = cachedUri
                    trackCacheKey(cachedKey)
                    transferStarted(dataSpec)
                    android.util.Log.i("PlayerDataSourceFactory", "Offline cache-hit: videoId=$videoId")
                    return opened
                } catch (e: Exception) {
                    try { cacheDelegate?.close() } catch (_: Throwable) {}
                    upstream = null
                    resolvedUri = null
                    android.util.Log.w("PlayerDataSourceFactory", "Offline cache-hit failed, falling back to network: ${e.message}")
                }
            }

            if (isOffline()) {
                throw IOException("Çevrimdışı mod: Parça indirilmemiş")
            }

            // Seeks, re-prepares and re-taps re-open this DataSource; without the
            // cache every open burned 1-3 Innertube player calls (slow + data hungry).
            // Klip kalite tercihi değişirse çözümleme taze olmalı.
            val stream: PlayerStream = resolveAsync(videoId, wantVideo, requestedQuality)

            val cacheKey = if (wantVideo) {
                PlaybackCacheKeys.video(videoId, stream.itag)
            } else {
                PlaybackCacheKeys.audio(videoId, requestedQuality, stream.itag)
            }
            val streamUserAgent = resolveUserAgent(stream.url)
            val resolvedSpec = DataSpec.Builder()
                .setUri(Uri.parse(stream.url))
                .setPosition(dataSpec.position)
                .setLength(dataSpec.length)
                .setHttpRequestHeaders(mapOf("User-Agent" to streamUserAgent))
                // Cache keys retain format identity (quality + itag); UI/index map them back to videoId.
                .setKey(cacheKey)
                .build()

            trackCacheKey(cacheKey)
            val delegate = cacheFactory.createDataSource()
            upstream = delegate
            resolvedUri = Uri.parse(stream.url)
            try {
                val opened = delegate.open(resolvedSpec)
                transferStarted(dataSpec)
                return opened
            } catch (e: Throwable) {
                try { delegate.close() } catch (_: Throwable) {}
                upstream = null
                resolvedUri = null
                throw e
            }
        }

        /**
         * Loader thread'inde çözümleme runBlocking yerine Dispatchers.IO üzerindeki
         * CompletableFuture/coroutine köprüsüyle asenkron yürütülür. close() çağrıldığında
         * iptal (cancellation) zincirleme olarak arka plan IO işine aktarılır.
         */
        private fun resolveAsync(videoId: String, wantVideo: Boolean, quality: String): PlayerStream {
            val future = java.util.concurrent.CompletableFuture<PlayerStream>()
            val job = resolutionScope.launch(Dispatchers.IO) {
                try {
                    val stream = resolveToCache(videoId, wantVideo, quality)
                    future.complete(stream)
                } catch (t: Throwable) {
                    future.completeExceptionally(t)
                }
            }
            future.whenComplete { _, ex ->
                if (ex is java.util.concurrent.CancellationException) {
                    job.cancel()
                }
            }
            resolutionFuture = future
            resolutionJob = job

            return try {
                future.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                val cause = e.cause ?: e
                if (cause is IOException) throw cause
                throw IOException(cause.message ?: "Akış çözümlenemedi", cause)
            } catch (e: java.util.concurrent.CancellationException) {
                job.cancel()
                throw java.io.InterruptedIOException("Stream resolution cancelled")
            } catch (e: InterruptedException) {
                future.cancel(true)
                job.cancel()
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("Stream resolution interrupted")
            } finally {
                resolutionFuture = null
                resolutionJob = null
            }
        }

        override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int =
            upstream?.read(buffer, offset, readLength) ?: throw IOException("DataSource açık değil")

        override fun getUri(): Uri? = resolvedUri

        override fun close() {
            resolutionFuture?.cancel(true)
            resolutionJob?.cancel()
            resolutionFuture = null
            resolutionJob = null

            val closedVideoId = activeVideoId
            activeVideoId = null
            try {
                upstream?.close()
            } finally {
                upstream = null
                resolvedUri = null
                if (!closedVideoId.isNullOrBlank()) {
                    onStreamClosed(closedVideoId)
                }
            }
        }
    }

    /**
     * Ortak çözümleme çekirdeği: streamCache (TTL'li) + Innertube istekleri.
     * IO üzerinde çalışır; loader (resolveAsync köprüsüyle) ve [warmClip]
     * (suspend, arka plan ısıtma) aynı cache'i paylaşır.
     *
     * Klip çözümlemesi (wantVideo=true) yanıttaki ses track'ini da içerir —
     * sesi ayrıca streamCache'e yazarız: Şarkı↔Klip geçişleri İKİNCİ player
     * isteği yapmaz (YouTube'un ardışık-istek red penceresini azaltır).
     */
    private suspend fun resolveToCache(
        videoId: String,
        wantVideo: Boolean,
        quality: String = settingsRepository.settings.value.audioQuality,
    ): PlayerStream =
        withContext(Dispatchers.IO) {
            val qualityPref = if (wantVideo) {
                settingsRepository.settings.value.videoQuality ?: 0
            } else {
                // Ses kalitesi tercihi cache anahtarına TAŞINIR (2026-10-06 fix):
                // Kullanıcı Ayarlar'dan kaliteyi değiştirince TTL (30 dk) içinde
                // eski kalite çözümü servis ediliyordu — video kalitesinin yaptığı gibi
                // anahtar kaliteyi içermeli, böylece çözümleme taze olur.
                quality.hashCode()
            }
            val cacheKey = "${if (wantVideo) "v" else "a"}:$videoId:$qualityPref"
            val stream = streamCache.get(cacheKey) {
                val result = musicRepository.resolveStream(videoId, wantVideo, audioQuality = quality)
                // WP-09: CancellationException Result içindeyse IOException'a çevrilerek yutulmaz.
                val failure = result.exceptionOrNull()
                if (failure is CancellationException) throw failure
                result.getOrNull()
                    ?: throw IOException(failure?.message ?: "Akış çözümlenemedi")
            }
            // FIX-4/2: loudnessDb varsa PlaybackService'e bildir (applyLoudness() tetiklensin)
            if (stream.loudnessDb != null) {
                _streamResolved.tryEmit(videoId)
            }
            stream
        }

    companion object {
        const val SCHEME = "ymusic"
        /** Klip merge placeholder şeması (eski altyapı uyumluluğu için korunuyor). */
        const val MERGE_SCHEME = "ymusic-merge"

        /**
         * Klip merge hattı devre dışı bırakılmıştır (ölü kodlar temizlendi).
         * Geriye dönük uyumluluk amacıyla sabit false olarak korunmaktadır.
         */
        @Deprecated("Klip merge hattı devre dışı bırakılmıştır")
        const val USE_CLIP_MERGE = false
        private const val WEB_USER_AGENT =
            "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; TR)"

        /** Signed stream URLs live for hours; 30 min keeps re-opens instant and safe. */
        private const val STREAM_TTL_MS = 30L * 60 * 1000

        private val streamCache = TtlSingleFlightCache<String, PlayerStream>(STREAM_TTL_MS)

        fun invalidate(videoId: String? = null) {
            if (videoId == null) {
                streamCache.clear()
            } else {
                streamCache.removeIf { it.startsWith("a:$videoId:") || it.startsWith("v:$videoId:") }
            }
        }

        internal fun resolveStreamingHttpClient(
            innertubeClient: com.ysiken.music.core.network.InnertubeClient,
        ): okhttp3.OkHttpClient {
            return innertubeClient.streamingClient.newBuilder()
                .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val hasCParam = !req.url.queryParameter("c").isNullOrBlank()
                    val existingUa = req.header("User-Agent")
                    val ua = if (hasCParam || existingUa.isNullOrBlank()) {
                        innertubeClient.userAgentForStreamUrl(req.url.toString())
                    } else {
                        existingUa
                    }
                    chain.proceed(req.newBuilder().header("User-Agent", ua).build())
                }
                .build()
        }

        internal fun resolveStreamUserAgent(
            streamUrl: String,
            innertubeClient: com.ysiken.music.core.network.InnertubeClient?,
        ): String {
            if (innertubeClient != null) {
                return innertubeClient.userAgentForStreamUrl(streamUrl)
            }
            val cParam = runCatching { Uri.parse(streamUrl).getQueryParameter("c") }
                .getOrNull()
                ?.trim()
                ?.uppercase(java.util.Locale.US)
            return when (cParam) {
                "ANDROID" -> com.ysiken.music.core.network.Clients.ANDROID_NO_SDK.userAgent
                "IOS" -> com.ysiken.music.core.network.Clients.IOS.userAgent
                "WEB_REMIX", "WEB" -> com.ysiken.music.core.network.Clients.WEB_REMIX.userAgent
                else -> com.ysiken.music.core.network.Clients.VISIONOS.userAgent
            }
        }

        internal fun selectFullyCachedPlaybackKey(
            keys: List<String>,
            videoId: String,
            audioQuality: String,
            wantVideo: Boolean,
            allowFallbackAudio: Boolean = false,
        ): String? {
            val valid = keys.filter { PlaybackCacheKeys.belongsTo(it, videoId) }
            val video = valid.firstOrNull { it.startsWith("video:$videoId:") }
            val exactPrefix = "a:$videoId:$audioQuality:"
            val exactAudio = PlaybackCacheKeys.audio(videoId, audioQuality)
            val audio = valid.firstOrNull { it.startsWith(exactPrefix) }
                ?: valid.firstOrNull { it == exactAudio }
                ?: valid.firstOrNull { it == "${videoId}_$audioQuality" }
                ?: valid.firstOrNull { it == videoId }
                ?: if (allowFallbackAudio) {
                    valid.firstOrNull { it != video && !it.startsWith("video:") }
                } else {
                    null
                }
            return if (wantVideo) video ?: audio else audio
        }

    }

    fun invalidate(videoId: String? = null) {
        Companion.invalidate(videoId)
    }
}
