package com.ysiken.music.data.recognition

import android.util.Log
import com.ysiken.music.core.network.InnertubeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: java.io.IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) {
                continuation.resume(response) { _, value, _ -> value.close() }
            } else {
                response.close()
            }
        }
    })
}

internal fun matchOffsetMillis(offsetSeconds: Double?): Long =
    ((offsetSeconds ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)

/**
 * Resmi-olmayan Shazam tanıma yolunun istemcisi (anahtar/hesap/kota yok).
 *
 * Sözleşme (Audile'nin ShazamRecognitionService'i ile aynı):
 *   POST https://amp.shazam.com/discovery/v5/en/US/android/-/tag/{uuid}/{uuid}
 *   ?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3
 * Gövde: geolocation + signature{samplems, timestamp, uri} + timestamp + timezone.
 * `uri`, [com.ysiken.music.data.recognition.shazam.ShazamFingerprint] imzasının
 * data-URI'sidir; yanıtın track alanı eşleşen parçayı taşır (track yok = eşleşme yok).
 *
 * Not: Bu uç Shazam'ın resmi API'si DEĞİLDİR — Shazam uygulama tarafında kırılabilir;
 * kırılırsa aynı arayüzün arkasına ACRCloud/AudD bağlanabilir.
 */
@Singleton
class ShazamRecognitionClient @Inject constructor(
    private val innertubeClient: InnertubeClient,
) {
    /**
     * İmzayı Shazam'a gönderir. Başarısızlıkta mesaj daima kullanıcıya gösterilebilir
     * TÜRKÇE'dir (SongRecognitionException). Tüm iş Dispatchers.IO'da.
     */
    suspend fun recognize(signatureUri: String, sampleMs: Long): Result<RecognizedTrack> =
        withContext(Dispatchers.IO) {
            try {
                val timestamp = System.currentTimeMillis() / 1000
                val body = buildJsonObject {
                    put("geolocation", buildJsonObject {
                        put("altitude", Random.nextDouble() * 400 + 100)
                        put("latitude", Random.nextDouble() * 180 - 90)
                        put("longitude", Random.nextDouble() * 360 - 180)
                    })
                    put("signature", buildJsonObject {
                        put("samplems", sampleMs)
                        put("timestamp", timestamp)
                        put("uri", signatureUri)
                    })
                    put("timestamp", timestamp)
                    put("timezone", java.util.TimeZone.getDefault().id)
                }.toString()

                val url = BASE_URL +
                    UUID.randomUUID().toString().uppercase() + "/" +
                    UUID.randomUUID().toString() +
                    "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3" +
                    "&sharehub=true&video=v3"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENTS.random())
                    .header("Content-Language", "en_US")
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                // Paylaşılan OkHttpClient'tan türet: yalnız çağrı zaman aşımı farklı.
                val client = innertubeClient.rawClient.newBuilder()
                    .callTimeout(20, TimeUnit.SECONDS)
                    .build()

                client.newCall(request).awaitResponse().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw mapHttpError(response.code)
                    val track = parseTrack(raw) ?: throw SongRecognitionException(Errors.NO_MATCH)
                    Result.success(track)
                }

            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (t is SongRecognitionException) Result.failure(t)
                else Result.failure(SongRecognitionException(Errors.FAILED, t))
            }
        }

    /** Yanıttan track{title, subtitle, images} çıkarır; eşleşme yoksa null. */
    private fun parseTrack(raw: String): RecognizedTrack? {
        val json = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val track = json["track"]?.jsonObject ?: return null
        val title = track["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        val artist = track["subtitle"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (title.isBlank()) return null
        val images = track["images"]?.jsonObject
        val artwork = images?.get("coverarthq")?.jsonPrimitive?.content
            ?: images?.get("coverart")?.jsonPrimitive?.content
            ?: images?.get("background")?.jsonPrimitive?.content
        val matches = json["matches"]?.let { runCatching { it.jsonArray }.getOrNull() }
        val offsetSec = matches?.firstOrNull()?.let { runCatching { it.jsonObject["offset"]?.jsonPrimitive?.doubleOrNull }.getOrNull() } ?: 0.0
        val matchOffsetMs = matchOffsetMillis(offsetSec)
        return RecognizedTrack(
            title = title,
            artist = artist,
            artworkUrl = artwork?.takeUnless { it.isBlank() },
            matchOffsetMs = matchOffsetMs,
        )
    }

    private fun mapHttpError(code: Int): SongRecognitionException = when (code) {
        429 -> SongRecognitionException(Errors.RATE_LIMIT)
        in 500..599 -> SongRecognitionException(Errors.SERVER)
        else -> {
            Log.w(TAG, "Shazam HTTP hatası: $code")
            SongRecognitionException(Errors.NETWORK)
        }
    }

    private companion object {
        const val TAG = "SongRecognition"
        const val BASE_URL = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/"

        // Shazam Android istemcisini taklit eden Dalvik UA'ları (Audile listesi).
        @Suppress("SpellCheckingInspection")
        val USER_AGENTS = listOf(
            "Dalvik/2.1.0 (Linux; U; Android 5.0.2; VS980 4G Build/LRX22G)",
            "Dalvik/1.6.0 (Linux; U; Android 4.4.2; SM-T210 Build/KOT49H)",
            "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)",
            "Dalvik/2.1.0 (Linux; U; Android 8.0.0; SM-G955F Build/R16NW)",
        )
    }
}
