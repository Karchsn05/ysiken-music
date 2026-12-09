package com.ysiken.music.core.network

import com.ysiken.music.core.network.config.InnertubeClientKeys
import com.ysiken.music.core.network.config.InnertubeClientRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ClientContext(
    val clientName: String,
    val clientVersion: String,
    val clientIndex: String,
    val userAgent: String,
    val referer: String? = null,
    val origin: String? = null,
    val extraClient: Map<String, String> = emptyMap(),
    val apiFormatVersion: String? = null,
    val baseUrl: String = "https://music.youtube.com/youtubei/v1/",
)

/**
 * Statik baseline istemci tanımları + Faz 4a dinamik çözümleme.
 *
 * Erişimciler [InnertubeClientRegistry] üzerinden çözülür: uzaktan gelen
 * doğrulanmış konfigürasyon bir yuvayı ezerse o kullanılır, aksi halde APK
 * içindeki baseline döner. Baseline değerleri `baselineByName` altında tek
 * kaynaktan sunulur → `assets/config/innertube_baseline.json` parity testi
 * ve çevrimdışı geri dönüş bu haritayı kullanır.
 */
object Clients {
    private val baselineWebRemix = ClientContext(
        clientName = "WEB_REMIX",
        clientVersion = "1.20241103.01.00",
        clientIndex = "67",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
        referer = "https://music.youtube.com/",
        origin = "https://music.youtube.com",
        extraClient = mapOf("originalUrl" to "https://music.youtube.com/"),
        baseUrl = "https://music.youtube.com/youtubei/v1/",
    )

    private val baselineTvhtml5 = ClientContext(
        clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        clientVersion = "2.0",
        clientIndex = "85",
        userAgent = "Mozilla/5.0 (SMART-TV; LINUX; Tizen 4.0) AppleWebKit/537.36 (KHTML, like Gecko) 94.0.4606.31/94.0.4606.31 Safari/537.36",
        referer = "https://www.youtube.com/",
        origin = "https://www.youtube.com",
        baseUrl = "https://www.youtube.com/youtubei/v1/",
    )

    private val baselineWeb = ClientContext(
        clientName = "WEB",
        clientVersion = "2.20240918.01.00",
        clientIndex = "1",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
        referer = "https://www.youtube.com/",
        origin = "https://www.youtube.com",
        baseUrl = "https://www.youtube.com/youtubei/v1/",
    )

    private val baselineAndroidMusic = ClientContext(
        clientName = "ANDROID_MUSIC",
        clientVersion = "7.16.53",
        clientIndex = "21",
        userAgent = "com.google.android.apps.youtube.music/7.16.53 (Linux; U; Android 15; SM-S918B) gzip",
        baseUrl = "https://music.youtube.com/youtubei/v1/",
    )

