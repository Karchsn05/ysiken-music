package com.ysiken.music.core.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Y2 — ağ hedefi politikası.
 *
 * Uzak yapılandırma yalnız burada tanımlı InnerTube host'larına işaret edebilir;
 * oturum çerezleri ve `Authorization` başlıkları yalnız Google/YouTube
 * host'larına eklenir. Host eşleşmesi nokta sınırlıdır: `evil-youtube.com`
 * `youtube.com` sayılmaz.
 */
object NetworkHostPolicy {

    /** InnerTube `baseUrl` için izinli kök alan adları. */
    private val INNERTUBE_BASE_HOSTS = listOf(
        "youtube.com",
        "youtubei.googleapis.com",
    )

    /** Çerez/Authorization taşıyabilecek Google/YouTube host'ları. */
    private val SESSION_HOSTS = listOf(
        "youtube.com",
        "google.com",
        "googleapis.com",
        "ytimg.com",
        "ggpht.com",
        "googleusercontent.com",
        "googlevideo.com",
    )

    /** Referer/Origin gibi tarayıcı kimliği taşıyan URL'ler için izinli host'lar. */
    private val GOOGLE_URL_HOSTS = SESSION_HOSTS

    fun isAllowedInnerTubeBaseUrl(url: String): Boolean = parseHttps(url)?.let { parsed ->
        parsed.username.isEmpty() &&
            parsed.password.isEmpty() &&
            matchesAny(parsed.host, INNERTUBE_BASE_HOSTS)
    } == true

    fun isAllowedGoogleUrl(url: String): Boolean = parseHttps(url)?.let { parsed ->
        parsed.username.isEmpty() &&
            parsed.password.isEmpty() &&
            matchesAny(parsed.host, GOOGLE_URL_HOSTS)
    } == true

    fun isSessionHost(host: String): Boolean =
        host.isNotBlank() && matchesAny(host, SESSION_HOSTS)

    /** VK, kendi oturum çerezini elle ekler; yalnız VK host'larında tutulur. */
    private val VK_HOSTS = listOf("vk.com", "vk.ru")

    fun isVkHost(host: String): Boolean =
        host.isNotBlank() && matchesAny(host, VK_HOSTS)

    fun isCookieHost(host: String): Boolean = isSessionHost(host) || isVkHost(host)

    private fun parseHttps(value: String) =
        value.takeIf {
            it.length <= 2048 &&
                it.startsWith("https://", ignoreCase = true) &&
                // Belirsiz URL'leri reddet: ters bölü, boşluk ve authority
                // içinde '@' (userinfo) parser farklılıklarına yol açabilir.
                it.none { ch -> ch == '\\' || ch.isWhitespace() } &&
                !it.substring(8).substringBefore('/').contains('@')
        }?.toHttpUrlOrNull()

    private fun matchesAny(host: String, suffixes: List<String>): Boolean =
        suffixes.any { suffix ->
            host.equals(suffix, ignoreCase = true) ||
                host.endsWith(".$suffix", ignoreCase = true)
        }
}
