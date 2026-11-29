package com.ysiken.music.core.network.config

import com.ysiken.music.core.network.Clients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Faz 4a — Uçtan uca dinamik enjeksiyon.
 *
 * `RemoteConfigManager` doğrulanmış belgeyi `InnertubeClientRegistry`'ye kurar;
 * `Clients` erişimcileri anında yeni değeri döndürür, dokunulmayan yuvalar
 * statik baseline'da kalır.
 */
class RemoteConfigManagerTest {

    @After
    fun tearDown() {
        InnertubeClientRegistry.clear()
    }

    private fun payload(clientVersion: String): String = """
        {
          "schemaVersion": 1,
          "revision": 3,
          "poToken": {"mode": "signals"},
          "clients": {
            "WEB_REMIX": {
              "clientName": "WEB_REMIX",
              "clientVersion": "$clientVersion",
              "clientIndex": "67",
              "userAgent": "TestAgent/2.0",
              "referer": "https://music.youtube.com/",
              "origin": "https://music.youtube.com",
              "extraClient": {"originalUrl": "https://music.youtube.com/"},
              "baseUrl": "https://music.youtube.com/youtubei/v1/"
            }
          }
        }
    """.trimIndent()

    private class FakeFetcher(
        private val outcome: () -> RemoteConfigFetchOutcome = { RemoteConfigFetchOutcome.Failed("no_route") },
    ) : RemoteConfigFetcher {
        val calls = mutableListOf<String>()
        override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome {
            calls += url
            return outcome()
        }
    }

    private fun manager(
        fetcher: RemoteConfigFetcher,
        baseline: String?,
        scope: CoroutineScope,
        offline: Boolean = false,
    ) = RemoteConfigManager(
        loader = InnertubeConfigLoader(
            fetcher = fetcher,
            store = NoopStore(),
            baselineSource = BaselineConfigSource { baseline },
            endpoints = listOf(InnertubeConfigEndpoints.Endpoint("cdn-a", "https://cdn.example/a.json")),
            appVersionCode = 1_000_000L,
            isOffline = { offline },
            nowMillis = { 5_000_000L },
        ),
        appScope = scope,
    )

    private class NoopStore : RemoteConfigStore {
        override fun read(): StoredRemoteConfig? = null
        override fun write(stored: StoredRemoteConfig) = Unit
    }

    @Test
    fun remoteConfigOverridesOnlyProvidedSlots() = runBlocking {
        InnertubeClientRegistry.clear()
        val baselineIos = Clients.baselineByName.getValue(InnertubeClientKeys.IOS)
        val manager = manager(
            fetcher = FakeFetcher { RemoteConfigFetchOutcome.Downloaded(payload("remote-9.9.9"), "\"e\"", 60L) },
            baseline = payload("baseline-1.0"),
            scope = this,
        )

        val result = manager.refresh(force = true)

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals("remote-9.9.9", Clients.WEB_REMIX.clientVersion)
        assertEquals("TestAgent/2.0", Clients.WEB_REMIX.userAgent)
        // Belgede olmayan yuva statik baseline'da kalır.
        assertEquals(baselineIos, Clients.IOS)
        assertEquals(setOf(InnertubeClientKeys.WEB_REMIX), InnertubeClientRegistry.activeKeys())
    }

    @Test
    fun poTokenSignalsAreExposedAfterRefresh() = runBlocking {
        InnertubeClientRegistry.clear()
        val manager = manager(
            fetcher = FakeFetcher { RemoteConfigFetchOutcome.Downloaded(payload("v2"), null, null) },
            baseline = payload("baseline-1.0"),
            scope = this,
        )

        manager.refresh(force = true)

        assertEquals("signals", manager.poTokenSignals?.mode)
    }

    @Test
    fun offlineColdStartAppliesApkBaseline() = runBlocking {
        InnertubeClientRegistry.clear()
        val fetcher = FakeFetcher()
        val manager = manager(fetcher, baseline = payload("baseline-7.0"), scope = this, offline = true)

        val result = manager.refresh(force = true)

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertEquals("baseline-7.0", Clients.WEB_REMIX.clientVersion)
        assertTrue(fetcher.calls.isEmpty())
    }

