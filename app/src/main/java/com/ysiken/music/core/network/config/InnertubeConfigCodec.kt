package com.ysiken.music.core.network.config

import com.ysiken.music.core.network.ClientContext
import kotlinx.serialization.json.Json

/**
 * Faz 4a — Katı şema doğrulayıcı (Errata E5).
 *
 * Kurallar:
 *  - 256 KB üstü belge hiç ayrıştırılmaz.
 *  - `ignoreUnknownKeys = true`: şemada olmayan alanlar ileriye dönük uyumluluk için yoksayılır.
 *  - Bilinmeyen istemci yuvaları yoksayılır (ileri uyumluluk); bilinen yuvalar katı kurallarla doğrulanır.
 *  - `baseUrl`/`referer`/`origin`/`policyStatusUrl` yalnızca HTTPS olabilir.
 *  - Belge `minAppVersionCode` ile bu APK'dan daha yeni bir sürüm istiyorsa reddedilir.
 *
 * Reddedilen belge hiçbir zaman uygulanmaz; çağıran katman bir sonraki
 * besleme kademesine (disk LKG → APK baseline) düşer.
 */
object InnertubeConfigCodec {

    const val SUPPORTED_SCHEMA_VERSION = 1

    private const val MAX_TEXT = 512
    private const val MAX_EXTRA_ENTRIES = 16
    private val ALLOWED_API_FORMAT_VERSIONS = setOf("1", "2")

    /** Uzak belge için JSON: ileriye dönük uyumluluk (forward compatibility). */
    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** APK içi baseline için de aynı katılık geçerlidir. */
    fun parse(payload: String, appVersionCode: Long): ConfigParseResult {
        val byteSize = payload.toByteArray(Charsets.UTF_8).size
        if (byteSize > MAX_INNERTUBE_CONFIG_BYTES) {
            return ConfigParseResult.Rejected(
                "payload_too_large: $byteSize > $MAX_INNERTUBE_CONFIG_BYTES",
            )
        }
        if (payload.isBlank()) return ConfigParseResult.Rejected("empty_payload")

        val config = runCatchingCancellable {
            strictJson.decodeFromString(RemoteInnertubeConfig.serializer(), payload)
        }.getOrElse { error ->
            return ConfigParseResult.Rejected("schema_error: ${error.message?.take(160)}")
        }

        val problem = validate(config, appVersionCode) ?: return ConfigParseResult.Ok(config)
        return ConfigParseResult.Rejected(problem)
    }

    /** Doğrulanmış belgeyi istemci bağlamlarına çevirir (eksik yuvalar baseline'da kalır). */
    fun toClientContexts(config: RemoteInnertubeConfig): Map<String, ClientContext> =
        config.clients
            .filterKeys { it in InnertubeClientKeys.ALL }
            .mapValues { (_, client) ->
                ClientContext(
                    clientName = client.clientName,
                    clientVersion = client.clientVersion,
                    clientIndex = client.clientIndex,
                    userAgent = client.userAgent,
                    referer = client.referer,
                    origin = client.origin,
                    extraClient = client.extraClient,
                    apiFormatVersion = client.apiFormatVersion,
                    baseUrl = client.baseUrl,
                )
            }

    /** @return null = geçerli; aksi halde red sebebi. */
    internal fun validate(config: RemoteInnertubeConfig, appVersionCode: Long): String? {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            return "unsupported_schema_version: ${config.schemaVersion}"
        }
        if (config.revision < 0) return "invalid_revision"
        if (config.clients.isEmpty()) return "empty_clients"
        if (config.minAppVersionCode != null && config.minAppVersionCode > appVersionCode) {
            return "app_too_old: ${config.minAppVersionCode} > $appVersionCode"
        }
        config.generatedAt?.let { if (!isShortText(it)) return "invalid_generated_at" }

        config.clients.forEach { (key, client) ->
            if (key !in InnertubeClientKeys.ALL) return@forEach
            if (key.isBlank()) return "blank_client_key"

            if (!isShortText(client.clientName)) return "invalid_client_name: $key"
            if (!isShortText(client.clientVersion)) return "invalid_client_version: $key"
            if (!isShortText(client.clientIndex)) return "invalid_client_index: $key"
            if (!isShortText(client.userAgent)) return "invalid_user_agent: $key"

            if (!com.ysiken.music.core.network.NetworkHostPolicy.isAllowedInnerTubeBaseUrl(client.baseUrl) ||
                !client.baseUrl.endsWith('/')
            ) {
                return "invalid_base_url: $key"
            }
            client.referer?.let {
                if (!com.ysiken.music.core.network.NetworkHostPolicy.isAllowedGoogleUrl(it)) {
                    return "invalid_referer: $key"
                }
            }
            client.origin?.let {
                if (!com.ysiken.music.core.network.NetworkHostPolicy.isAllowedGoogleUrl(it)) {
                    return "invalid_origin: $key"
                }
            }
            client.apiFormatVersion?.let {
                if (it !in ALLOWED_API_FORMAT_VERSIONS) return "invalid_api_format_version: $key"
            }

            if (client.extraClient.size > MAX_EXTRA_ENTRIES) return "too_many_extra_client: $key"
            client.extraClient.forEach { (k, v) ->
                if (k.isBlank() || k.length > MAX_TEXT || v.length > MAX_TEXT) {
                    return "invalid_extra_client: $key"
                }
            }
        }

        config.poToken?.let { po ->
            po.mode?.let { if (it.length > 64) return "invalid_potoken_mode" }
            po.policyStatusUrl?.let {
                if (!isHttps(it) || it.length > MAX_TEXT) return "invalid_potoken_policy_url"
            }
        }

        return null
    }

    private fun isShortText(value: String): Boolean =
        value.isNotBlank() && value.length <= MAX_TEXT

    private fun isHttps(value: String): Boolean =
        value.length <= MAX_TEXT && value.startsWith("https://", ignoreCase = true)
}

/** Ayrıştırma sonucu — red sebepleri telemetri/log için korunur. */
sealed interface ConfigParseResult {
    data class Ok(val config: RemoteInnertubeConfig) : ConfigParseResult
    data class Rejected(val reason: String) : ConfigParseResult
}
