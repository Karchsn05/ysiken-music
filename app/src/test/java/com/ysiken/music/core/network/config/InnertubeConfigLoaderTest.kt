package com.ysiken.music.core.network.config

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Faz 4a — Çok kademeli yükleme, katı şema ve önbellek sözleşmesi.
 *
 * Ağ yok: fetcher/store/baseline tamamen sahte. Bu testler uçak modu,
 * bozuk CDN yanıtı, rate-limit ve boyut saldırısı senaryolarını kapsar.
 */
class InnertubeConfigLoaderTest {

    private val endpoints = listOf(
        InnertubeConfigEndpoints.Endpoint("cdn-a", "https://cdn.example/a.json"),
        InnertubeConfigEndpoints.Endpoint("cdn-b", "https://raw.example/b.json"),
    )

    private val appVersionCode = 1_000_000L

    // ---------- Yardımcılar ----------

    private fun configPayload(
        clientVersion: String = "9.9.9",
        clientKey: String = InnertubeClientKeys.WEB_REMIX,
        baseUrl: String = "https://music.youtube.com/youtubei/v1/",
        poTokenJson: String? = null,
        minAppVersionCode: Long? = null,
        extraTopLevelJson: String? = null,
    ): String = buildString {
        append("{")
        append("\"schemaVersion\":1,")
        append("\"revision\":7,")
        if (minAppVersionCode != null) append("\"minAppVersionCode\":$minAppVersionCode,")
        if (poTokenJson != null) append("\"poToken\":$poTokenJson,")
        if (extraTopLevelJson != null) append("$extraTopLevelJson,")
        append("\"clients\":{\"$clientKey\":{")
        append("\"clientName\":\"WEB_REMIX\",")
        append("\"clientVersion\":\"$clientVersion\",")
        append("\"clientIndex\":\"67\",")
        append("\"userAgent\":\"TestAgent/1.0\",")
        append("\"referer\":\"https://music.youtube.com/\",")
        append("\"origin\":\"https://music.youtube.com\",")
        append("\"extraClient\":{\"originalUrl\":\"https://music.youtube.com/\"},")
        append("\"baseUrl\":\"$baseUrl\"")
        append("}}")
        append("}")
    }

    private class FakeFetcher(
        private val handler: suspend (url: String, etag: String?) -> RemoteConfigFetchOutcome,
    ) : RemoteConfigFetcher {
        val calls = mutableListOf<Pair<String, String?>>()
        override suspend fun fetch(url: String, etag: String?): RemoteConfigFetchOutcome {
            calls += url to etag
            return handler(url, etag)
        }
    }

    private class InMemoryStore(var stored: StoredRemoteConfig? = null) : RemoteConfigStore {
        var writeCount = 0
        override fun read(): StoredRemoteConfig? = stored
        override fun write(stored: StoredRemoteConfig) {
            writeCount++
            this.stored = stored
        }
    }

    private fun loader(
        fetcher: RemoteConfigFetcher,
        store: RemoteConfigStore,
        baseline: String? = configPayload(clientVersion = "baseline-1.0"),
        offline: Boolean = false,
        now: Long = 1_000_000L,
    ) = InnertubeConfigLoader(
        fetcher = fetcher,
        store = store,
        baselineSource = BaselineConfigSource { baseline },
        endpoints = endpoints,
        appVersionCode = appVersionCode,
        isOffline = { offline },
        nowMillis = { now },
    )

    private fun staleCache(payload: String, etag: String? = "\"v1\"") = StoredRemoteConfig(
        payload = payload,
        etag = etag,
        fetchedAtMillis = 0L,
        maxAgeSeconds = 60L,
        source = "cdn-a",
    )

    private fun freshCache(payload: String) = StoredRemoteConfig(
        payload = payload,
        etag = "\"fresh\"",
        fetchedAtMillis = 1_000_000L,
        maxAgeSeconds = 3600L,
        source = "cdn-a",
    )

    // ---------- Kademe sırası ----------

