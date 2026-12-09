package com.ysiken.music.data.importer

import com.ysiken.music.core.network.Innertube
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.parser.BrowseParser
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates playlist import: detect platform → fetch source track list →
 * match every track against the YouTube Music catalog (search + duration/title
 * scoring) → persist as a local Room playlist. Progress is published through
 * [progress] for the import dialog. Görev P: import ARTIK indirme BAŞLATMAZ —
 * kayıt sonrası kullanıcı PlaylistDetail'den toplu indirmeyi elle başlatır.
 */
@Singleton
class PlaylistImporter @Inject constructor(
    private val innertube: Innertube,
    private val innertubeClient: InnertubeClient,
    private val libraryRepository: LibraryRepository,
    private val spotifyFetcher: SpotifyPlaylistFetcher,
    private val deezerFetcher: DeezerPlaylistFetcher,
    private val appleMusicFetcher: AppleMusicPlaylistFetcher,
    @com.ysiken.music.di.ApplicationScope appScope: kotlinx.coroutines.CoroutineScope,
) {
    private val scope = appScope
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _progress = MutableStateFlow<ImportProgress>(ImportProgress.Idle)
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    /** Launches an import unless one is already running. */
    fun start(url: String) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                import(url)
            } finally {
                running.set(false)
            }
        }
    }

    /** Resets the progress state after the dialog is dismissed. */
    fun reset() {
        if (!running.get()) _progress.value = ImportProgress.Idle
    }

    private suspend fun import(url: String) {
        try {
            _progress.value = ImportProgress.Detecting(url)
            var targetUrl = url
            var parsed = PlaylistLinkParser.parse(targetUrl)
            if (url.contains("link.deezer.com") || url.contains("dzr.page.link") || url.contains("spotify.link") || parsed is PlaylistLinkParser.Parsed.Unsupported) {
                // WP-09 (sınıf 1): redirect çözümünde CE yutulmaz; diğer hatalarda URL fallback'i korunur.
                val resolved = runCatching { innertubeClient.resolveRedirectUrl(url) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrDefault(url)
                targetUrl = resolved
                parsed = PlaylistLinkParser.parse(targetUrl)
            }
            val (platform, sourceId) = when (parsed) {
                is PlaylistLinkParser.Parsed.Playlist -> parsed.platform to parsed.id
                PlaylistLinkParser.Parsed.Unsupported -> error(
                    "Bağlantı tanınmadı. Spotify, YouTube, Deezer veya Apple Music çalma listesi bağlantısı yapıştır.",
                )
            }

            _progress.value = ImportProgress.Fetching(platform)
            val (source, directSongs) = when (platform) {
                ImportPlatform.YOUTUBE -> fetchYouTube(sourceId).let { it.first to it.second }
                ImportPlatform.SPOTIFY -> spotifyFetcher.fetch(sourceId) to emptyList()
                ImportPlatform.DEEZER -> deezerFetcher.fetch(sourceId) to emptyList()
                ImportPlatform.APPLE_MUSIC -> appleMusicFetcher.fetch(sourceId) to emptyList()
            }
            if (source.tracks.isEmpty()) error("Kaynak listede parça bulunamadı")

            // YouTube playlists arrive as real YTM songs (videoIds included): no matching needed.
            val results: List<TrackMatchResult> = if (platform == ImportPlatform.YOUTUBE) {
                source.tracks.mapIndexed { index, track ->
                    TrackMatchResult(track, directSongs.getOrNull(index))
                }
            } else {
                matchAll(platform, source)
            }

            val matched = results.filter { it.song != null }
            _progress.value = ImportProgress.Saving(source.name, matched.size, results.size)

            val playlistId = libraryRepository.createPlaylist(source.name)
            // Görev P (kullanıcı kararı 2026-10-06): içe aktarımda TÜM şarkıların
            // otomatik indirilmesi KALDIRILDI — "playlist içeri aktardığımda
            // otomatik olarak indiriyor, durduramıyorum" şikâyetinin kökü burasıydı.
            // Import yalnız listeyi KAYDEDER; toplu indirmeyi kullanıcı isterse
            // PlaylistDetail'deki İndir tuşuyla başlatır (çember-çarpı ile
            // durdurulabilir). Oto-indirme yalnız SONRADAN ekleme içindir ve
            // playlistin "Otomatik İndir" anahtarına bağlıdır (autoDownload).
            //
            // FAZ 4 — O(N²) tek-tek yazım yerine: hedef şarkılar ÖNCE bellekte
            // videoId'ye göre dedup edilir (eski `seen` davranışı aynen), mevcut
            // kütüphane satırları TEK sorguyla çekilip thumbnail/local state
            // korunur, sonuç tek transaction'da yazılır (appendSongsBatch).
            val seen = mutableSetOf<String>()
            val targets = matched.mapNotNull { result ->
                result.song?.takeIf { seen.add(it.videoId) }
            }
            val existingById = if (targets.isEmpty()) {
                emptyMap()
            } else {
                libraryRepository.getSongsByIds(targets.map { it.videoId })
                    .associateBy { it.videoId }
            }
            val toPersist = targets.map { song ->
                val existing = existingById[song.videoId] ?: return@map song
                song.copy(
                    thumbnail = existing.thumbnail,
                    localThumbPath = existing.localThumbPath,
                    localCoverPath = existing.localCoverPath,
                    thumbnailHigh = existing.thumbnailHigh,
                )
            }
            libraryRepository.addToPlaylistBatch(playlistId, toPersist)

            _progress.value = ImportProgress.Done(
                playlistId = playlistId,
                playlistName = source.name,
                platform = platform,
                matched = matched.size,
                total = results.size,
                missing = results.filter { it.song == null }.map { it.imported.title },
                notice = source.notice,
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val platform = (_progress.value as? ImportProgress.Fetching)?.platform
                ?: (_progress.value as? ImportProgress.Matching)?.platform
            android.util.Log.e(TAG, "Import failed for: $url", t)
            // E8 (REV9/P2-4): UI'ya haritalı Türkçe mesaj gider; ham istisna metni
            // yalnız yukarıdaki Log.e'de kalır.
            _progress.value = ImportProgress.Error(platform, friendlyImportError(t))
        }
    }

    /**
     * E8 (REV9/P2-4): import hatası → Türkçe kısa mesaj. Ağ kökleri (UnknownHost/
     * Timeout/Connect/SSL/IOException) anlamlı mesaja eşlenir; kendi bilinçli
     * error(...) mesajlarımız (IllegalStateException — "Bağlantı tanınmadı…",
     * "Spotify sayfası okunamadı…" vb.) AYNEN korunur; kalanlar nötr fallback'e
     * düşer. Ham mesaj Log.e'ye yazılır (yukarıda).
     */
    private fun friendlyImportError(t: Throwable): String {
        val root = generateSequence(t as Throwable?) { it.cause }.last()
        return when (root) {
            is java.net.UnknownHostException -> "İnternet yok — bağlantını kontrol et"
            is java.net.SocketTimeoutException,
            is java.net.ConnectException,
            is javax.net.ssl.SSLException,
            is java.io.IOException -> "Bağlantı kurulamadı — birazdan tekrar dene"
            is IllegalStateException -> t.message ?: FALLBACK_IMPORT_ERROR
            else -> FALLBACK_IMPORT_ERROR
        }
    }

    /**
     * YouTube/YT Music: browse VL… gives the exact songs — 100% direct match.
     * FAZ 4 — 1000 şarkı: ilk sayfa (browse) sonrası yanıttaki continuation
     * token'ıyla sayfa sayfa devam edilir; liste 1000'e ulaşınca VEYA token
     * bitince/hata verince durulur. Ağ hatasında o ana kadar toplananlarla
     * devam edilir (mevcut runCatching hata-toleransı deseni).
     */
    private suspend fun fetchYouTube(sourceId: String): Pair<ImportedPlaylist, List<Song>> {
        val browseId = if (sourceId.startsWith("OLAK5uy") || sourceId.startsWith("VL") || sourceId.startsWith("MPREb")) {
            sourceId
        } else {
            "VL$sourceId"
        }
        val detail = innertube.browse(browseId) as? com.ysiken.music.domain.model.BrowseResult.PlaylistDetail
            ?: error("YouTube çalma listesi açılamadı (gizli veya silinmiş olabilir)")

        val songs = detail.songs.toMutableList()
        val accumulatedIds = songs.mapTo(mutableSetOf()) { it.videoId }
        var continuation = detail.continuation
        var pages = 0
        android.util.Log.i(
            TAG,
            "YT import başladı: browseId=$browseId ilkSayfa=${songs.size} hedef=${detail.playlist.count ?: "?"} token=${continuation != null}",
        )
        while (continuation != null && songs.size < MAX_IMPORT_TRACKS && pages < MAX_CONTINUATION_PAGES) {
            pages++
            // Canlı sayaç: diyalog "N / toplam şarkı aktarılıyor…" gösterir.
            _progress.value = ImportProgress.Fetching(
                platform = ImportPlatform.YOUTUBE,
                fetched = songs.size,
                total = detail.playlist.count?.takeIf { it > 0 },
            )
            val body = innertube.browseContinuation(continuation)
            if (body == null) {
                android.util.Log.w(
                    TAG,
                    "YT sayfa $pages: AĞ HATASI (browseContinuation null, token=${continuation.take(12)}…) — ${songs.size} şarkıyla duruluyor",
                )
                break
            }
            val page = BrowseParser.parsePlaylistContinuation(body)
            if (page == null) {
                android.util.Log.w(
                    TAG,
                    "YT sayfa $pages: PARSE NULL (bilinmeyen yanıt şekli, üst anahtarlar=${body.keys}) — ${songs.size} şarkıyla duruluyor",
                )
                break
            }
            var added = 0
            for (song in page.songs) {
                if (accumulatedIds.add(song.videoId)) {
                    songs += song
                    added++
                }
            }
            android.util.Log.i(
                TAG,
                "YT sayfa $pages: +$added (sayfa=${page.songs.size}) toplam=${songs.size}/${detail.playlist.count ?: "?"} token=${page.continuation != null}",
            )
            if (page.songs.isNotEmpty() && added == 0) {
                // Token döngüsü/tekrarı: aynı sayfalar dönüyorsa anlamsız tur
                // atılır (MAX_CONTINUATION_PAGES zaten basar, ama erken duruş
                // gereksiz ağ trafiğini bitirir).
                android.util.Log.w(
                    TAG,
                    "YT sayfa $pages: sayfa dolu ama YENİ şarkı yok (tekrar) — ${songs.size} şarkıyla duruluyor",
                )
                break
            }
            continuation = page.continuation
        }
        if (continuation != null) {
            android.util.Log.w(
                TAG,
                "YT import TAVAN: ${if (songs.size >= MAX_IMPORT_TRACKS) "MAX_IMPORT_TRACKS($MAX_IMPORT_TRACKS)" else "MAX_CONTINUATION_PAGES($MAX_CONTINUATION_PAGES)"} — toplam=${songs.size}",
            )
        } else {
            android.util.Log.i(TAG, "YT import tamamlandı: toplam=${songs.size} sayfa=$pages")
        }

        val reportedCount = detail.playlist.count?.takeIf { it > 0 }
        val incomplete = continuation != null || (reportedCount != null && songs.size < reportedCount)
        return ImportedPlaylist(
            platform = ImportPlatform.YOUTUBE,
            name = detail.playlist.title.ifBlank { "YouTube Listesi" },
            tracks = songs.map {
                ImportedTrack(
                    title = it.title,
                    artist = it.artist,
                    album = it.albumName,
                    durationMs = it.durationSec * 1000L,
                )
            },
            notice = if (incomplete) importTruncationNotice(ImportPlatform.YOUTUBE) else null,
        ) to songs
    }

    private suspend fun matchAll(platform: ImportPlatform, source: ImportedPlaylist): List<TrackMatchResult> = coroutineScope {
        val completed = AtomicInteger(0)
        val matchedCount = AtomicInteger(0)
        val nextIndex = AtomicInteger(0)
        val results = arrayOfNulls<TrackMatchResult>(source.tracks.size)

        List(minOf(MATCH_CONCURRENCY, source.tracks.size)) {
            async {
                while (true) {
                    val index = nextIndex.getAndIncrement()
                    if (index >= source.tracks.size) break
                    val track = source.tracks[index]
                    val song = try {
                        matchTrack(track)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        android.util.Log.w(TAG, "Match failed for '${track.title}': ${t.message}")
                        null
                    }
                    if (song != null) matchedCount.incrementAndGet()
                    val done = completed.incrementAndGet()
                    results[index] = TrackMatchResult(track, song)
                    _progress.value = ImportProgress.Matching(
                        platform = platform,
                        playlistName = source.name,
                        total = source.tracks.size,
                        completed = done,
                        matched = matchedCount.get(),
                        currentTitle = track.title,
                    )
                }
            }
        }.awaitAll()
        results.map { checkNotNull(it) }
    }

    private val rateLimitMutex = Mutex()
    private var lastRequestAtMs = 0L

    private suspend fun throttle() {
        rateLimitMutex.withLock {
            val now = System.currentTimeMillis()
            val elapsed = now - lastRequestAtMs
            if (elapsed < RATE_LIMIT_INTERVAL_MS) {
                delay(RATE_LIMIT_INTERVAL_MS - elapsed)
            }
            lastRequestAtMs = System.currentTimeMillis()
        }
    }

    private fun isRateLimitException(t: Throwable): Boolean {
        if (t is CancellationException) return false
        val msg = t.message.orEmpty().lowercase()
        if ("429" in msg || "too many requests" in msg || "rate limit" in msg) return true
        try {
            val statusField = t.javaClass.getDeclaredField("statusCode")
            statusField.isAccessible = true
            if (statusField.getInt(t) == 429) return true
        } catch (_: Throwable) {}
        try {
            val codeMethod = t.javaClass.getMethod("getStatusCode")
            if (codeMethod.invoke(t) == 429) return true
        } catch (_: Throwable) {}
        return false
    }

    private suspend fun <T> executeWithRetry(action: suspend () -> T): T? {
        var attempt = 0
        var backoffMs = INITIAL_BACKOFF_MS
        while (true) {
            try {
                throttle()
                return action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                if (isRateLimitException(t) && attempt < MAX_RATE_LIMIT_RETRIES) {
                    attempt++
                    Log.w(TAG, "Rate-limited (HTTP 429), backing off ${backoffMs}ms (attempt $attempt/$MAX_RATE_LIMIT_RETRIES): ${t.message}")
                    delay(backoffMs)
                    backoffMs *= 2
                } else {
                    Log.w(TAG, "Search request failed: ${t.message}")
                    return null
                }
            }
        }
    }

    private suspend fun matchTrack(track: ImportedTrack): Song? {
        val query = buildString {
            append(track.title)
            if (track.artist.isNotBlank()) append(' ').append(track.artist)
        }
        // Songs-filter search first: a single compact shelf whose items always carry
        // durations (general result items often omit them, which cripples the ±5s rule).
        val songsShelf = executeWithRetry {
            innertube.searchFiltered(query, SONGS_FILTER_PARAMS)
        }
        TrackMatcher.best(track, songsShelf?.songs.orEmpty())?.let { return it }

        // Fallback: general search, preferring the "Şarkılar" shelf.
        val general = executeWithRetry {
            innertube.search(query)
        } ?: return null

        val candidates = general.shelves.firstOrNull { it.title == "Şarkılar" }?.songs.orEmpty() +
            general.shelves.flatMap { it.songs }
        return TrackMatcher.best(track, candidates.distinctBy { it.videoId })
    }

    private companion object {
        const val TAG = "PlaylistImporter"
        const val MATCH_CONCURRENCY = 4
        const val RATE_LIMIT_INTERVAL_MS = 200L
        const val INITIAL_BACKOFF_MS = 400L
        const val MAX_RATE_LIMIT_RETRIES = 3

        /** FAZ 4 — kaynak sayfalamasında üst sınır. */
        const val MAX_IMPORT_TRACKS = 1000

        /** FAZ 4 — güvenlik valfi: token döngüsü/tekrarı olsa bile 20 sayfa
         *  sonrası zorla durulur (sayfa başına ~100 şarkı → 1000 sınırına
         *  zaten MAX_IMPORT_TRACKS ile ulaşılır). */
        const val MAX_CONTINUATION_PAGES = 20

        /** YTM search chip param for the "Songs" filter (stable for years). */
        const val SONGS_FILTER_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"

        /** E8 (REV9): haritalanamayan hatalar için nötr kullanıcı mesajı. */
        const val FALLBACK_IMPORT_ERROR = "İçe aktarma başarısız — bağlantıyı ve liste gizliliğini kontrol et"
    }
}
