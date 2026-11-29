package com.ysiken.music.core.network.config

/**
 * Hangi besleme kademesinin kazandığını bildirir (Errata E3).
 */
enum class ConfigTier {
    /** CDN (jsDelivr / raw GitHub) taze belge. */
    REMOTE_CDN,

    /** Disk LKG — taze, ETag ile doğrulanmış veya bayat yedek. */
    DISK_LKG,

    /** APK içi `config/innertube_baseline.json`. */
    BASELINE_ASSET,

    /** Hiçbir kaynak kullanılabilir değil (statik `Clients` baseline'ı yine de çalışır). */
    NONE,
}

data class InnertubeConfigResolution(
    val tier: ConfigTier,
    val config: RemoteInnertubeConfig?,
    val source: String,
    val appliedClients: Set<String>,
    /** Teşhis: son denemelerin hata özeti (kullanıcıya gösterilmez). */
    val diagnostic: String? = null,
)

/**
 * Faz 4a — Çok kademeli, asla fırlatmayan konfigürasyon yükleyici.
 *
 * Sıra: taze disk LKG → CDN A → CDN B → bayat disk LKG → APK baseline.
 *
 * Tasarım notları:
 *  - `force = false` iken `Cache-Control: max-age` taze sayılan disk kopyası
 *    ağa hiç çıkmaz (pil/veri tasarrufu, rate-limit dostu).
 *  - ETag varsa `If-None-Match` gönderilir; 304 → disk kopyası korunur.
 *  - Her kademe kendi hatalarını yutar; toplam süre en fazla iki kısa HTTP
 *    denemesi + yerel okumadır. Çağıran taraf iptal ederse CancellationException
 *    yukarı akar (fetcher onu yeniden fırlatır).
 *  - Dönen belge her zaman [InnertubeConfigCodec] tarafından doğrulanmıştır.
 */
class InnertubeConfigLoader(
    private val fetcher: RemoteConfigFetcher,
    private val store: RemoteConfigStore,
    private val baselineSource: BaselineConfigSource,
    private val endpoints: List<InnertubeConfigEndpoints.Endpoint> = InnertubeConfigEndpoints.defaults(),
    private val appVersionCode: Long = Long.MAX_VALUE,
    private val isOffline: () -> Boolean = { false },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun load(force: Boolean = false): InnertubeConfigResolution {
        val now = nowMillis()
        val cached = runCatchingCancellable { store.read() }.getOrNull()

        // 1) Taze disk LKG → ağa çıkmadan uygula.
        if (!force && cached != null && cached.isFresh(now)) {
            parse(cached.payload)?.let {
                return resolution(ConfigTier.DISK_LKG, it, "disk-fresh", null)
            }
        }

        var diagnostic: String? = null

        // 2) CDN zinciri (ETag revalidation dahil).
        if (!isOffline()) {
            for (endpoint in endpoints) {
                val outcome = runCatchingCancellable { fetcher.fetch(endpoint.url, cached?.etag) }
                    .getOrElse {
                        RemoteConfigFetchOutcome.Failed("exception:${it.javaClass.simpleName}")
                    }

                when (outcome) {
                    is RemoteConfigFetchOutcome.NotModified -> {
                        val revalidated = cached?.let { parse(it.payload) }
                        if (revalidated != null) {
                            return resolution(
                                ConfigTier.DISK_LKG, revalidated,
                                "disk-revalidated:${endpoint.tier}", null,
                            )
                        }
                        diagnostic = "${endpoint.tier}:not_modified_without_lkg"
                    }

                    is RemoteConfigFetchOutcome.Downloaded -> {
                        when (val parsed = parseResult(outcome.payload)) {
                            is ConfigParseResult.Ok -> {
                                persist(outcome, endpoint.tier, now)
                                return resolution(
                                    ConfigTier.REMOTE_CDN, parsed.config, endpoint.url, null,
                                )
                            }
                            is ConfigParseResult.Rejected ->
                                diagnostic = "${endpoint.tier}:${parsed.reason}"
                        }
                    }

                    is RemoteConfigFetchOutcome.Failed ->
                        diagnostic = "${endpoint.tier}:${outcome.reason}"
                }
            }
        } else {
            diagnostic = "offline"
        }

        // 3) Bayat da olsa son bilinen iyi kopya.
        if (cached != null) {
            parse(cached.payload)?.let {
                return resolution(ConfigTier.DISK_LKG, it, "disk-stale", diagnostic)
            }
        }

        // 4) APK içi baseline (offline-first cold start garantisi).
        val baselinePayload = runCatchingCancellable { baselineSource.load() }.getOrNull()
        if (!baselinePayload.isNullOrBlank()) {
            when (val parsed = parseResult(baselinePayload)) {
                is ConfigParseResult.Ok ->
                    return resolution(ConfigTier.BASELINE_ASSET, parsed.config, "asset", diagnostic)
                is ConfigParseResult.Rejected ->
                    diagnostic = "asset:${parsed.reason}"
            }
        } else if (diagnostic == null) {
            diagnostic = "asset_unavailable"
        }

        return InnertubeConfigResolution(
            tier = ConfigTier.NONE,
            config = null,
            source = "none",
            appliedClients = emptySet(),
            diagnostic = diagnostic ?: "no_source",
        )
    }

    private fun parseResult(payload: String): ConfigParseResult =
        InnertubeConfigCodec.parse(payload, appVersionCode)

    private fun parse(payload: String): RemoteInnertubeConfig? =
        (parseResult(payload) as? ConfigParseResult.Ok)?.config

    private fun persist(
        outcome: RemoteConfigFetchOutcome.Downloaded,
        tier: String,
        now: Long,
    ) {
        val maxAge = (outcome.maxAgeSeconds ?: DEFAULT_MAX_AGE_SECONDS)
            .coerceIn(0L, MAX_MAX_AGE_SECONDS)
        runCatchingCancellable {
            store.write(
                StoredRemoteConfig(
                    payload = outcome.payload,
                    etag = outcome.etag,
                    fetchedAtMillis = now,
                    maxAgeSeconds = maxAge,
                    source = tier,
                ),
            )
        }
    }

    private fun resolution(
        tier: ConfigTier,
        config: RemoteInnertubeConfig,
        source: String,
        diagnostic: String?,
    ) = InnertubeConfigResolution(
        tier = tier,
        config = config,
        source = source,
        appliedClients = InnertubeConfigCodec.toClientContexts(config).keys,
        diagnostic = diagnostic,
    )

    companion object {
        /** Cache-Control yoksa: günde en fazla 2 ağ denemesi. */
        const val DEFAULT_MAX_AGE_SECONDS: Long = 12 * 60 * 60L

        /** Sunucu `max-age`'i absürt büyük olsa bile yılda 1 kez tazelenir. */
        const val MAX_MAX_AGE_SECONDS: Long = 365L * 24 * 60 * 60
    }
}
