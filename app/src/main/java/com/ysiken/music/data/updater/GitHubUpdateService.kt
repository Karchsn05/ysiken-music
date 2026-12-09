package com.ysiken.music.data.updater

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Singleton
open class GitHubUpdateService internal constructor(
    private val client: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {

    @Inject
    constructor() : this(
        client = defaultClient(),
        baseUrl = DEFAULT_BASE_URL,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * GitHub Releases API üzerinden en son yayınlanan sürümü sorgular.
     * @param owner GitHub kullanıcı veya organizasyon adı (örn: "Karchsn05")
     * @param repo GitHub depo adı (örn: "ysiken-music")
     *
     * NOT: `/releases/latest` uç noktası **prerelease ve draft yayınları
     * yok sayar** (GitHub dokümantasyonu). Test/önizleme kanalı prerelease
     * olarak işaretlendiğinde bu uç nokta 404 döner ve uygulama içi güncelleme
     * hiç görünmez. Bu yüzden liste uç noktası kullanılır; seçim
     * [selectNewestRelease] ile yapılır.
     */
    open suspend fun getReleases(
        owner: String,
        repo: String,
        perPage: Int = 30,
    ): Result<List<GitHubReleaseDto>> = withContext(Dispatchers.IO) {
        val cleanOwner = owner.trim().removePrefix("/").removeSuffix("/")
        val cleanRepo = repo.trim().removePrefix("/").removeSuffix("/")

        if (cleanOwner.isBlank() || cleanRepo.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("GitHub depo sahibi veya adı boş olamaz"))
        }

        val cleanBase = baseUrl.trimEnd('/')
        val url = "$cleanBase/repos/$cleanOwner/$cleanRepo/releases?per_page=${perPage.coerceIn(1, 100)}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github.v3+json")
            .header("User-Agent", "YsikenMusic-Android")
            .build()

        try {
            val httpResult = executeCancellable(request)
            currentCoroutineContext().ensureActive()

            when {
                httpResult.isSuccessful -> {
                    val releases = json.decodeFromString<List<GitHubReleaseDto>>(httpResult.body)
                    Result.success(releases)
                }
                httpResult.code == 404 -> {
                    Result.failure(IOException("Belirtilen GitHub deposunda yayınlanan sürüm bulunamadı ($cleanOwner/$cleanRepo)"))
                }
                httpResult.code == 403 || httpResult.code == 429 -> {
                    Result.failure(IOException("GitHub API istek sınırı aşıldı. Lütfen daha sonra tekrar deneyin."))
                }
                else -> {
                    Result.failure(IOException("GitHub API hatası: HTTP ${httpResult.code}"))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(e)
        }
    }

    /**
     * Tek yayın sorgusu (eski çağıranlar/testler için). Yeni güncelleme akışı
     * prerelease'leri de gördüğü için [getReleases] kullanır.
     */
    open suspend fun getLatestRelease(owner: String, repo: String): Result<GitHubReleaseDto> {
        val releasesResult = getReleases(owner, repo, perPage = 1)
        releasesResult.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
            return Result.failure(error)
        }
        val first = releasesResult.getOrNull()?.firstOrNull()
            ?: return Result.failure(IOException("Belirtilen GitHub deposunda yayınlanan sürüm bulunamadı"))
        return Result.success(first)
    }

    private suspend fun executeCancellable(request: Request): HttpResponseSnapshot {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use { res ->
                                val bodyString = res.body?.string().orEmpty()
                                if (continuation.isActive) {
                                    continuation.resume(
                                        HttpResponseSnapshot(
                                            code = res.code,
                                            isSuccessful = res.isSuccessful,
                                            body = bodyString,
                                        ),
                                    )
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(e)
                            }
                        }
                    }
                },
            )
        }
    }

    private data class HttpResponseSnapshot(
        val code: Int,
        val isSuccessful: Boolean,
        val body: String,
    )

    companion object {
        internal const val DEFAULT_BASE_URL = "https://api.github.com"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
