package com.ysiken.music.core.network.config

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * US-INNERTUBE — CDN'de yayınlanan repo kökü belgesi sözleşmesi.
 *
 * `config/innertube.json` APK içi baseline'ın birebir kopyasıdır; CDN
 * (jsDelivr / raw GitHub) uçları bu yolu okur. İçerik drift'i veya şema
 * ihlali bu testleri kırmızı yapar.
 */
class RepoRootInnertubeConfigTest {

    private val appVersionCode = 1_000_000L

    @After
    fun tearDown() {
        InnertubeClientRegistry.clear()
    }

    /** Testler `app/` veya repo kökünden koşabilir; yukarı doğru arayarak bulur. */
    private fun findRepoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error(
            "Repo dosyası bulunamadı: $relativePath " +
                "(user.dir=${System.getProperty("user.dir")})",
        )
    }

    private fun repoRootConfigText(): String =
        findRepoFile("config/innertube.json").readText(Charsets.UTF_8)

    @Test
    fun repoRootConfigIsByteEquivalentToApkBaseline() {
        val baseline = findRepoFile("app/src/main/assets/config/innertube_baseline.json")

        assertEquals(
            "config/innertube.json APK baseline'ından drift etmiş",
            baseline.readText(Charsets.UTF_8),
            repoRootConfigText(),
        )
    }

    @Test
    fun repoRootConfigParsesWithStrictSchema() {
        val parsed = InnertubeConfigCodec.parse(repoRootConfigText(), appVersionCode)

        assertTrue("repo config reddedildi: $parsed", parsed is ConfigParseResult.Ok)
        val config = (parsed as ConfigParseResult.Ok).config
        assertEquals(InnertubeConfigCodec.SUPPORTED_SCHEMA_VERSION, config.schemaVersion)
        assertEquals(InnertubeClientKeys.ALL, config.clients.keys)
        assertEquals(InnertubeClientKeys.ALL, InnertubeConfigCodec.toClientContexts(config).keys)
    }

    @Test
    fun repoRootConfigLoadsAsOfflineBaseline() = runBlocking {
        InnertubeClientRegistry.clear()
        var networkAttempts = 0
        val offlineFetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome {
                networkAttempts++
                return RemoteConfigFetchOutcome.Failed("offline")
            }
        }
        val loader = InnertubeConfigLoader(
            fetcher = offlineFetcher,
            store = object : RemoteConfigStore {
                override fun read(): StoredRemoteConfig? = null
                override fun write(stored: StoredRemoteConfig) = Unit
            },
            baselineSource = FileBaselineConfigSource(findRepoFile("config/innertube.json")),
            endpoints = InnertubeConfigEndpoints.defaults(),
            appVersionCode = appVersionCode,
            isOffline = { true },
        )
        val manager = RemoteConfigManager(loader = loader, appScope = this)

        val result = manager.refresh(force = true)

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertEquals(0, networkAttempts)
        assertEquals(InnertubeClientKeys.ALL, result.appliedClients)
    }

    /** Yayın uçları gerçekten repo kökündeki yolu hedeflemeli. */
    @Test
    fun publishedEndpointsTargetRepoConfigPath() {
        val endpoints = InnertubeConfigEndpoints.defaults()

        assertEquals(2, endpoints.size)
        endpoints.forEach { endpoint ->
            assertTrue(
                "${endpoint.tier} yanlış yolu okuyor: ${endpoint.url}",
                endpoint.url.endsWith("/config/innertube.json"),
            )
        }
    }
}