    private val baselineVisionOs = ClientContext(
        clientName = "VISIONOS",
        clientVersion = "1.04",
        clientIndex = "101",
        userAgent = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; TR)",
        extraClient = mapOf(
            "clientScreen" to "WATCH",
            "deviceMake" to "Apple",
            "deviceModel" to "RealityDevice17,1",
            "osName" to "visionOS",
            "osVersion" to "26.6.0.23O770",
            "platform" to "MOBILE",
        ),
        apiFormatVersion = "2",
        baseUrl = "https://youtubei.googleapis.com/youtubei/v1/",
    )

    private val baselineIos = ClientContext(
        clientName = "IOS",
        clientVersion = "19.45.4",
        clientIndex = "5",
        userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
        extraClient = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "iPhone16,2",
            "osName" to "iPhone",
            "osVersion" to "18.1.0.22B83",
        ),
        apiFormatVersion = "2",
        baseUrl = "https://youtubei.googleapis.com/youtubei/v1/",
    )

    /**
     * ReVanced (RVX) YouTube Music client sırasından (CLIENT_ORDER_TO_USE_
     * YOUTUBE_MUSIC → "ANDROID_NO_SDK"): clientName=ANDROID, id=3, cihaz
     * marka/model boş, androidSdkVersion gönderilmez. Bot koruması VISIONOS
     * kadar sıkı değil; oturum açmadan şarkı çözümlemede VISIONOS red'de
     * güvenilir ikinci şans (yt-dlp tablosu: android client PO token'ı yalnız
     * GVS/Player'ın bir kısmında istiyor — RVX po token'sız kullanıyor).
     */
    private val baselineAndroidNoSdk = ClientContext(
        clientName = "ANDROID",
        clientVersion = "20.05.46",
        clientIndex = "3",
        userAgent = "com.google.android.youtube/20.05.46 (Linux; U; Android 15) gzip",
        extraClient = mapOf(
            "deviceMake" to "",
            "deviceModel" to "",
        ),
        baseUrl = "https://youtubei.googleapis.com/youtubei/v1/",
    )

    // ---- Faz 4a: dinamik çözümleme (registry override → baseline) ----

    val WEB_REMIX: ClientContext
        get() = resolve(InnertubeClientKeys.WEB_REMIX, baselineWebRemix)

    val TVHTML5: ClientContext
        get() = resolve(InnertubeClientKeys.TVHTML5, baselineTvhtml5)

    val WEB: ClientContext
        get() = resolve(InnertubeClientKeys.WEB, baselineWeb)

    val ANDROID_MUSIC: ClientContext
        get() = resolve(InnertubeClientKeys.ANDROID_MUSIC, baselineAndroidMusic)

    val VISIONOS: ClientContext
        get() = resolve(InnertubeClientKeys.VISIONOS, baselineVisionOs)

    val IOS: ClientContext
        get() = resolve(InnertubeClientKeys.IOS, baselineIos)

    val ANDROID_NO_SDK: ClientContext
        get() = resolve(InnertubeClientKeys.ANDROID_NO_SDK, baselineAndroidNoSdk)

    /** APK içi baseline değerleri (parity testi ve asset fallback doğrulaması). */
    internal val baselineByName: Map<String, ClientContext> = mapOf(
        InnertubeClientKeys.WEB_REMIX to baselineWebRemix,
        InnertubeClientKeys.TVHTML5 to baselineTvhtml5,
        InnertubeClientKeys.WEB to baselineWeb,
        InnertubeClientKeys.ANDROID_MUSIC to baselineAndroidMusic,
        InnertubeClientKeys.VISIONOS to baselineVisionOs,
        InnertubeClientKeys.IOS to baselineIos,
        InnertubeClientKeys.ANDROID_NO_SDK to baselineAndroidNoSdk,
    )

    private fun resolve(key: String, baseline: ClientContext): ClientContext =
        InnertubeClientRegistry.resolve(key, baseline)
}