    @Test
    fun rejectedRemoteConfigLeavesClientsUntouched() = runBlocking {
        InnertubeClientRegistry.clear()
        val baselineWebRemix = Clients.baselineByName.getValue(InnertubeClientKeys.WEB_REMIX)
        val manager = manager(
            fetcher = FakeFetcher { RemoteConfigFetchOutcome.Downloaded("""{"schemaVersion":1}""", null, null) },
            baseline = null,
            scope = this,
        )

        val result = manager.refresh(force = true)

        assertEquals(ConfigTier.NONE, result.tier)
        assertNull(result.config)
        assertEquals(emptySet<String>(), InnertubeClientRegistry.activeKeys())
        assertEquals(baselineWebRemix, Clients.WEB_REMIX)
    }

    @Test
    fun warmUpIsIdempotentPerProcess() = runBlocking {
        InnertubeClientRegistry.clear()
        val fetcher = FakeFetcher { RemoteConfigFetchOutcome.Downloaded(payload("v3"), null, null) }
        val manager = manager(fetcher, baseline = payload("baseline-1.0"), scope = this)

        manager.warmUp()
        manager.warmUp()

        // Arka plan işinin tamamlanmasını bekle (runBlocking child'ı).
        kotlinx.coroutines.delay(100)
        assertEquals(1, fetcher.calls.size)
        assertEquals(ConfigTier.REMOTE_CDN, manager.lastResolution()?.tier)
    }

    /**
     * US-INNERTUBE — foreground yenileme throttle'ı: süreç içinde 15 dakikada
     * en fazla bir yükleme; pencere içindeki çağrı ne ağa ne loader'a iner.
     */
    @Test
    fun foregroundRefreshIsThrottledToFifteenMinutesPerProcess() = runBlocking {
        InnertubeClientRegistry.clear()
        val fetcher = FakeFetcher {
            RemoteConfigFetchOutcome.Downloaded(payload("fg-1.0"), null, null)
        }
        val manager = manager(fetcher, baseline = payload("baseline-1.0"), scope = this)

        manager.nowMillis = { 1_000_000L }
        assertNotNull(manager.refreshOnForegroundThrottled())
        assertEquals(1, fetcher.calls.size)

        // 15 dk - 1 ms: throttle; ikinci yükleme yapılmaz.
        manager.nowMillis = {
            1_000_000L + RemoteConfigManager.FOREGROUND_REFRESH_INTERVAL_MILLIS - 1
        }
        assertNull(manager.refreshOnForegroundThrottled())
        assertEquals(1, fetcher.calls.size)

        // Tam 15 dk: yeni deneme hakkı.
        manager.nowMillis = {
            1_000_000L + RemoteConfigManager.FOREGROUND_REFRESH_INTERVAL_MILLIS
        }
        assertNotNull(manager.refreshOnForegroundThrottled())
        assertEquals(2, fetcher.calls.size)
    }

    /** MainActivity.onStart benzeri art arda çağrılar tek yükleme üretir. */
    @Test
    fun refreshOnForegroundLaunchesSingleLoadPerWindow() = runBlocking {
        InnertubeClientRegistry.clear()
        val fetcher = FakeFetcher {
            RemoteConfigFetchOutcome.Downloaded(payload("fg-async"), null, null)
        }
        val manager = manager(fetcher, baseline = payload("baseline-1.0"), scope = this)
        manager.nowMillis = { 7_000_000L }

        manager.refreshOnForeground()
        manager.refreshOnForeground()
        kotlinx.coroutines.delay(100)

        assertEquals(1, fetcher.calls.size)
        assertEquals(ConfigTier.REMOTE_CDN, manager.lastResolution()?.tier)
        assertEquals("fg-async", Clients.WEB_REMIX.clientVersion)
    }

    /** Foreground yenileme hiçbir koşulda çağırana/scope'a hata fırlatmaz. */
    @Test
    fun refreshOnForegroundSwallowsLoaderFailure() = runBlocking {
        InnertubeClientRegistry.clear()
        val fetcher = FakeFetcher { throw IllegalStateException("boom") }
        val manager = manager(fetcher, baseline = payload("baseline-2.0"), scope = this)
        manager.nowMillis = { 9_000_000L }

        manager.refreshOnForeground()
        kotlinx.coroutines.delay(100)

        // Loader hatası yutuldu; baseline kademesine düşüldü ve scope ayakta.
        assertEquals(ConfigTier.BASELINE_ASSET, manager.lastResolution()?.tier)
        assertEquals("baseline-2.0", Clients.WEB_REMIX.clientVersion)
    }
}