    @Test
    fun freshDiskCacheSkipsNetworkEntirely() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> error("ağa çıkılmamalıydı") }
        val store = InMemoryStore(freshCache(configPayload("cached-1.0")))

        val result = loader(fetcher, store).load(force = false)

        assertEquals(ConfigTier.DISK_LKG, result.tier)
        assertEquals("disk-fresh", result.source)
        assertEquals("cached-1.0", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertTrue(fetcher.calls.isEmpty())
        assertEquals(0, store.writeCount)
    }

    @Test
    fun forceIgnoresFreshCacheAndRefreshesFromCdn() = runBlocking {
        val fetcher = FakeFetcher { _, _ ->
            RemoteConfigFetchOutcome.Downloaded(configPayload("remote-2.0"), "\"v2\"", 120L)
        }
        val store = InMemoryStore(freshCache(configPayload("cached-1.0")))

        val result = loader(fetcher, store).load(force = true)

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals("remote-2.0", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertEquals("cdn-a", store.stored?.source)
        assertEquals("\"v2\"", store.stored?.etag)
    }

    @Test
    fun cdnFailureFallsBackToSecondaryCdn() = runBlocking {
        val fetcher = FakeFetcher { url, _ ->
            if (url.contains("cdn.example")) {
                RemoteConfigFetchOutcome.Failed("http_503")
            } else {
                RemoteConfigFetchOutcome.Downloaded(configPayload("from-b"), "\"b\"", 300L)
            }
        }
        val store = InMemoryStore()

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals(endpoints[1].url, result.source)
        assertEquals("cdn-b", store.stored?.source)
        assertEquals(2, fetcher.calls.size)
    }

    @Test
    fun bothCdnsFailingFallsBackToStaleLkg() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Failed("http_500") }
        val store = InMemoryStore(staleCache(configPayload("stale-lkg")))

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.DISK_LKG, result.tier)
        assertEquals("disk-stale", result.source)
        assertEquals("stale-lkg", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertTrue(result.diagnostic.orEmpty().contains("cdn-b"))
    }

    @Test
    fun offlineSkipsNetworkAndUsesApkBaseline() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> error("uçak modunda ağ denemesi yapılmamalı") }
        val store = InMemoryStore()

        val result = loader(fetcher, store, offline = true).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertEquals("asset", result.source)
        assertTrue(fetcher.calls.isEmpty())
        assertEquals("offline", result.diagnostic)
        assertEquals(InnertubeClientKeys.WEB_REMIX, result.appliedClients.single())
    }

    @Test
    fun offlineWithFreshCacheServesDiskLkgWithoutNetwork() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> error("ağa çıkılmamalı") }
        val store = InMemoryStore(freshCache(configPayload("cached-offline")))

        val result = loader(fetcher, store, offline = true).load()

        assertEquals(ConfigTier.DISK_LKG, result.tier)
        assertEquals("disk-fresh", result.source)
        assertTrue(fetcher.calls.isEmpty())
    }

    @Test
    fun offlineWithStaleCacheStillServesLastKnownGood() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> error("ağa çıkılmamalı") }
        val store = InMemoryStore(staleCache(configPayload("stale-offline")))

        val result = loader(fetcher, store, offline = true).load()

        assertEquals(ConfigTier.DISK_LKG, result.tier)
        assertEquals("disk-stale", result.source)
        assertEquals("stale-offline", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertTrue(fetcher.calls.isEmpty())
    }

    @Test
    fun fetcherExceptionIsSwallowedAndBaselineIsUsed() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> throw IllegalStateException("boom") }
        val store = InMemoryStore()

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("exception"))
    }

    @Test
    fun cancellationFromFetcherIsPropagated() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> throw CancellationException("cancelled") }

        try {
            loader(fetcher, InMemoryStore()).load()
            throw AssertionError("CancellationException should escape the loader")
        } catch (expected: CancellationException) {
            assertEquals("cancelled", expected.message)
        }
    }

    @Test
    fun malformedCdnPayloadFallsThroughToNextEndpoint() = runBlocking {
        val fetcher = FakeFetcher { url, _ ->
            if (url == endpoints.first().url) {
                RemoteConfigFetchOutcome.Downloaded("{malformed", null, null)
            } else {
                RemoteConfigFetchOutcome.Downloaded(configPayload("from-secondary"), null, null)
            }
        }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals(endpoints[1].url, result.source)
        assertEquals("from-secondary", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertEquals(2, fetcher.calls.size)
    }

    @Test
    fun noSourceAtAllYieldsNoneWithoutThrowing() = runBlocking {
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Failed("offline") }
        val store = InMemoryStore()

        val result = loader(fetcher, store, baseline = null).load()

        assertEquals(ConfigTier.NONE, result.tier)
        assertNull(result.config)
        assertTrue(result.appliedClients.isEmpty())
    }

    // ---------- ETag / Cache-Control ----------

    @Test
    fun notModifiedRevalidatesLkgAndKeepsCachedPayload() = runBlocking {
        val cachedPayload = configPayload("cached-1.0")
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.NotModified }
        val store = InMemoryStore(staleCache(cachedPayload, etag = "\"etag-1\""))

        val result = loader(fetcher, store).load(force = true)

        assertEquals(ConfigTier.DISK_LKG, result.tier)
        assertEquals("disk-revalidated:cdn-a", result.source)
        assertEquals("\"etag-1\"", fetcher.calls.single().second)
        assertEquals("cached-1.0", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertEquals(0, store.writeCount)
    }

    @Test
    fun notModifiedWithoutLkgContinuesToNextTier() = runBlocking {
        val fetcher = FakeFetcher { url, _ ->
            if (url.contains("cdn.example")) {
                RemoteConfigFetchOutcome.NotModified
            } else {
                RemoteConfigFetchOutcome.Downloaded(configPayload("from-b"), null, null)
            }
        }

        val result = loader(fetcher, InMemoryStore()).load(force = true)

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals(endpoints[1].url, result.source)
    }

    @Test
    fun cacheControlMaxAgeIsPersisted() = runBlocking {
        val fetcher = FakeFetcher { _, _ ->
            RemoteConfigFetchOutcome.Downloaded(configPayload(), null, 900L)
        }
        val store = InMemoryStore()

        loader(fetcher, store).load()

        assertEquals(900L, store.stored?.maxAgeSeconds)
    }

    @Test
    fun missingCacheControlUsesDefaultMaxAge() = runBlocking {
        val fetcher = FakeFetcher { _, _ ->
            RemoteConfigFetchOutcome.Downloaded(configPayload(), null, null)
        }
        val store = InMemoryStore()

        loader(fetcher, store).load()

        assertEquals(InnertubeConfigLoader.DEFAULT_MAX_AGE_SECONDS, store.stored?.maxAgeSeconds)
    }

    @Test
    fun cacheControlParserHandlesRealHeaders() {
        assertEquals(60L, OkHttpRemoteConfigFetcher.parseMaxAge("public, max-age=60"))
        assertEquals(3600L, OkHttpRemoteConfigFetcher.parseMaxAge("max-age=3600, must-revalidate"))
        assertEquals(0L, OkHttpRemoteConfigFetcher.parseMaxAge("no-cache, max-age=0"))
        assertNull(OkHttpRemoteConfigFetcher.parseMaxAge("no-store"))
        assertNull(OkHttpRemoteConfigFetcher.parseMaxAge(null))
    }

    // ---------- Katı şema / boyut sınırı ----------

    @Test
    fun oversizedPayloadIsRejectedBySizeCap() = runBlocking {
        val oversized = "x".repeat(MAX_INNERTUBE_CONFIG_BYTES + 1)
        val fetcher = FakeFetcher { _, _ ->
            RemoteConfigFetchOutcome.Downloaded(oversized, null, null)
        }
        val store = InMemoryStore()

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("payload_too_large"))
        assertEquals(0, store.writeCount)
    }

    @Test
    fun oversizedDiskCacheIsNotTrusted() = runBlocking {
        val store = InMemoryStore(staleCache("x".repeat(MAX_INNERTUBE_CONFIG_BYTES + 1)))
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Failed("http_500") }

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
    }

    @Test
    fun unknownClientKeyIsIgnoredForForwardCompatibility() = runBlocking {
        val payload = """
            {
              "schemaVersion": 1,
              "revision": 7,
              "clients": {
                "WEB_REMIX": {
                  "clientName": "WEB_REMIX",
                  "clientVersion": "9.9.9",
                  "clientIndex": "67",
                  "userAgent": "TestAgent/1.0",
                  "baseUrl": "https://music.youtube.com/youtubei/v1/"
                },
                "FUTURE_CLIENT": {
                  "clientName": "FUTURE_CLIENT",
                  "clientVersion": "1.0.0",
                  "clientIndex": "999",
                  "userAgent": "Future/1.0",
                  "baseUrl": "https://future.youtube.com/"
                }
              }
            }
        """.trimIndent()
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }
        val store = InMemoryStore()

        val result = loader(fetcher, store).load()

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals("9.9.9", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertNotNull(result.config?.clients?.get("FUTURE_CLIENT"))
        val contexts = InnertubeConfigCodec.toClientContexts(result.config!!)
        assertTrue(contexts.containsKey(InnertubeClientKeys.WEB_REMIX))
        assertTrue(!contexts.containsKey("FUTURE_CLIENT"))
    }

    @Test
    fun unknownTopLevelFieldIsIgnoredForForwardCompatibility() = runBlocking {
        val payload = configPayload(extraTopLevelJson = "\"bogus\":1")
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertEquals("9.9.9", result.config?.clients?.get(InnertubeClientKeys.WEB_REMIX)?.clientVersion)
        assertNull(result.diagnostic)
    }

    @Test
    fun nonHttpsBaseUrlIsRejected() = runBlocking {
        val payload = configPayload(baseUrl = "http://music.youtube.com/youtubei/v1/")
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("invalid_base_url"))
    }

    @Test
    fun configRequiringNewerAppIsRejected() = runBlocking {
        val payload = configPayload(minAppVersionCode = appVersionCode + 1)
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("app_too_old"))
    }

    @Test
    fun unsupportedSchemaVersionIsRejected() = runBlocking {
        val payload = configPayload().replace("\"schemaVersion\":1", "\"schemaVersion\":99")
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("unsupported_schema_version"))
    }

    @Test
    fun emptyClientMapIsRejected() = runBlocking {
        val payload = """{"schemaVersion":1,"revision":1,"clients":{}}"""
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("empty_clients"))
    }

    // ---------- PoToken v1 sinyalleri ----------

    @Test
    fun poTokenSignalsAreParsedWithoutAffectingValidation() = runBlocking {
        val payload = configPayload(
            poTokenJson = """{"mode":"signals","policyStatusUrl":"https://example.com/policy"}""",
        )
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.REMOTE_CDN, result.tier)
        assertNotNull(result.config?.poToken)
        assertEquals("signals", result.config?.poToken?.mode)
        assertEquals("https://example.com/policy", result.config?.poToken?.policyStatusUrl)
    }

    @Test
    fun nonHttpsPolicyStatusUrlIsRejected() = runBlocking {
        val payload = configPayload(poTokenJson = """{"mode":"signals","policyStatusUrl":"http://x/p"}""")
        val fetcher = FakeFetcher { _, _ -> RemoteConfigFetchOutcome.Downloaded(payload, null, null) }

        val result = loader(fetcher, InMemoryStore()).load()

        assertEquals(ConfigTier.BASELINE_ASSET, result.tier)
        assertTrue(result.diagnostic.orEmpty().contains("invalid_potoken_policy_url"))
    }
}
