package com.ysiken.music.core.network.config

import kotlinx.serialization.Serializable

/**
 * Faz 4a — InnerTube istemci konfigürasyonunun mantıksal yuvaları.
 *
 * Anahtar = `Clients` nesnesindeki erişimci adı. Uzak konfigürasyon yalnızca
 * bu yuvaları ezebilir; bilinmeyen anahtar içeren belge katı şema
 * doğrulamasında REDDEDİLİR (uydurma istemci enjeksiyonu imkânsız).
 */
object InnertubeClientKeys {
    const val WEB_REMIX = "WEB_REMIX"
    const val TVHTML5 = "TVHTML5"
    const val WEB = "WEB"
    const val ANDROID_MUSIC = "ANDROID_MUSIC"
    const val VISIONOS = "VISIONOS"
    const val IOS = "IOS"
    const val ANDROID_NO_SDK = "ANDROID_NO_SDK"

    val ALL: Set<String> = linkedSetOf(
        WEB_REMIX, TVHTML5, WEB, ANDROID_MUSIC, VISIONOS, IOS, ANDROID_NO_SDK,
    )
}

/** Errata E4: uzaktan gelen belge için üst boyut sınırı (256 KB). */
const val MAX_INNERTUBE_CONFIG_BYTES: Int = 256 * 1024

/**
 * Uzak konfigürasyon belgesi (v1).
 *
 * Not: [clients] kısmi olabilir — eksik yuvalar APK baseline'ını korur.
 * Bilinmeyen yuva anahtarı ise belgenin tamamını geçersiz kılar.
 */
@Serializable
data class RemoteInnertubeConfig(
    val schemaVersion: Int = 0,
    val revision: Int = 0,
    val generatedAt: String? = null,
    /** Bu versionCode'un altındaki APK'lar belgeyi uygulayamaz (güvenli geri çekilme). */
    val minAppVersionCode: Long? = null,
    val clients: Map<String, RemoteClientConfig> = emptyMap(),
    val poToken: PoTokenSignals? = null,
)

/** Tek bir istemcinin uzaktan güncellenebilir parametre seti. */
@Serializable
data class RemoteClientConfig(
    val clientName: String = "",
    val clientVersion: String = "",
    val clientIndex: String = "",
    val userAgent: String = "",
    val referer: String? = null,
    val origin: String? = null,
    val extraClient: Map<String, String> = emptyMap(),
    val apiFormatVersion: String? = null,
    val baseUrl: String = "",
)

/**
 * PoToken v1 hazırlığı (Errata E5).
 *
 * Bu aşamada YALNIZCA sinyal kancaları ayrıştırılır ve saklanır; istemci
 * davranışı değişmez. [mode] ileride "off" / "signals" / "gvs" gibi
 * değerlerle PoToken üretim stratejisini seçecek, [policyStatusUrl]
 * politika durumunu bildiren uç noktayı taşıyacaktır.
 */
@Serializable
data class PoTokenSignals(
    val mode: String? = null,
    val policyStatusUrl: String? = null,
)
