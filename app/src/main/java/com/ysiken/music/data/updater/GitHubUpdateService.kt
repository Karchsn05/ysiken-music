package com.ysiken.music.data.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class GitHubUpdateService @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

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

        val url = "https://api.github.com/repos/$cleanOwner/$cleanRepo/releases?per_page=${perPage.coerceIn(1, 100)}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github.v3+json")
            .header("User-Agent", "YsikenMusic-Android")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()

                when {
                    response.isSuccessful -> {
                        val releases = json.decodeFromString<List<GitHubReleaseDto>>(bodyString)
                        Result.success(releases)
                    }
                    response.code == 404 -> {
                        Result.failure(IOException("Belirtilen GitHub deposunda yayınlanan sürüm bulunamadı ($cleanOwner/$cleanRepo)"))
                    }
                    response.code == 403 || response.code == 429 -> {
                        Result.failure(IOException("GitHub API istek sınırı aşıldı. Lütfen daha sonra tekrar deneyin."))
                    }
                    else -> {
                        Result.failure(IOException("GitHub API hatası: HTTP ${response.code}"))
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tek yayın sorgusu (eski çağıranlar/testler için). Yeni güncelleme akışı
     * prerelease'leri de gördüğü için [getReleases] kullanır.
     */
    open suspend fun getLatestRelease(owner: String, repo: String): Result<GitHubReleaseDto> =
        getReleases(owner, repo, perPage = 1).mapCatching { releases ->
            releases.firstOrNull()
                ?: throw IOException("Belirtilen GitHub deposunda yayınlanan sürüm bulunamadı")
        }
}