@Singleton
class InnertubeClient @Inject constructor(
    private val connectivityPolicy: ConnectivityPolicy?,
) {
    constructor() : this(null)

    companion object {
        /** Innertube API JSON yanıtları (`postOnce`/`postForm`/`refreshVisitorData`) için üst sınır: 16 MiB. */
        const val MAX_API_RESPONSE_BYTES = 16L * 1024 * 1024

        /** HTML yanıtları (`getBody`) için üst sınır: 16 MiB. */
        const val MAX_HTML_RESPONSE_BYTES = 16L * 1024 * 1024

        /**
         * Player betiği (`getBytes`, ~4 MB `base.js`) için üst sınır: 32 MiB.
         * Gerçek `base.js` boyutunun üzerinde güvenlik payı bırakır; sınırsız
         * bellek büyümesini engeller.
         */
        const val MAX_SCRIPT_BYTES = 32L * 1024 * 1024

        /** `Retry-After` üst sınırı: sunucu ne derse desin 10 dakikadan uzun soğuma uygulanmaz. */
        const val MAX_RETRY_AFTER_MS = 10 * 60 * 1000L
    }

    val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(OfflineGateInterceptor { connectivityPolicy?.isOfflineNow() == true })
        // VK/ObjectCookie elle eklenen Cookie başlığı cross-host redirect'te
        // taşınmasın; yalnız Google/YouTube/VK host'larında kalsın.
        .addNetworkInterceptor(CookieHostGuardInterceptor(NetworkHostPolicy::isCookieHost))
        .build()

    val rawClient: OkHttpClient get() = http

    val streamingClient: OkHttpClient = http.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun userAgentForClientParam(cParam: String?): String =
        when (cParam?.trim()?.uppercase(Locale.US)) {
            "ANDROID" -> Clients.ANDROID_NO_SDK.userAgent
            "IOS" -> Clients.IOS.userAgent
            "WEB_REMIX", "WEB" -> Clients.WEB_REMIX.userAgent
            else -> Clients.VISIONOS.userAgent
        }

    fun userAgentForStreamUrl(url: String): String =
        userAgentForClientParam(url.toHttpUrlOrNull()?.queryParameter("c"))

    private val cachedVisitorData = java.util.concurrent.atomic.AtomicReference<String>("CgtYeEUyNG93alRHQSiW_e7VBjIKCgJUUhIEGgAgNg%3D%3D")

    suspend fun refreshVisitorData(client: ClientContext = Clients.VISIONOS): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", client.clientName)
                    put("clientVersion", client.clientVersion)
                    put("gl", "TR")
                    put("hl", "tr")
                })
            })
        }
        val request = Request.Builder()
            .url("${client.baseUrl}visitor_id?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", client.userAgent)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        try {
            http.newCall(request).await().use { resp ->
                val str = resp.body?.readBoundedString(MAX_API_RESPONSE_BYTES, "visitorData").orEmpty()
                val parsed = json.parseToJsonElement(str) as? JsonObject
                val vd = (parsed?.get("responseContext") as? JsonObject)
                    ?.get("visitorData")
                    ?.toString()
                    ?.trim('"')
                if (!vd.isNullOrBlank()) {
                    cachedVisitorData.set(vd)
                    vd
                } else cachedVisitorData.get()
            }
        } catch (c: CancellationException) {
            // İptal YUTULMAZ: aksi halde feed iptalleri 15 sn'lik HTTP çağrısı
            // bitene kadar askıda kalır (çevrimdışı geçişinde küre dönmeye devam eder).
            throw c
        } catch (_: Throwable) {
            cachedVisitorData.get()
        }
    }

    suspend fun post(
        endpoint: String,
        client: ClientContext,
        body: JsonObject,
        extraParams: Map<String, String> = emptyMap(),
        maxAttempts: Int = 3,
        poToken: String? = null,
    ): JsonObject {
        // Read-only endpoints (search/browse/player/next) are safe to retry on
        // transient connection failures and HTTP 408; other 4xx answers are final.
        var attempt = 0
        while (true) {
            attempt++
            try {
                return withContext(Dispatchers.IO) { postOnce(endpoint, client, body, extraParams, poToken) }
            } catch (e: IOException) {
                if (e is OfflineException) throw e
                if (attempt >= maxAttempts.coerceAtLeast(1) ||
                    (e is HttpStatusException && e.statusCode in 400..499 && e.statusCode != 408) ||
                    (e is HttpStatusException && e.statusCode in setOf(429, 503) && e.retryAfterMs != null)
                ) throw e
                if (attempt == 1) {
                    try {
                        refreshVisitorData(client)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Visitor refresh is best-effort; the original request remains retryable.
                    }
                }
                delay(300L * attempt)
            }
        }
    }

    private suspend fun postOnce(
        endpoint: String,
        client: ClientContext,
        body: JsonObject,
        extraParams: Map<String, String>,
        poToken: String? = null,
    ): JsonObject {
        val url = StringBuilder(client.baseUrl).append(endpoint).append("?prettyPrint=false")
        if (poToken != null) {
            url.append("&pot=").append(URLEncoder.encode(poToken, "UTF-8"))
        }
        extraParams.forEach { (k, v) -> url.append('&').append(k).append('=').append(v) }

        val payload = buildJsonObject {
            put("context", buildContext(client))
            body.forEach { (k, v) -> put(k, v) }
        }

        val request = Request.Builder()
            .url(url.toString())
            .header("Content-Type", "application/json")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientIndex)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .apply {
                client.referer?.let { header("Referer", it) }
                client.origin?.let { header("X-Origin", it) }
                client.apiFormatVersion?.let { header("X-Goog-Api-Format-Version", it) }
            }
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(request).await().use { response ->
            val text = response.body?.readBoundedString(
                MAX_API_RESPONSE_BYTES,
                "Innertube $endpoint",
            ).orEmpty()
            if (!response.isSuccessful) {
                throw HttpStatusException(
                    "Innertube $endpoint failed: HTTP ${response.code}",
                    response.code,
                    parseRetryAfterMs(response.header("Retry-After"), System.currentTimeMillis()),
                )
            }
            if (text.isBlank()) throw IOException("Innertube $endpoint returned an empty body")
            return try {
                json.parseToJsonElement(text) as? JsonObject
                    ?: throw IOException("Innertube $endpoint returned a non-object JSON body")
            } catch (e: kotlinx.serialization.SerializationException) {
                throw IOException("Innertube $endpoint returned malformed JSON", e)
            }
        }
    }

    suspend fun getBody(url: String, headers: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
            http.newCall(request).await().use { response ->
                if (!response.isSuccessful) throw IOException("GET $url failed: HTTP ${response.code}")
                response.body?.readBoundedString(MAX_HTML_RESPONSE_BYTES, "HTML").orEmpty()
            }
        }

    suspend fun postForm(
        url: String,
        formParams: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
    ): String = withContext(Dispatchers.IO) {
        val formBuilder = okhttp3.FormBody.Builder()
        formParams.forEach { (k, v) -> formBuilder.add(k, v) }
        val request = Request.Builder()
            .url(url)
            .apply {
                headers.forEach { (k, v) -> header(k, v) }
            }
            .post(formBuilder.build())
            .build()
        http.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw IOException("POST $url failed: HTTP ${response.code}")
            response.body?.readBoundedString(MAX_API_RESPONSE_BYTES, "Innertube form API").orEmpty()
        }
    }

    suspend fun getBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", Clients.WEB_REMIX.userAgent).build()
        http.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw IOException("GET $url failed: HTTP ${response.code}")
            response.body?.readBounded(MAX_SCRIPT_BYTES, "Player betiği") ?: ByteArray(0)
        }
    }

    suspend fun resolveRedirectUrl(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", Clients.WEB_REMIX.userAgent)
            .build()
        http.newCall(request).await().use { response ->
            response.request.url.toString()
        }
    }

    private fun buildContext(client: ClientContext): JsonElement = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", client.clientName)
            put("clientVersion", client.clientVersion)
            put("hl", "tr")
            put("gl", "TR")
            // ReVanced (RVX InnerTubeRequestBody) her application client'ında
            // timeZone + utcOffsetMinutes gönderir — bot skorlamasına giren
            // eksik locale alanlarını doldurur.
            put("timeZone", java.util.TimeZone.getDefault().id)
            put("utcOffsetMinutes", (java.util.TimeZone.getDefault()
                .getOffset(System.currentTimeMillis()) / 60_000).toString())
            val vd = cachedVisitorData.get()
            if (vd.isNotBlank()) {
                put("visitorData", vd)
            }
            client.extraClient.forEach { (k, v) -> put(k, v) }
        })
    }
}

