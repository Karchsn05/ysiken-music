package com.ysiken.music.data.sync

import android.util.Log
import com.ysiken.music.core.network.Clients
import com.ysiken.music.core.network.parser.BrowseParser
import com.ysiken.music.core.network.parser.NextParser
import com.ysiken.music.core.network.parser.arr
import com.ysiken.music.core.network.parser.asObj
import com.ysiken.music.core.network.parser.obj
import com.ysiken.music.core.network.parser.runsTextOf
import com.ysiken.music.core.network.parser.str
import com.ysiken.music.core.network.parser.textRuns
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.di.YouTubeApiHttpClient
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Faz 5b — YouTube Music'e özel, kimlik doğrulaması DIŞARIDA yapılan API
 * sözleşmesi. Üretim uygulaması [YouTubeMusicApiClient], istekleri
 * `@YouTubeApiHttpClient` OkHttpClient ile atar; oturum açıksa
 * [com.ysiken.music.data.auth.YouTubeCookieInterceptor] çerez + SAPISIDHASH
 * ekler, oturum yoksa istek anonim gider.
 */
interface YouTubeMusicApi {
    /** Kullanıcının YouTube Music "Beğenilen Şarkılar" listesi. */
    suspend fun fetchLikedSongs(): List<Song>

    /** Yerelde beğenilmiş bir şarkıyı YouTube Music'te de beğenir. */
    suspend fun likeSong(videoId: String): Boolean

    /** Kullanıcının abone olduğu sanatçılar (UC… kanal kimlikleri). */
    suspend fun fetchFollowedArtists(): List<RemoteArtist>

    /** Yerelde takip edilen sanatçıyı YouTube Music'te de takip eder. */
    suspend fun followArtist(artistId: String): Boolean

    /** Kullanıcının YouTube Music çalma listeleri — şarkılarıyla birlikte. */
    suspend fun fetchPlaylists(): List<RemotePlaylist>
}

/** InnerTube HTTP hatası; tek öğelik 400/403/404 yanıtları atlanabilsin diye. */
class YouTubeMusicHttpException(
    val statusCode: Int,
    message: String,
) : IOException(message)

class YouTubeMusicPaginationException(message: String) : IOException(message)

/**
 * Gerçek InnerTube istemcisi.
 *
 * Not: Authorization başlığı BURADA EKLENMEZ. `YouTubeCookieInterceptor`
 * oturum açıksa web çerezini ve SAPISIDHASH'i ekler. Bu sınıf Web Remix
 * istemci bağlamını, visitorData'yı ve JSON gövdesini kurar.
 */
