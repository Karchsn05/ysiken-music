package com.ysiken.music.core.network.config

import android.content.Context
import com.ysiken.music.data.updater.UpdateConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Errata E3 — rate-limit'e takılmayan uç nokta zinciri.
 *
 * GitHub Releases API yerine statik dosya CDN'leri kullanılır:
 *  1. jsDelivr (GitHub aynası)  → birincil
 *  2. raw.githubusercontent.com → ikincil
 *  3. Disk LKG                  → [FileRemoteConfigStore]
 *  4. APK içi baseline asset    → [AssetBaselineConfigSource]
 */
object InnertubeConfigEndpoints {

    data class Endpoint(val tier: String, val url: String)

    fun defaults(
        owner: String = UpdateConfig.GITHUB_OWNER,
        repo: String = UpdateConfig.GITHUB_REPO,
        branch: String = UpdateConfig.CONFIG_BRANCH,
        path: String = UpdateConfig.INNERTUBE_CONFIG_PATH,
    ): List<Endpoint> = listOf(
        Endpoint(
            tier = "cdn-jsdelivr",
            url = "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path",
        ),
        Endpoint(
            tier = "raw-github",
            url = "https://raw.githubusercontent.com/$owner/$repo/$branch/$path",
        ),
    )
}

/** Tek bir HTTP denemesinin sonucu. */
sealed interface RemoteConfigFetchOutcome {
    /** ETag eşleşti (304): disk LKG hâlâ geçerli. */
    data object NotModified : RemoteConfigFetchOutcome

    data class Downloaded(
        val payload: String,
        val etag: String?,
        /** Cache-Control `max-age` (saniye); başlık yoksa null. */
        val maxAgeSeconds: Long?,
    ) : RemoteConfigFetchOutcome

    data class Failed(val reason: String) : RemoteConfigFetchOutcome
}

/** Ağ katmanı soyutlaması — birim testlerinde sahte uygulama enjekte edilir. */
fun interface RemoteConfigFetcher {
    suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome
}

/**
 * OkHttp tabanlı fetcher.
 *
 * - `If-None-Match` ile ETag revalidation (304 → bant genişliği tasarrufu).
 * - `Content-Length` ön kontrolü + akış sırasında 256 KB sert sınırı:
 *   chunked yanıtlarda da bellek şişmesi imkânsız.
 */
class OkHttpRemoteConfigFetcher(
    private val client: OkHttpClient = defaultClient(),
) : RemoteConfigFetcher {

    override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "YsikenMusic-Android")
                .apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 304) return@withContext RemoteConfigFetchOutcome.NotModified
                    if (!response.isSuccessful) {
                        return@withContext RemoteConfigFetchOutcome.Failed("http_${response.code}")
                    }
                    val declared = response.header("Content-Length")?.toLongOrNull()
                    if (declared != null && declared > MAX_INNERTUBE_CONFIG_BYTES) {
                        return@withContext RemoteConfigFetchOutcome.Failed("payload_too_large")
                    }

                    val body = response.body ?: return@withContext RemoteConfigFetchOutcome.Failed("empty_body")
                    val bytes = body.byteStream().use { readAtMost(it, MAX_INNERTUBE_CONFIG_BYTES) }
                        ?: return@withContext RemoteConfigFetchOutcome.Failed("payload_too_large")

                    RemoteConfigFetchOutcome.Downloaded(
                        payload = bytes.toString(Charsets.UTF_8),
                        etag = response.header("ETag"),
                        maxAgeSeconds = parseMaxAge(response.header("Cache-Control")),
                    )
                }
            } catch (t: Throwable) {
                // İptal YUTULMAZ: çağıran coroutine iptali ağ beklemesine dönüşmesin.
                if (t is kotlinx.coroutines.CancellationException) throw t
                RemoteConfigFetchOutcome.Failed("io: ${t.javaClass.simpleName}")
            }
        }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

        internal fun parseMaxAge(cacheControl: String?): Long? {
            if (cacheControl.isNullOrBlank()) return null
            val match = Regex("""(?:^|,)\s*max-age=(\d+)""", RegexOption.IGNORE_CASE)
                .find(cacheControl) ?: return null
            return match.groupValues[1].toLongOrNull()
        }
    }
}

/** Son bilinen iyi (Last Known Good) disk önbelleği. */
data class StoredRemoteConfig(
    val payload: String,
    val etag: String?,
    val fetchedAtMillis: Long,
    val maxAgeSeconds: Long,
    val source: String,
) {
    fun isFresh(nowMillis: Long): Boolean =
        maxAgeSeconds > 0 && nowMillis - fetchedAtMillis in 0 until maxAgeSeconds * 1000L
}

