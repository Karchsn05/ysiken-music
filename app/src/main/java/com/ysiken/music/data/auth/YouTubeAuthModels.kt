package com.ysiken.music.data.auth

import kotlinx.serialization.Serializable

/**
 * YouTube Music web oturumu.
 *
 * InnerTube, resmi OAuth Bearer token'ı değil; music.youtube.com'un web
 * çerezlerini (`SAPISID` / `__Secure-3PAPISID`) ve bu çerezden türetilen
 * `SAPISIDHASH` başlığını kullanır. Çerez yalnızca Android Keystore ile
 * şifrelenmiş olarak saklanır; düz metin fallback yoktur.
 */
@Serializable
data class YouTubeSession(
    val cookie: String,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    val accountName: String? = null,
    val accountEmail: String? = null,
    val accountChannelHandle: String? = null,
    val accountThumbnail: String? = null,
    val signedInAtMillis: Long = 0L,
) {
    val isLoggedIn: Boolean
        get() = YouTubeCookie.hasSapisid(cookie)

    /** Çerez değerinin loglara/istisnalara sızmasını önler. */
    override fun toString(): String =
        "YouTubeSession(accountName=$accountName, isLoggedIn=$isLoggedIn)"

    fun toAccount(): YouTubeAccount = YouTubeAccount(
        name = accountName,
        email = accountEmail,
        channelHandle = accountChannelHandle,
        thumbnail = accountThumbnail,
    )
}

/** Ayarlar ekranında gösterilen hesap özeti. */
data class YouTubeAccount(
    val name: String? = null,
    val email: String? = null,
    val channelHandle: String? = null,
    val thumbnail: String? = null,
) {
    val label: String
        get() = listOfNotNull(
            name?.trim()?.takeIf { it.isNotEmpty() },
            email?.trim()?.takeIf { it.isNotEmpty() },
        ).distinct().joinToString(" · ").ifBlank {
            channelHandle?.trim()?.takeIf { it.isNotEmpty() } ?: "YouTube Music"
        }
}

/** Auth ekranının tek doğruluk kaynağı. */
sealed interface YouTubeAuthState {
    data object SignedOut : YouTubeAuthState
    data object SigningIn : YouTubeAuthState
    data class SignedIn(val account: YouTubeAccount) : YouTubeAuthState
    data class Error(val message: String) : YouTubeAuthState
}

/** MainActivity'nin kısa süreli Toast bildirimleri için dinlediği olaylar. */
sealed interface YouTubeAuthEvent {
    data object SignedIn : YouTubeAuthEvent
    data object SignedOut : YouTubeAuthEvent
    data class Failed(val message: String) : YouTubeAuthEvent
}

/**
 * OkHttp interceptor'ının ve senkronizasyon motorunun gördüğü dar sözleşme.
 * `currentSession()` ana iş parçacığında da çağrılabilir; yalnızca bellekteki
 * StateFlow değerini okur.
 */
interface YouTubeSessionProvider {
    fun currentSession(): YouTubeSession?

    /** 401 alındığında oturumu geçersiz kılmak için çağrılır. */
    fun onAuthRejected() = Unit
}

/** Android Keystore destekli oturum deposunun testlerde değiştirilebilir yüzü. */
interface YouTubeSessionStore {
    fun load(): YouTubeSession?
    fun save(session: YouTubeSession)
    fun clear()
}

/** Hesap adı/e-postası ve visitorData çözümlemesi. */
interface YouTubeAccountInfoSource {
    suspend fun fetchAccountInfo(cookie: String, visitorData: String?): YouTubeAccount?
    suspend fun fetchVisitorData(cookie: String): String?
}