/**
 * Yanıt gövdesini [maxBytes] baytı aşmadan okur.
 *
 * İçerik uzunluğu biliniyorsa önce o kontrol edilir; bilinmiyorsa Okio
 * tamponu `maxBytes + 1` bayt ile sınırlanarak akışın sınırdan fazla veri
 * içerip içermediği yalnızca bir bayt fazlasını tamponlayarak anlaşılır.
 * Gövde gereksiz yere tamamen belleğe alınmaz; sınır aşımında [IOException]
 * fırlatılır ve mesajda [label] ile sınır değeri yer alır.
 */
internal fun ResponseBody.readBounded(maxBytes: Long, label: String): ByteArray {
    val limit = maxBytes.coerceAtLeast(0L)
    if (contentLength() > limit) {
        throw IOException("$label yanıtı boyut sınırını aştı (> $limit bayt)")
    }
    val bufferedSource = source()
    val probeBytes = if (limit == Long.MAX_VALUE) limit else limit + 1
    if (bufferedSource.request(probeBytes)) {
        throw IOException("$label yanıtı boyut sınırını aştı (> $limit bayt)")
    }
    return bufferedSource.readByteArray()
}

/**
 * [readBounded] ile sınırlı okumanın metin varyantı. Medya türünde belirtilen
 * karakter kümesi korunur; belirtilmemişse UTF-8 kullanılır.
 */
internal fun ResponseBody.readBoundedString(maxBytes: Long, label: String): String {
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    return String(readBounded(maxBytes, label), charset)
}

internal class HttpStatusException(
    message: String,
    val statusCode: Int,
    val retryAfterMs: Long? = null,
) : IOException(message)

/** `Retry-After` üst sınırı (10 dakika); [parseRetryAfterMs] tavanı ve `InnertubeClient` companion sabiti aynı değer. */
internal const val MAX_RETRY_AFTER_MS = 10 * 60 * 1000L

/**
 * `Retry-After` başlığını milisaniyeye çözer (saf fonksiyon).
 *
 * Boş/null başlık ve çözümlenemeyen değer `null` döner. Tamsayı saniye
 * değeri saniyeye çevrilir (negatif değer 0); HTTP-date (RFC 1123) değeri
 * `[nowMs]` anına göre kalan süreye çevrilir (geçmiş tarih 0). Sonuç
 * [MAX_RETRY_AFTER_MS] ile tavanlanır.
 */
internal fun parseRetryAfterMs(header: String?, nowMs: Long): Long? {
    val trimmed = header?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    trimmed.toLongOrNull()?.let { seconds ->
        return if (seconds <= 0L) {
            0L
        } else {
            (seconds.coerceAtMost(MAX_RETRY_AFTER_MS / 1000L) * 1000L)
                .coerceAtMost(MAX_RETRY_AFTER_MS)
        }
    }
    val dateMs = try {
        ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant()
            .toEpochMilli()
    } catch (_: Exception) {
        return null
    }
    return (dateMs - nowMs).coerceIn(0L, MAX_RETRY_AFTER_MS)
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                runCatching { response.close() }
                return
            }
            cont.resume(response) { _, value, _ ->
                runCatching { value.close() }
            }
        }
    })
}