@Singleton
class YouTubeMusicApiClient @Inject constructor(
    @YouTubeApiHttpClient private val httpClient: OkHttpClient,
    private val sessionProvider: YouTubeSessionProvider,
) : YouTubeMusicApi {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val clientContext = Clients.WEB_REMIX

    private val apiBaseUrl: String = clientContext.baseUrl

    /** Yalnız yerel testlerde (MockWebServer) taban adresi değiştirmek için. */
    internal constructor(httpClient: OkHttpClient, apiBaseUrl: String) : this(
        httpClient,
        object : YouTubeSessionProvider {
            override fun currentSession() = null
        },
    ) {
        this.apiBaseUrlOverride = apiBaseUrl
    }

    private var apiBaseUrlOverride: String? = null

    private fun endpointUrl(endpoint: String): String =
        (apiBaseUrlOverride ?: apiBaseUrl) + endpoint + "?prettyPrint=false"

    override suspend fun fetchLikedSongs(): List<Song> = withContext(Dispatchers.IO) {
        // "LM" (VLLM) YouTube Music'in "Beğenilen Müzik" listesidir.
        // Eski FEmusic_liked_videos fallback'i KALDIRILDI: o kimlik
        // "Kitaplıktaki şarkılar" listesidir, beğeniler değil.
        val songs = fetchPlaylistPage("VLLM")
        Log.d(TAG, "VLLM: ${songs.size} beğenilen şarkı")
        songs
    }

    override suspend fun likeSong(videoId: String): Boolean = withContext(Dispatchers.IO) {
        if (videoId.isBlank()) return@withContext false
        val body = buildJsonObject {
            put("target", buildJsonObject { put("videoId", videoId) })
        }
        post("like/like", body)
        true
    }

    override suspend fun fetchFollowedArtists(): List<RemoteArtist> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, RemoteArtist>()
        var response = post(
            "browse",
            // ytmusicapi karşılığı: get_library_subscriptions()
            buildJsonObject { put("browseId", "FEmusic_library_corpus_artists") },
        )
        var pages = 0
        while (true) {
            collectArtists(response, found)
            val token = findContinuationToken(response) ?: break
            if (pages + 1 >= MAX_LIBRARY_PAGES) {
                ensurePaginationComplete(
                    section = "Takip edilen sanatçılar",
                    continuationPending = true,
                    pageLimit = MAX_LIBRARY_PAGES,
                )
            }
            response = post("next", buildJsonObject { put("continuation", token) })
            pages++
        }
        found.values.toList()
    }

    override suspend fun followArtist(artistId: String): Boolean = withContext(Dispatchers.IO) {
        if (!artistId.startsWith("UC")) return@withContext false
        val body = buildJsonObject {
            put("channelIds", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(artistId))))
        }
        post("subscription/subscribe", body)
        true
    }

    override suspend fun fetchPlaylists(): List<RemotePlaylist> = withContext(Dispatchers.IO) {
        val summaries = LinkedHashMap<String, RemotePlaylistSummary>()
        // ytmusicapi karşılığı: get_library_playlists()
        var response = post("browse", buildJsonObject { put("browseId", "FEmusic_liked_playlists") })
        var pages = 0
        while (true) {
            collectPlaylistSummaries(response, summaries)
            val token = findContinuationToken(response) ?: break
            if (pages + 1 >= MAX_LIBRARY_PAGES) {
                ensurePaginationComplete(
                    section = "Çalma listeleri",
                    continuationPending = true,
                    pageLimit = MAX_LIBRARY_PAGES,
                )
            }
            response = post("next", buildJsonObject { put("continuation", token) })
            pages++
        }
        summaries.values.map { summary ->
            // Erişim hataları yukarı taşınır; listeyi atlayıp başarı gibi
            // göstermeyiz. Eşitleme motoru bölümü partial olarak bildirir.
            val songs = fetchPlaylistPage(summary.playlistId)
            RemotePlaylist(
                playlistId = summary.playlistId,
                title = summary.title,
                thumbnail = summary.thumbnail,
                songs = songs,
            )
        }
    }

    // ─────────────────────────── InnerTube HTTP ───────────────────────────

    /**
     * Web Remix istemci bağlamı. Oturum açıksa WebView'den alınan
     * `visitorData` da eklenir; InnerTube bunu `X-Goog-Visitor-Id` başlığıyla
     * birlikte bekler.
     */
    private fun buildClientContext(): JsonObject {
        val visitorData = sessionProvider.currentSession()?.visitorData
        return buildJsonObject {
            put("client", buildJsonObject {
                put("clientName", clientContext.clientName)
                put("clientVersion", clientContext.clientVersion)
                put("hl", "tr")
                put("gl", "TR")
                put("timeZone", TimeZone.getDefault().id)
                put(
                    "utcOffsetMinutes",
                    TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000,
                )
                visitorData
                    ?.takeIf { it.isNotBlank() }
                    ?.let { put("visitorData", it) }
            })
        }
    }

    private suspend fun post(endpoint: String, extraBody: JsonObject): JsonObject {
        val payload = buildJsonObject {
            put("context", buildClientContext())
            extraBody.forEach { (key, value) -> put(key, value) }
        }

        val request = Request.Builder()
            .url(endpointUrl(endpoint))
            .header("Content-Type", "application/json")
            .header("User-Agent", clientContext.userAgent)
            .header("X-YouTube-Client-Name", clientContext.clientIndex)
            .header("X-YouTube-Client-Version", clientContext.clientVersion)
            .header("X-Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.w(TAG, "HTTP ${response.code} $endpoint: ${text.take(400)}")
                    throw YouTubeMusicHttpException(
                        response.code,
                        "YouTube Music $endpoint HTTP ${response.code}",
                    )
                }
                if (text.isBlank()) throw IOException("YouTube Music $endpoint boş yanıt")
                json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("YouTube Music $endpoint JSON değil")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    // ─────────────────────────── liste çözümleme ───────────────────────────

    /**
     * Bir playlist browse kimliğini (VLLM / VLPL… / PL…) şarkı listesine çevirir.
     * `BrowseParser` YTM'nin musicPlaylistShelfRenderer yapısını zaten çözüyor;
     * devam sayfaları `next` uç noktasından aynı parser ile okunur.
     */
    private fun fetchPlaylistPage(browseId: String): List<Song> {
        val songs = LinkedHashMap<String, Song>()
        val first = postBlocking("browse", buildJsonObject { put("browseId", browseId) })
        val detail = BrowseParser.parse(first, browseId) as? BrowseResult.PlaylistDetail
            ?: throw IOException("Çalma listesi yanıtı çözümlenemedi: $browseId")
        detail.songs.forEach { songs[it.videoId] = it }
        var continuation = detail.continuation
        Log.d(
            TAG,
            "fetchPlaylistPage $browseId ilk=${detail.songs.size} " +
                "devam=${continuation?.length ?: 0}",
        )
        val seenTokens = HashSet<String>()
        var page = 0
        while (!continuation.isNullOrBlank() && page < MAX_PLAYLIST_PAGES) {
            val token = continuation
            if (!seenTokens.add(token)) {
                Log.w(TAG, "fetchPlaylistPage $browseId tekrarlanan continuation token tespit edildi; döngü kesildi")
                continuation = null
                break
            }
            val continuationBody = buildJsonObject { put("continuation", token) }
            // VLLM'in token'ı `next`e gönderilince boş bir watch-next kuyruğu
            // (musicQueueRenderer.hack) dönüyor; aynı token `browse` ucunda
            // doğru listeyi veriyor. Diğer listelerde standart `next` önce denenir.
            val attempts = if (browseId == "VLLM") {
                listOf("browse" to continuationBody, "next" to continuationBody)
            } else {
                listOf("next" to continuationBody, "browse" to continuationBody)
            }
            var parsed: BrowseParser.PlaylistPage? = null
            var hadResponse = false
            var lastError: Exception? = null
            for ((label, body) in attempts) {
                val endpoint = if (label.startsWith("browse")) "browse" else "next"
                try {
                    val response = postBlocking(endpoint, body)
                    hadResponse = true
                    val candidate = BrowseParser.parsePlaylistContinuation(response)
                        ?: NextParser.parseQueue(response)
                            .takeIf { it.songs.isNotEmpty() }
                            ?.let { BrowseParser.PlaylistPage(it.songs, it.continuation) }
                    Log.d(
                        TAG,
                        "devam $browseId deneme=$label endpoint=$endpoint " +
                            "songs=${candidate?.songs?.size ?: 0} " +
                            "devam=${candidate?.continuation?.length ?: 0}",
                    )
                    if (candidate != null && candidate.songs.isNotEmpty()) {
                        parsed = candidate
                        break
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    lastError = error
                    Log.w(TAG, "devam $browseId deneme=$label başarısız: ${error.message}")
                }
            }
            if (parsed == null) {
                if (!hadResponse && lastError != null) throw lastError
                Log.d(TAG, "next $browseId için dolu sayfa bulunamadı")
                continuation = null
                break
            }
            val beforeCount = songs.size
            parsed.songs.forEach { songs[it.videoId] = it }
            val addedCount = songs.size - beforeCount
            if (addedCount == 0) {
                Log.w(TAG, "fetchPlaylistPage $browseId 0 yeni şarkı döndü; tekrar döngüsü kesildi")
                continuation = null
                break
            }
            continuation = parsed.continuation
            page++
            Log.d(
                TAG,
                "fetchPlaylistPage $browseId sayfa=$page eklenen=$addedCount " +
                    "toplam=${songs.size} devam=${continuation?.length ?: 0}",
            )
        }
        ensurePaginationComplete(
            section = "Çalma listesi $browseId",
            continuationPending = !continuation.isNullOrBlank(),
            pageLimit = MAX_PLAYLIST_PAGES,
        )
        return songs.values.toList()
    }

    /**
     * [fetchPlaylistPage] suspend sürümünün bloklayan gövdesi; `post` zaten
     * Dispatchers.IO içinde çağrılır. Ayrı fonksiyon, devam döngüsünün
     * `withContext` sınırlarını her sayfada yeniden açmaması içindir.
     */
    private fun postBlocking(endpoint: String, extraBody: JsonObject): JsonObject {
        val payload = buildJsonObject {
            put("context", buildClientContext())
            extraBody.forEach { (key, value) -> put(key, value) }
        }
        val request = Request.Builder()
            .url(endpointUrl(endpoint))
            .header("Content-Type", "application/json")
            .header("User-Agent", clientContext.userAgent)
            .header("X-YouTube-Client-Name", clientContext.clientIndex)
            .header("X-YouTube-Client-Version", clientContext.clientVersion)
            .header("X-Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                Log.w(TAG, "HTTP ${response.code} $endpoint: ${text.take(400)}")
                throw YouTubeMusicHttpException(
                    response.code,
                    "YouTube Music $endpoint HTTP ${response.code}",
                )
            }
            if (text.isBlank()) throw IOException("YouTube Music $endpoint boş yanıt")
            return json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("YouTube Music $endpoint JSON değil")
        }
    }

    private data class RemotePlaylistSummary(
        val playlistId: String,
        val title: String,
        val thumbnail: String?,
    )

    private fun collectArtists(root: JsonObject, target: MutableMap<String, RemoteArtist>) {
        for (renderer in renderersOf(root)) {
            val browseId = findBrowseId(renderer) ?: continue
            if (!browseId.startsWith("UC")) continue
            val name = titleOf(renderer)?.trim().orEmpty()
            if (name.isEmpty()) continue
            target.putIfAbsent(
                browseId,
                RemoteArtist(artistId = browseId, name = name, thumbnail = thumbnailOf(renderer)),
            )
        }
    }

    private fun collectPlaylistSummaries(
        root: JsonObject,
        target: MutableMap<String, RemotePlaylistSummary>,
    ) {
        for (renderer in renderersOf(root)) {
            val rawId = findBrowseId(renderer) ?: continue
            if (!isPlaylistBrowseId(rawId)) continue
            // Beğenilen Müzik listesi ayrı bölümde işlenir; burada atlanır.
            if (rawId == "VLLM" || rawId == "LM") continue
            val title = titleOf(renderer)?.trim().orEmpty()
            if (title.isEmpty()) continue
            if (title.equals("Beğendiğim Müzik", ignoreCase = true) ||
                title.equals("Liked Music", ignoreCase = true)
            ) {
                continue
            }
            val playlistId = if (rawId.startsWith("VL")) rawId else "VL$rawId"
            target.putIfAbsent(
                playlistId,
                RemotePlaylistSummary(
                    playlistId = playlistId,
                    title = title,
                    thumbnail = thumbnailOf(renderer),
                ),
            )
        }
    }

    private fun isPlaylistBrowseId(id: String): Boolean {
        if (id.startsWith("VL")) return true
        if (id.startsWith("MPREb")) return false
        if (id.startsWith("UC")) return false
        // PL… / RD… / OL… gibi liste kimlikleri; LM… otomatik mix'leri dışarıda.
        return id.startsWith("PL") || id.startsWith("RD") || id.startsWith("OL")
    }

    /** JSON ağacındaki tüm liste öğesi renderer'ları (tekrar etmeden). */
    private fun renderersOf(root: JsonObject): List<JsonObject> {
        val result = ArrayList<JsonObject>()
        val stack = ArrayDeque<JsonElement>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> {
                    element.obj("musicTwoRowItemRenderer")?.let(result::add)
                    element.obj("musicResponsiveListItemRenderer")?.let(result::add)
                    element.values.forEach(stack::addLast)
                }
                is JsonArray -> element.forEach(stack::addLast)
                else -> Unit
            }
        }
        return result
    }

    /**
     * Renderer içindeki ilk `browseEndpoint.browseId`. Öğe başlığındaki ve
     * menüdeki endpoint'ler de taranır; watchEndpoint (video) kimlikleri
     * kasıtlı olarak YOK SAYILIR.
     */
    private fun findBrowseId(root: JsonObject): String? {
        val stack = ArrayDeque<JsonElement>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> {
                    val browse = element.obj("browseEndpoint")
                    val id = browse?.str("browseId")
                    if (!id.isNullOrBlank()) return id
                    element.values.forEach(stack::addLast)
                }
                is JsonArray -> element.forEach(stack::addLast)
                else -> Unit
            }
        }
        return null
    }

    private fun titleOf(renderer: JsonObject): String? =
        renderer.runsTextOf("title", "runs")
            ?: renderer.arr("flexColumns").orEmpty()
                .firstOrNull()
                ?.asObj()
                ?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")
                ?.arr("runs")
                ?.textRuns()
            ?: renderer.str("title")

    private fun thumbnailOf(renderer: JsonObject): String? {
        val thumbs = renderer.obj("thumbnail")
            ?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")
            ?.arr("thumbnails")
            ?: renderer.obj("thumbnail")?.arr("thumbnails")
            ?: return null
        return thumbs.lastOrNull()
            ?.asObj()
            ?.str("url")
    }

    /** Yanıttaki ilk devam token'ı (shelf, append action veya continuationItem). */
    private fun findContinuationToken(root: JsonObject): String? {
        val stack = ArrayDeque<JsonElement>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> {
                    element.obj("continuationCommand")?.str("token")
                        ?.takeIf { it.isNotBlank() }?.let { return it }
                    element.obj("nextContinuationData")?.str("continuation")
                        ?.takeIf { it.isNotBlank() }?.let { return it }
                    element.str("continuation")
                        ?.takeIf { it.isNotBlank() && element.containsKey("clickTrackingParams") }
                        ?.let { return it }
                    element.values.forEach(stack::addLast)
                }
                is JsonArray -> element.forEach(stack::addLast)
                else -> Unit
            }
        }
        return null
    }

    private companion object {
        const val TAG = "YouTubeMusicApi"
        const val MAX_PLAYLIST_PAGES = 20
        const val MAX_LIBRARY_PAGES = 5
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal fun ensurePaginationComplete(
    section: String,
    continuationPending: Boolean,
    pageLimit: Int,
) {
    if (continuationPending) {
        throw YouTubeMusicPaginationException(
            "$section sayfalama sınırı ($pageLimit) aşıldı; sonuçlar kesilmedi, eşitleme durduruldu",
        )
    }
}
