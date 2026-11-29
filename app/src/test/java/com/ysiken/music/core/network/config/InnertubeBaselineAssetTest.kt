package com.ysiken.music.core.network.config

import android.app.Application
import com.ysiken.music.core.network.Clients
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Faz 4a — APK içi baseline sözleşmesi.
 *
 * 1. `assets/config/innertube_baseline.json` 7 istemcinin tamamını içerir ve
 *    statik `Clients` baseline'larıyla BİREBİR aynıdır (drift = test kırmızı).
 * 2. Uçak modunda (ağ yok, disk cache yok) yükleme baseline'a düşer; arama ve
 *    şarkı çözümlemede kullanılan istemciler eksiksiz kalır.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class InnertubeBaselineAssetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val appVersionCode = 1_000_000L

    @After
    fun tearDown() {
        InnertubeClientRegistry.clear()
    }

    private fun readBaseline(): String {
        val payload = AssetBaselineConfigSource(app).load()
        assertNotNull("baseline asset okunamadı", payload)
        return payload!!
    }

    private fun parsedBaseline(): RemoteInnertubeConfig {
        val parsed = InnertubeConfigCodec.parse(readBaseline(), appVersionCode)
        assertTrue("baseline reddedildi: $parsed", parsed is ConfigParseResult.Ok)
        return (parsed as ConfigParseResult.Ok).config
    }

    @Test
    fun baselineAssetParsesWithStrictSchema() {
        val config = parsedBaseline()

        assertEquals(InnertubeConfigCodec.SUPPORTED_SCHEMA_VERSION, config.schemaVersion)
        assertEquals(InnertubeClientKeys.ALL, config.clients.keys)
    }

    @Test
    fun baselineAssetMatchesStaticClientDefaults() {
        val contexts = InnertubeConfigCodec.toClientContexts(parsedBaseline())

        assertEquals(InnertubeClientKeys.ALL, contexts.keys)
        InnertubeClientKeys.ALL.forEach { key ->
            assertEquals(
                "$key için asset/statik baseline drift'i var",
                Clients.baselineByName[key],
                contexts[key],
            )
        }
    }

    @Test
    fun baselineDeclaresPoTokenV1Signals() {
        val poToken = parsedBaseline().poToken

        assertNotNull(poToken)
        assertEquals("off", poToken?.mode)
    }

    @Test
    fun everyClientHasPlayableEndpointMetadata() {
        val contexts = InnertubeConfigCodec.toClientContexts(parsedBaseline())

        contexts.forEach { (key, context) ->
            assertTrue("$key isim boş", context.clientName.isNotBlank())
            assertTrue("$key sürüm boş", context.clientVersion.isNotBlank())
            assertTrue("$key index boş", context.clientIndex.isNotBlank())
            assertTrue("$key UA boş", context.userAgent.isNotBlank())
            assertTrue("$key baseUrl https değil", context.baseUrl.startsWith("https://"))
        }
    }

    @Test
    fun airplaneModeColdStartFallsBackToAssetAndKeepsClientsUsable() = runBlocking {
        InnertubeClientRegistry.clear()
        var networkAttempts = 0
        val offlineFetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome {
                networkAttempts++
                return RemoteConfigFetchOutcome.Failed("airplane_mode")
            }
        }
        val loader = InnertubeConfigLoader(
            fetcher = offlineFetcher,
            store = FileRemoteConfigStore(tempFolder.newFolder("no-cache")),
            baselineSource = AssetBaselineConfigSource(app),
            endpoints = InnertubeConfigEndpoints.defaults(),
            appVersionCode = appVersionCode,
            isOffline = { true },
        )
        val manager = RemoteConfigManager(loader = loader, appScope = this)

        val result = manager.refresh(force = true)

        // Uçak modu: ağa hiç çıkılmadı, baseline asset uygulandı.
        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertEquals(0, networkAttempts)
        assertEquals(InnertubeClientKeys.ALL, result.appliedClients)

        // Arama (WEB_REMIX/WEB) ve player rotasyonu (VISIONOS/ANDROID_NO_SDK) hazır.
        assertEquals("https://music.youtube.com/youtubei/v1/", Clients.WEB_REMIX.baseUrl)
        assertEquals("https://www.youtube.com/youtubei/v1/", Clients.WEB.baseUrl)
        assertEquals("https://youtubei.googleapis.com/youtubei/v1/", Clients.VISIONOS.baseUrl)
        assertEquals("https://youtubei.googleapis.com/youtubei/v1/", Clients.ANDROID_NO_SDK.baseUrl)
        assertEquals("MOBILE", Clients.VISIONOS.extraClient["platform"])
        assertEquals(InnertubeClientKeys.ALL, InnertubeClientRegistry.activeKeys())
    }

    @Test
    fun registryOverrideSwapsSingleClientAndClearRestoresBaseline() {
        InnertubeClientRegistry.clear()
        val original = Clients.baselineByName.getValue(InnertubeClientKeys.WEB_REMIX)
        val originalIos = Clients.baselineByName.getValue(InnertubeClientKeys.IOS)
        val patched = original.copy(clientVersion = "9.9.9", userAgent = "Patched/1.0")

        InnertubeClientRegistry.install(mapOf(InnertubeClientKeys.WEB_REMIX to patched))

        assertEquals("9.9.9", Clients.WEB_REMIX.clientVersion)
        assertEquals("Patched/1.0", Clients.WEB_REMIX.userAgent)
        // Dokunulmayan yuva statik baseline'da kalır.
        assertEquals(originalIos, Clients.IOS)

        InnertubeClientRegistry.clear()

        assertEquals(original, Clients.WEB_REMIX)
    }
}
