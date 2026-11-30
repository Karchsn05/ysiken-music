package com.ysiken.music.data.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.ysiken.music.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UpdateRepositoryTest {
    private lateinit var settings: SettingsRepository
    private lateinit var provider: FakeReleaseService
    private lateinit var repository: UpdateRepository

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
        repository = UpdateRepository(
            context,
            provider,
            settings,
            UpdateNotificationHelper(context),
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

    // ─────────── P1-3 (release-readiness): Play kurulumu self-update gating ───────────

    /** Test başına ayrı settings + installer değeriyle kurulan repository. */
    private class GatedRepository(
        val repository: UpdateRepository,
        val settings: SettingsRepository,
    )

    private fun repositoryWithInstaller(installer: String?): GatedRepository {
        val context = RuntimeEnvironment.getApplication()
        val perTestSettings = SettingsRepository(
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        return GatedRepository(
            repository = UpdateRepository(
                context = context,
                service = provider,
                settingsRepository = perTestSettings,
                notificationHelper = UpdateNotificationHelper(context),
                installSource = FakePlayInstallSource(installer),
            ),
            settings = perTestSettings,
        )
    }

    @Test
    fun `play-installed builds never contact the update service`() = runBlocking {
        val gated = repositoryWithInstaller("com.android.vending")
        val before = provider.calls

        val result = gated.repository.checkForUpdates(force = true, notifyIfNew = true)

        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
        assertEquals(before, provider.calls)
        assertFalse(gated.repository.isSelfUpdateAllowed())
    }

    @Test
    fun `play-installed builds never write the check-timestamp bookkeeping`() = runBlocking {
        val gated = repositoryWithInstaller("com.android.vending")

        gated.repository.checkForUpdates(force = true)

        assertEquals(0L, gated.settings.settings.value.lastUpdateCheckTime)
        assertEquals(0L, gated.settings.settings.value.lastUpdateAttemptTime)
        assertEquals(0, provider.calls)
    }

    @Test
    fun `play-installed builds cannot start an apk download`() {
        val gated = repositoryWithInstaller("com.android.vending")

        val downloadId = gated.repository.startDownload(
            "https://github.com/Karchsn05/ysiken-music/releases/download/v99/app.apk",
            "app.apk",
        )

        assertEquals(UpdateRepository.DOWNLOAD_DISABLED, downloadId)
    }

    @Test
    fun `sideloaded builds keep the github channel open`() = runBlocking {
        val gated = repositoryWithInstaller(null)
        provider.result = Result.success(
            GitHubReleaseDto(tagName = "99.0.0", htmlUrl = "https://github.com/releases/99.0.0"),
        )

        val result = gated.repository.checkForUpdates(force = true)

        assertTrue(gated.repository.isSelfUpdateAllowed())
        assertTrue(result.isSuccess)
        assertNotNull(result.getOrNull())
        assertEquals(1, provider.calls)
    }

    @Test
    fun `non-play store installers are treated as sideload`() = runBlocking {
        val gated = repositoryWithInstaller("com.other.store")
        provider.result = Result.success(GitHubReleaseDto(tagName = "99.0.0"))

        val result = gated.repository.checkForUpdates(force = true)

        assertTrue(gated.repository.isSelfUpdateAllowed())
        assertTrue(result.isSuccess)
        assertNotNull(result.getOrNull())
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
        private val installer: String?,
    ) : PlayInstallSource(RuntimeEnvironment.getApplication()) {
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
