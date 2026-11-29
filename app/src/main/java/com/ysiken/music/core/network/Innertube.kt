package com.ysiken.music.core.network

import com.ysiken.music.core.network.parser.BrowseParser
import com.ysiken.music.core.network.parser.NextParser
import com.ysiken.music.core.network.parser.PlayerParser
import com.ysiken.music.core.network.parser.PlayerResult
import com.ysiken.music.core.network.parser.SearchParser
import com.ysiken.music.core.network.parser.arr
import com.ysiken.music.core.network.parser.asObj
import com.ysiken.music.core.network.parser.obj
import com.ysiken.music.core.network.parser.str
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import com.ysiken.music.domain.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Facade over the YouTube Music internal API (youtubei/v1). Hybrid client strategy:
 * WEB_REMIX for rich metadata/search, mobile clients (IOS / ANDROID_VR) for
 * pre-signed, throttling-free audio streams.
 */
@Singleton
class Innertube @Inject constructor(
    private val client: InnertubeClient,
    private val cipher: CipherResolver,
) {

    companion object {
        /**
         * YouTube Music "Songs" (Resmi Şarkılar) filtrelenmiş arama parametresi.
         * Resmi stüdyo kayıtlarını ve Topic kanallarını getirir.
         */
        const val YTM_SONGS_FILTER_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="

        /**
         * YouTube Music "Videolar" (Klipler & Canlı Kayıtlar) filtrelenmiş arama parametresi.
         * Resmi stüdyo kaydı olmayan bağımsız müzikler, canlı konserler,
         * amatör/akustik performanslar ve video klipleri getirir.
         */
        const val YTM_VIDEOS_FILTER_PARAMS = "EgWKAQIQAWoSEAUQAxAJEAoQBBAVEA4QEBAR"
    }

    suspend fun search(query: String, params: String? = null): SearchResult {
        // Özel bir filtre parametresi verilmişse (ör. kullanıcı çip seçtiyse veya sıralama parametresi) doğrudan onu ara:
        if (!params.isNullOrBlank()) {
            val response = client.post(
                endpoint = "search",
                client = Clients.WEB_REMIX,
                body = buildJsonObject {
                    put("query", query)
                    put("params", params)
                },
            )
            return withContext(Dispatchers.Default) {
                val parsed = SearchParser.parse(response)
                if (parsed.shelves.isNotEmpty()) {
                    parsed
                } else {
                    val shelf = SearchParser.parseShelf(response)
                    if (shelf != null) {
                        SearchResult(shelves = listOf(shelf), continuation = shelf.continuation)
                    } else {
                        val ytWebSongs = runCatchingCancellable { searchYouTubeWeb(query) }.getOrDefault(emptyList())
                        if (ytWebSongs.isNotEmpty()) {
                            SearchResult(
                                shelves = listOf(
                                    Shelf(
                                        title = "Şarkılar",
                                        songs = ytWebSongs,
                                        albums = emptyList(),
                                        artists = emptyList(),
                                        playlists = emptyList(),
                                    )
                                )
                            )
                        } else {
                            parsed
                        }
                    }
                }
            }
        }

        // Hibrit Arama (Varsayılan):
        // 1. YouTube Music "Şarkılar" (Songs) ve "Klipler & Canlı" (Videos) paralel çekilir.
        return coroutineScope {
            val songsDeferred = async(Dispatchers.IO) {
                runCatchingCancellable {
                    val response = client.post(
                        endpoint = "search",
                        client = Clients.WEB_REMIX,
                        body = buildJsonObject {
                            put("query", query)
                            put("params", YTM_SONGS_FILTER_PARAMS)
                        },
                    )
                    SearchParser.parse(response)
                }.getOrNull()
            }
            val videosDeferred = async(Dispatchers.IO) {
                runCatchingCancellable {
                    val response = client.post(
                        endpoint = "search",
                        client = Clients.WEB_REMIX,
                        body = buildJsonObject {
                            put("query", query)
                            put("params", YTM_VIDEOS_FILTER_PARAMS)
                        },
                    )
                    SearchParser.parse(response)
                }.getOrNull()
            }

            val songsResult = songsDeferred.await()
            val videosResult = videosDeferred.await()

            val combinedShelves = mutableListOf<Shelf>()
            val allSongs = mutableListOf<Song>()

            songsResult?.shelves?.forEach { shelf ->
                if (shelf.title.equals("Şarkılar", ignoreCase = true) || shelf.title.equals("Songs", ignoreCase = true)) {
                    allSongs.addAll(shelf.songs)
                } else {
                    combinedShelves.add(shelf)
                }
            }

            videosResult?.shelves?.forEach { shelf ->
                val markedVideos = shelf.songs.map { it.copy(isVideo = true, kind = it.kind ?: "Video") }
                allSongs.addAll(markedVideos)
            }

            var distinctSongs = allSongs.distinctBy { it.videoId }

            // 2. Akıllı Fallback: Eğer toplam şarkı sayısı < 3 ise (YouTube Music kataloğunda
            // bulunmayan çok niş/nadir parça), doğrudan YouTube Web Search (Clients.WEB) devreye girer:
            if (distinctSongs.size < 3) {
                val ytWebSongs = runCatchingCancellable { searchYouTubeWeb(query) }.getOrDefault(emptyList())
                distinctSongs = (distinctSongs + ytWebSongs).distinctBy { it.videoId }
            }

            val mainSongsShelf = Shelf(
                title = "Şarkılar",
                songs = distinctSongs,
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
                filterParams = YTM_SONGS_FILTER_PARAMS,
                continuation = songsResult?.continuation ?: videosResult?.continuation,
            )

            SearchResult(
                shelves = listOf(mainSongsShelf) + combinedShelves,
                continuation = songsResult?.continuation ?: videosResult?.continuation,
            )
        }
    }

    /**
     * YouTube Web API (Clients.WEB) yedek arama motoru.
     * YouTube Music'te hiç listelenmemiş unreleased/özel YouTube video kayıtlarını bulur.
     */
    suspend fun searchYouTubeWeb(query: String): List<Song> {
        val response = client.post(
            endpoint = "search",
            client = Clients.WEB,
            body = buildJsonObject {
                put("query", query)
            },
        )
        return withContext(Dispatchers.Default) { SearchParser.parseYouTubeWeb(response) }
    }

    /**
     * Arama önerileri: Kullanıcı yazarken YTM get_search_suggestions veya
     * Google suggest üzerinden anında tamamlama önerileri sunar.
     */
    suspend fun searchSuggestions(query: String): List<String> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()

        // 1. YouTube Music WEB_REMIX get_search_suggestions
        val ytmSuggestions = runCatchingCancellable {
            val response = client.post(
                endpoint = "music/get_search_suggestions",
                client = Clients.WEB_REMIX,
                body = buildJsonObject { put("input", clean) },
            )
            val contents = response.arr("contents")?.firstOrNull()?.asObj()
                ?.obj("searchSuggestionsSectionRenderer")?.arr("contents").orEmpty()
            contents.mapNotNull { item ->
                val renderer = item.asObj()?.obj("searchSuggestionRenderer")
                val runs = renderer?.obj("suggestion")?.arr("runs")
                runs?.mapNotNull { it.asObj()?.str("text") }?.joinToString("")?.takeIf { it.isNotBlank() }
            }
        }.getOrNull().orEmpty()

        if (ytmSuggestions.isNotEmpty()) return ytmSuggestions

        // 2. Yedek: Google Suggest (sıfır gecikme, GET endpoint)
        return runCatchingCancellable {
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded"
            val body = client.getBody(url)
            val parsed = client.json.parseToJsonElement(body)
            if (parsed is JsonArray && parsed.size > 1) {
                val list = parsed[1] as? JsonArray
                list?.mapNotNull { (it as? JsonPrimitive)?.content }
            } else emptyList()
        }.getOrNull().orEmpty()
    }

    /** Re-runs a search restricted to a filter chip (params taken from the shelf itself). */
    suspend fun searchFiltered(query: String, params: String): Shelf? {
        val response = client.post(
            endpoint = "search",
            client = Clients.WEB_REMIX,
            body = buildJsonObject {
                put("query", query)
                put("params", params)
            },
        )
        return withContext(Dispatchers.Default) { SearchParser.parseShelf(response) }
    }

    suspend fun searchContinuation(continuation: String, params: String): Shelf? {
        val extraParams = buildMap {
            if (params.isNotBlank()) {
                put("params", java.net.URLEncoder.encode(params, "UTF-8"))
            }
            put("ctoken", java.net.URLEncoder.encode(continuation, "UTF-8"))
        }
        val response = client.post(
            endpoint = "search",
            client = Clients.WEB_REMIX,
            body = buildJsonObject { put("continuation", continuation) },
            extraParams = extraParams,
        )
        return withContext(Dispatchers.Default) { SearchParser.parseShelf(response) }
    }

    /**
     * Resolves the player for a video. Tries mobile clients first (pre-signed URLs,
     * no throttling), falls back to WEB_REMIX with signature deciphering.
     *
     * [wantMuxed] = klip modu: yalnız VISIONOS kullanılır. Ölçülmüş kanıt
     * (2026-10-02): WEB/WEB_REMIX = UNPLAYABLE, ANDROID_MUSIC = LOGIN_REQUIRED,
     * TVHTML5 = ERROR (PO-token/bot koruması) — VISIONOS tek çalışan client ve
     * adaptiveFormats'ta 18 adet video formatı döndürüyor (merge hattı bunları
     * kullanıyor). Çok client denemek her prepare'de main thread'i gereksiz
     * yorar (ANR — bkz. PlaybackService ClipMediaSourceFactory).
     *
     * Playability red'i (HTTP 200 + status != OK) [InnertubeClient.post]'un
     * IOException retry'ını TETİKLEMEZ — ReVanced "Spoof streaming data"
     * mantığı burada uygulanır: red gören client'tan önce visitorData tazelenip
     * AYNI client'ta 1 kez retry yapılır (cihaz kanıtı: force-stop = yeni
     * visitorData sonrası red geçti), sonra sıradaki client'a geçilir.
     * Sıra: VISIONOS → ANDROID_NO_SDK → WEB_REMIX → IOS
     * (RVX CLIENT_ORDER_TO_USE_YOUTUBE_MUSIC'ten; IOS en sonda — yt-dlp
     * 2026 tablosunda ios client artık GVS/Player PO token'ı istiyor).
     */
    suspend fun player(videoId: String, wantMuxed: Boolean = false): PlayerResult {
        var sts: Int? = null
        val clients = if (wantMuxed) {
            listOf(Clients.VISIONOS)
        } else {
            listOf(Clients.VISIONOS, Clients.ANDROID_NO_SDK, Clients.WEB_REMIX, Clients.IOS)
        }
        // visitorData tazelemesi player çağrısı başına en fazla 1 kez: 4 client
        // × 2 deneme patlaması tek tazelemeye indirgenir (rate-limit dostu).
        var visitorRefreshed = false
        for (context in clients) {
            if (context == Clients.WEB_REMIX && sts == null) {
                sts = runCatchingCancellable { cipher.signatureTimestamp() }.getOrNull()
            }
            val body = buildJsonObject {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                if (context == Clients.WEB_REMIX && sts != null) {
                    put("playbackContext", buildJsonObject {
                        put("contentPlaybackContext", buildJsonObject {
                            put("signatureTimestamp", sts)
                            put("html5Preference", "HTML5_PREF_WANTS")
                        })
                    })
                }
            }
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val response = runCatchingCancellable { client.post("player", context, body) }.getOrNull()
                    ?: break // taşıma hatası: post() kendi retry'ını yaptı → sıradaki client
                val result = withContext(Dispatchers.Default) {
                    PlayerParser.parse(
                        response,
                        decipher = { runCatchingCancellable { cipher.decipher(it) }.getOrNull() },
                        deobfuscateN = { runCatchingCancellable { cipher.deobfuscateN(it) }.getOrNull() ?: it },
                    )
                }
                if (result.ok && result.formats.isNotEmpty()) return result
                // Geçici teşhis (temp-diag): hangi client hangi sebeple red aldı.
                android.util.Log.w(
                    "Innertube",
                    "player red: client=${context.clientName} status=${response.obj("playabilityStatus")?.str("status")} reason=${result.error}",
                )
                if (attempt == 1 && !visitorRefreshed) {
                    visitorRefreshed = true
                    runCatchingCancellable { client.refreshVisitorData() } // default: VISIONOS (kanıtlanmış uç)
                    continue // aynı client, taze visitorData ile 1 kez daha
                }
                break // sıradaki client (visitorData hakkı tek seferlik)
            }
        }
        return PlayerResult(
            videoId = videoId, title = "", author = "", durationSec = 0,
            thumbnail = "", formats = emptyList(), ok = false,
            error = "Akış çözümlenemedi",
        )
    }

    /** Auto-radio: similar songs for a video via the `next` endpoint with continuation and tuner mode support. */
    suspend fun radio(
        videoId: String,
        mode: com.ysiken.music.domain.model.RadioMode = com.ysiken.music.domain.model.RadioMode.STANDARD,
        continuation: String? = null,
    ): NextParser.QueuePage {
        val response = runCatchingCancellable {
            client.post(
                endpoint = "next",
                client = Clients.WEB_REMIX,
                body = buildJsonObject {
                    if (continuation != null) {
                        put("continuation", continuation)
                    } else {
                        put("videoId", videoId)
                        put("playlistId", "RDAMVM$videoId")
                        put("params", mode.param)
                    }
                },
            )
        }.getOrNull() ?: return NextParser.QueuePage(emptyList(), null)
        val page = withContext(Dispatchers.Default) { NextParser.parseQueue(response) }
        val songs = if (continuation == null) {
            page.songs.filter { it.videoId != videoId }
        } else {
            page.songs
        }
        return page.copy(songs = songs)
    }

    /** Sanatçı radyosu: sanatçı bazlı sonsuz miks (RDAMEA...). */
    suspend fun artistRadio(artistBrowseId: String): NextParser.QueuePage {
        val cleanId = artistBrowseId.removePrefix("UC")
        val playlistId = "RDAMEA$cleanId"
        val response = runCatchingCancellable {
            client.post(
                endpoint = "next",
                client = Clients.WEB_REMIX,
                body = buildJsonObject {
                    put("playlistId", playlistId)
                    put("params", com.ysiken.music.domain.model.RadioMode.STANDARD.param)
                },
            )
        }.getOrNull() ?: return NextParser.QueuePage(emptyList(), null)
        return withContext(Dispatchers.Default) { NextParser.parseQueue(response) }
    }


    /** Album (MPREb…), artist (UC…) or playlist (VL…) page. */
    suspend fun browse(browseId: String, params: String? = null): BrowseResult? {
        val bodyBuilder = buildJsonObject {
            put("browseId", browseId)
            if (params != null) put("params", params)
        }
        val response = runCatchingCancellable {
            client.post("browse", Clients.WEB_REMIX, bodyBuilder)
        }.getOrNull() ?: return null
        return withContext(Dispatchers.Default) { BrowseParser.parse(response, browseId) }
    }

    /**
     * FAZ 4 — 1000'lik listeler: browse devam sayfası ham yanıtı. Gövde/desen
     * [browse] ile birebir aynı (WEB_REMIX + continuation); ağ hatasında
     * null döner — çağıran (PlaylistImporter) topladığı şarkılarla devam eder.
     * Çözümleme için BrowseParser.parsePlaylistContinuation kullanılır.
     */
    suspend fun browseContinuation(continuationToken: String): JsonObject? {
        val body = buildJsonObject { put("continuation", continuationToken) }
        return runCatchingCancellable {
            client.post("browse", Clients.WEB_REMIX, body)
        }.getOrNull()
    }

    suspend fun resolveSong(videoId: String): Song? = player(videoId).takeIf { it.ok }?.let {
        Song(
            videoId = videoId,
            title = it.title,
            artist = it.author,
            durationSec = it.durationSec,
            thumbnail = it.thumbnail,
        )
    }
}

private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
