package com.ysiken.music.data.auth

import com.ysiken.music.core.network.Clients
import com.ysiken.music.core.network.parser.arr
import com.ysiken.music.core.network.parser.asObj
import com.ysiken.music.core.network.parser.obj
import com.ysiken.music.core.network.parser.runsTextOf
import com.ysiken.music.core.network.parser.str
import com.ysiken.music.di.YouTubeAccountHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
 * InnerTube'nin hesap menüsünü kullanarak giriş yapan hesabın adını,
 * e-postasını ve avatarını çözer. Ayrı bir HTTP istemcisi kullanır; böylece
 * henüz kaydedilmemiş bir çerezle de çalışabilir.
 */
@Singleton
class YouTubeAccountApi @Inject constructor(
    @YouTubeAccountHttpClient private val httpClient: OkHttpClient,
) : YouTubeAccountInfoSource {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = Clients.WEB_REMIX

    override suspend fun fetchAccountInfo(
        cookie: String,
        visitorData: String?,
    ): YouTubeAccount? = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("context", buildContext(visitorData))
            put("deviceTheme", "DEVICE_THEME_SELECTED")
            put("userInterfaceTheme", "USER_INTERFACE_THEME_DARK")
        }
        val response = post("account/account_menu", cookie, visitorData, payload)
        parseActiveAccount(response)
    }

    /**
     * WebView'den visitorData yakalanamazsa `visitor_id` uç noktasından
     * tamamlar. InnerTube oturumlu isteklerde `X-Goog-Visitor-Id` ve context
     * alanı olarak kullanılır.
     */
    override suspend fun fetchVisitorData(cookie: String): String? = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("context", buildContext(null)) }
        val response = post("visitor_id", cookie, null, payload)
        response.obj("responseContext")?.str("visitorData")?.takeIf { it.isNotBlank() }
    }

    internal fun parseActiveAccount(root: JsonObject): YouTubeAccount? {
        val header = root.arr("actions").orEmpty()
            .asSequence()
            .mapNotNull { action ->
                action.asObj()
                    ?.obj("openPopupAction")
                    ?.obj("popup")
                    ?.obj("multiPageMenuRenderer")
                    ?.obj("header")
                    ?.obj("activeAccountHeaderRenderer")
            }
            .firstOrNull()
            ?: return null

        val name = header.runsTextOf("accountName", "runs")
        val email = header.runsTextOf("email", "runs")
        val handle = header.runsTextOf("channelHandle", "runs")
        val thumbnail = header.obj("accountPhoto")
            ?.arr("thumbnails")
            ?.lastOrNull()
            ?.asObj()
            ?.str("url")
            ?.substringBefore("=")

        if (name.isNullOrBlank() && email.isNullOrBlank() && handle.isNullOrBlank()) {
            return null
        }
        return YouTubeAccount(
            name = name?.takeIf { it.isNotBlank() },
            email = email?.takeIf { it.isNotBlank() },
            channelHandle = handle?.takeIf { it.isNotBlank() },
            thumbnail = thumbnail?.takeIf { it.isNotBlank() },
        )
    }

    private fun buildContext(visitorData: String?): JsonObject = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", client.clientName)
            put("clientVersion", client.clientVersion)
            put("hl", "tr")
            put("gl", "TR")
            put("timeZone", TimeZone.getDefault().id)
            put(
                "utcOffsetMinutes",
                TimeZone.getDefault()
                    .getOffset(System.currentTimeMillis()) / 60_000,
            )
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        })
    }

    private fun post(
        endpoint: String,
        cookie: String,
        visitorData: String?,
        payload: JsonObject,
    ): JsonObject {
        val authorization = YouTubeCookie.authorization(cookie)
            ?: throw IOException("YouTube Music çerezinde SAPISID yok")

        val request = Request.Builder()
            .url("${client.baseUrl}$endpoint?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientIndex)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .header("X-Origin", YouTubeCookie.ORIGIN)
            .header("Referer", "https://music.youtube.com/")
            .header("Cookie", cookie)
            .header("Authorization", authorization)
            .header("X-Goog-AuthUser", "0")
            .apply {
                visitorData?.takeIf { it.isNotBlank() }?.let {
                    header("X-Goog-Visitor-Id", it)
                }
            }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("YouTube Music $endpoint HTTP ${response.code}")
            }
            if (text.isBlank()) throw IOException("YouTube Music $endpoint boş yanıt")
            return json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("YouTube Music $endpoint JSON değil")
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
