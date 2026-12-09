package com.ysiken.music.data.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.ysiken.music.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class UpdateRepositoryTest {
    private lateinit var settings: SettingsRepository
    private lateinit var provider: FakeReleaseService
    private lateinit var repository: UpdateRepository
    private lateinit var playSource: FakePlayInstallSource

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        settings = SettingsRepository(
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        provider = FakeReleaseService()
        // Varsayılan: sideload kurulumu (kurucu yok) — mevcut sözleşme testleri
        // bu kanalda koşar; Play senaryosu installer alanını ezer.
        playSource = FakePlayInstallSource(context, installer = null)
        repository = UpdateRepository(
            context,
            provider,
            settings,
            UpdateNotificationHelper(context),
            playSource,
        )
    }

    @Test
    fun `failed release check does not start the success interval and can retry`() = runBlocking {
        provider.result = Result.failure(IllegalStateException("offline"))

        assertTrue(repository.checkForUpdates(force = true).isFailure)
        assertEquals(0L, settings.settings.value.lastUpdateCheckTime)
        assertTrue(settings.settings.value.lastUpdateAttemptTime > 0L)

        provider.result = Result.success(GitHubReleaseDto(tagName = "1.2.3"))
        // Backoff penceresi içinde OTOMATİK deneme ertelenir; elle tetikleme
        // (force=true) kullanıcı isteğiyle API'ye gider.
        val retry = repository.checkForUpdates(force = true)

        assertTrue(retry.isSuccess)
        assertNotNull(retry.getOrNull())
        assertEquals(2, provider.calls)
        assertTrue(settings.settings.value.lastUpdateCheckTime > 0L)
    }

    @Test
    fun `non-forced retry backs off for fifteen minutes after a failure`() = runBlocking {
        provider.result = Result.failure(IllegalStateException("offline"))
        assertTrue(repository.checkForUpdates().isFailure)
        assertEquals(1, provider.calls)

        provider.result = Result.success(GitHubReleaseDto(tagName = "1.2.3"))
        val retry = repository.checkForUpdates(force = false)

        assertTrue(retry.isSuccess)
        assertNull(retry.getOrNull())
        assertEquals(1, provider.calls) // backoff: API'ye ikinci kez gidilmedi
        assertEquals(0L, settings.settings.value.lastUpdateCheckTime)
    }

    @Test
    fun `non-forced retry reaches the network after the backoff window`() = runBlocking {
        provider.result = Result.failure(IllegalStateException("offline"))
        assertTrue(repository.checkForUpdates().isFailure)
        assertEquals(1, provider.calls)

        settings.setLastUpdateAttemptTime(
            System.currentTimeMillis() - UpdateRepository.RETRY_BACKOFF_MILLIS - 1_000L,
        )
        provider.result = Result.success(GitHubReleaseDto(tagName = "1.2.3"))
        val retry = repository.checkForUpdates(force = false)

        assertTrue(retry.isSuccess)
        assertNotNull(retry.getOrNull())
        assertEquals(2, provider.calls)
        assertTrue(settings.settings.value.lastUpdateCheckTime > 0L)
    }

    @Test
    fun `successful check keeps the twenty-four hour gate`() = runBlocking {
        provider.result = Result.success(GitHubReleaseDto(tagName = "1.2.3"))
        assertTrue(repository.checkForUpdates(force = false).isSuccess)
        assertEquals(1, provider.calls)

        val second = repository.checkForUpdates(force = false)

        assertTrue(second.isSuccess)
        assertNull(second.getOrNull())
        assertEquals(1, provider.calls) // 24 saat dolmadı
    }

    @Test
    fun `selected asset digest is carried into the update info`() = runBlocking {
        provider.result = Result.success(
            GitHubReleaseDto(
                tagName = "99.0.0",
                assets = listOf(
                    GitHubAssetDto(
                        name = "ysiken-music-universal.apk",
                        browserDownloadUrl = "https://github.com/releases/99/universal.apk",
                        size = 10L,
                        digest = "sha256:universal",
                    ),
                ),
            ),
        )

        val update = repository.checkForUpdates(force = true).getOrNull()

        assertNotNull(update)
        assertEquals("ysiken-music-universal.apk", update!!.assetName)
        assertEquals("sha256:universal", update.assetDigest)
    }

    @Test
    fun `forced manual check bypasses recent interval and ignored version`() = runBlocking {
        settings.setLastUpdateCheckTime(System.currentTimeMillis())
        settings.setIgnoredUpdateTag("V99.0.0")
        provider.result = Result.success(
            GitHubReleaseDto(tagName = "99.0.0", htmlUrl = "https://github.com/releases/99.0.0"),
        )

        val result = repository.checkForUpdates(force = true)

        val update = result.getOrNull()
        assertNotNull(update)
        assertEquals(1, provider.calls)
        assertEquals("", update!!.downloadUrl)
        assertEquals("", update.assetName)
        assertEquals("https://github.com/releases/99.0.0", update.releaseUrl)
    }

    @Test
    fun `notification content intent opens the release page`() {
        val intent = createReleaseIntent("https://github.com/releases/1.2.3")

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse("https://github.com/releases/1.2.3"), intent.data)
    }

    // ─────────── Kurulum kanalı: sideload açık, Play kapalı ───────────

    @Test
    fun `sideload install keeps github channel open`() = runBlocking {
        provider.result = Result.success(
            GitHubReleaseDto(tagName = "99.0.0", htmlUrl = "https://github.com/releases/99.0.0"),
        )

        val result = repository.checkForUpdates(force = true)

        assertTrue(repository.isSelfUpdateAllowed())
        assertTrue(result.isSuccess)
        assertNotNull(result.getOrNull())
        assertEquals(1, provider.calls)
        assertTrue(settings.settings.value.lastUpdateCheckTime > 0L)
    }

    @Test
    fun `non-play installer (sideload) keeps self update allowed`() = runBlocking {
        playSource.installer = "com.example.sideload"
        provider.result = Result.success(GitHubReleaseDto(tagName = "99.0.0"))

        val result = repository.checkForUpdates(force = true)

        assertTrue(repository.isSelfUpdateAllowed())
        assertTrue(result.isSuccess)
        assertNotNull(result.getOrNull())
        assertEquals(1, provider.calls)
    }

    @Test
    fun `play install disables self update without any network call`() = runBlocking {
        playSource.installer = PlayInstallSource.PLAY_INSTALLER_PACKAGE
        provider.result = Result.success(GitHubReleaseDto(tagName = "99.0.0"))

        val result = repository.checkForUpdates(force = true)

        assertFalse(repository.isSelfUpdateAllowed())
        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
        assertEquals(0, provider.calls)
        assertEquals(0L, settings.settings.value.lastUpdateCheckTime)
        assertEquals(0L, settings.settings.value.lastUpdateAttemptTime)
    }

    @Test
    fun `update check always records the attempt`() = runBlocking {
        provider.result = Result.failure(IllegalStateException("offline"))

        repository.checkForUpdates(force = true)

        assertTrue(settings.settings.value.lastUpdateAttemptTime > 0L)
        assertEquals(1, provider.calls)
    }

    @Test
    fun `checkForUpdates sanitizes path traversal asset names`() = runBlocking {
        provider.releases = listOf(
            GitHubReleaseDto(
                tagName = "v99.0.0",
                htmlUrl = "https://github.com/releases/99.0.0",
                assets = listOf(
                    GitHubAssetDto(
                        name = "../../evil\\..\\app-universal.apk",
                        browserDownloadUrl = "https://github.com/releases/99/app.apk",
                        size = 42L,
                    ),
                ),
            ),
        )

        val update = repository.checkForUpdates(force = true).getOrNull()

        assertNotNull(update)
        assertEquals("app-universal.apk", update!!.assetName)
    }

    @Test
    fun `checkForUpdates rethrows CancellationException instead of returning Result failure`() = runBlocking {
        provider.result = Result.failure(CancellationException("cancelled by caller"))

        try {
            repository.checkForUpdates(force = true)
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // M-6: CancellationException yutulmamalı.
        }
    }

    @Test
    fun `gitHubUpdateService cancels in-flight OkHttp call and rethrows CancellationException`() = runBlocking {
        val server = MockWebServer()
        // Yavaş akış: iptal edilmezse saniyeler sürer.
        val slowBody = Buffer().write(ByteArray(64 * 1024) { 'a'.code.toByte() })
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(slowBody)
                .throttleBody(64, 100, TimeUnit.MILLISECONDS),
        )
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val service = GitHubUpdateService(client = client, baseUrl = server.url("/").toString())

            val started = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.IO) {
                started.complete(Unit)
                service.getLatestRelease("Karchsn05", "ysiken-music")
            }
            started.await()
            // İstek sunucuya ulaştıktan sonra iptal et.
            withTimeout(2_000) {
                server.takeRequest()
            }
            job.cancel()
            withTimeout(2_000) {
                job.join()
            }
            assertTrue("Coroutine job should be cancelled cleanly", job.isCancelled)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `gitHubUpdateService getReleases rethrows CancellationException directly`() = runBlocking {
        val server = MockWebServer()
        val slowBody = Buffer().write(ByteArray(32 * 1024) { 'b'.code.toByte() })
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(slowBody)
                .throttleBody(32, 100, TimeUnit.MILLISECONDS),
        )
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val service = GitHubUpdateService(client = client, baseUrl = server.url("/").toString())

            val deferred = async(Dispatchers.IO) {
                service.getReleases("Karchsn05", "ysiken-music")
            }
            withTimeout(2_000) {
                server.takeRequest()
            }
            deferred.cancel()
            try {
                withTimeout(2_000) {
                    deferred.await()
                }
                fail("Expected CancellationException from getReleases")
            } catch (_: CancellationException) {
                // Beklenen davranış
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloadState updates and resets cleanly`() {
        assertEquals(UpdateDownloadState.Idle, repository.downloadState.value)

        val downloading = UpdateDownloadState.Downloading(
            progressPercent = 42,
            bytesRead = 420L,
            totalBytes = 1_000L,
        )
        repository.updateDownloadState(downloading)
        assertEquals(downloading, repository.downloadState.value)

        repository.resetDownloadState()
        assertEquals(UpdateDownloadState.Idle, repository.downloadState.value)
    }

    @Test
    fun `prerelease release is visible in update check`() = runBlocking {
        provider.releases = listOf(
            GitHubReleaseDto(
                tagName = "v99.0.0",
                prerelease = true,
                htmlUrl = "https://github.com/releases/99.0.0",
                assets = listOf(
                    GitHubAssetDto(
                        name = "ysiken-music-99.0.0-arm64-v8a.apk",
                        browserDownloadUrl = "https://github.com/releases/99/arm64.apk",
                        size = 42L,
                    ),
                ),
            ),
        )

        val update = repository.checkForUpdates(force = true).getOrNull()

        assertNotNull(update)
        assertEquals("99.0.0", update!!.latestVersion)
        assertTrue(update.isPrerelease)
        assertTrue(update.isNewer)
        assertEquals("https://github.com/releases/99/arm64.apk", update.downloadUrl)
    }

    private class FakePlayInstallSource(
        context: Context,
        var installer: String?,
    ) : PlayInstallSource(context) {
        override fun installerPackageName(): String? = installer
    }

    private class FakeReleaseService : GitHubUpdateService() {
        var calls = 0
        var result: Result<GitHubReleaseDto> =
            Result.success(GitHubReleaseDto(tagName = "1.2.3"))

        /** Verilirse [getReleases] bu listeyi döner (prerelease senaryoları). */
        var releases: List<GitHubReleaseDto>? = null

        override suspend fun getReleases(
            owner: String,
            repo: String,
            perPage: Int,
        ): Result<List<GitHubReleaseDto>> {
            calls += 1
            releases?.let { return Result.success(it) }
            return result.map { listOf(it) }
        }
    }
}