interface RemoteConfigStore {
    fun read(): StoredRemoteConfig?
    fun write(stored: StoredRemoteConfig)
}

@Serializable
private data class StoredRemoteConfigMeta(
    val etag: String? = null,
    val fetchedAtMillis: Long = 0,
    val maxAgeSeconds: Long = 0,
    val source: String = "",
)

/**
 * `filesDir/innertube_config/` altında iki dosyalı LKG önbelleği.
 *
 * Yazma atomiktir (tmp → atomic move): yarıda kalan yazma eski geçerli
 * kopyayı bozmaz. Okuma sırasında boyut ve şema tekrar doğrulanır.
 */
class FileRemoteConfigStore(
    private val rootDir: File,
) : RemoteConfigStore {

    private val payloadFile = File(rootDir, PAYLOAD_NAME)
    private val metaFile = File(rootDir, META_NAME)
    private val metaJson = Json { ignoreUnknownKeys = true; isLenient = false }

    override fun read(): StoredRemoteConfig? {
        if (!payloadFile.isFile || !metaFile.isFile) return null
        if (payloadFile.length() > MAX_INNERTUBE_CONFIG_BYTES) return null

        return runCatchingCancellable {
            val payload = payloadFile.readText(Charsets.UTF_8)
            val meta = metaJson.decodeFromString(StoredRemoteConfigMeta.serializer(), metaFile.readText())
            StoredRemoteConfig(
                payload = payload,
                etag = meta.etag,
                fetchedAtMillis = meta.fetchedAtMillis,
                maxAgeSeconds = meta.maxAgeSeconds,
                source = meta.source,
            )
        }.getOrNull()
    }

    override fun write(stored: StoredRemoteConfig) {
        runCatchingCancellable {
            rootDir.mkdirs()
            val meta = StoredRemoteConfigMeta(
                etag = stored.etag,
                fetchedAtMillis = stored.fetchedAtMillis,
                maxAgeSeconds = stored.maxAgeSeconds,
                source = stored.source,
            )
            atomicWrite(payloadFile, stored.payload.toByteArray(Charsets.UTF_8))
            atomicWrite(
                metaFile,
                metaJson.encodeToString(StoredRemoteConfigMeta.serializer(), meta)
                    .toByteArray(Charsets.UTF_8),
            )
        }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        runCatchingCancellable {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.onFailure {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val PAYLOAD_NAME = "innertube_lkg.json"
        private const val META_NAME = "innertube_lkg.meta.json"

        /** Üretim yolu: `filesDir/innertube_config`. */
        fun forContext(context: Context): FileRemoteConfigStore =
            FileRemoteConfigStore(File(context.applicationContext.filesDir, "innertube_config"))
    }
}

/** APK içi baseline (offline-first cold start yedeği). */
fun interface BaselineConfigSource {
    fun load(): String?
}

class AssetBaselineConfigSource(
    context: Context,
    private val assetPath: String = DEFAULT_ASSET_PATH,
) : BaselineConfigSource {

    private val appContext = context.applicationContext
    @Volatile private var cached: String? = null

    override fun load(): String? {
        cached?.let { return it }
        val loaded = runCatchingCancellable {
            appContext.assets.open(assetPath).use { stream ->
                readAtMost(stream, MAX_INNERTUBE_CONFIG_BYTES)?.toString(Charsets.UTF_8)
            }
        }.getOrNull()
        if (loaded != null) cached = loaded
        return loaded
    }

    companion object {
        const val DEFAULT_ASSET_PATH = "config/innertube_baseline.json"
    }
}

/** Dosyadan baseline (teşhis / test yolu). */
class FileBaselineConfigSource(private val file: File) : BaselineConfigSource {
    override fun load(): String? = runCatchingCancellable {
        if (!file.isFile || file.length() > MAX_INNERTUBE_CONFIG_BYTES) return null
        file.readText(Charsets.UTF_8)
    }.getOrNull()
}

/**
 * Akışı en fazla [max] bayt okur; sınır aşılırsa null döner.
 * (Content-Length yalan söylese bile bellek korunur.)
 */
internal fun readAtMost(stream: InputStream, max: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream(minOf(max, 64 * 1024))
    val buffer = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read == -1) break
        total += read
        if (total > max) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
