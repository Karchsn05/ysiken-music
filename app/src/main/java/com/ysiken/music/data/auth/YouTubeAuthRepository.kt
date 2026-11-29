package com.ysiken.music.data.auth

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube Music web oturumunun TEK doğruluk kaynağı.
 *
 * Resmi OAuth/PKCE akışı yoktur. Giriş, WebView'de music.youtube.com'a
 * yapıldıktan sonra alınan çerezle tamamlanır. Çerez Android Keystore ile
 * şifrelenmiş olarak saklanır; uygulama yeniden açıldığında buradan yüklenir.
 *
 * Giriş isteğe bağlıdır: oturum yoksa [currentSession] null döner ve InnerTube
 * anonim olarak çalışmaya devam eder.
 */
@Singleton
class YouTubeAuthRepository @Inject constructor(
    private val store: YouTubeSessionStore,
    private val accountInfo: YouTubeAccountInfoSource,
) : YouTubeSessionProvider {

    private val initialSession: YouTubeSession? =
        runCatching { store.load() }.getOrNull()?.takeIf { it.isLoggedIn }

    private val _session = MutableStateFlow(initialSession)
    val session: StateFlow<YouTubeSession?> = _session.asStateFlow()

    private val _state = MutableStateFlow<YouTubeAuthState>(
        initialSession?.let { YouTubeAuthState.SignedIn(it.toAccount()) }
            ?: YouTubeAuthState.SignedOut,
    )
    val state: StateFlow<YouTubeAuthState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<YouTubeAuthEvent>(
        extraBufferCapacity = 8,
    )
    val events: SharedFlow<YouTubeAuthEvent> = _events.asSharedFlow()

    override fun currentSession(): YouTubeSession? =
        _session.value?.takeIf { it.isLoggedIn }

    /**
     * WebView'den alınan çerezi doğrular, hesap bilgisini çözer ve şifreli
     * depoya yazar. Ağ hatası olsa bile geçerli bir SAPISID varsa oturum
     * kaydedilir; hesap adı fallback olarak "YouTube Music" kalır.
     */
    suspend fun completeLogin(
        rawCookie: String,
        visitorData: String? = null,
        dataSyncId: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val cookie = YouTubeCookie.normalize(rawCookie)
        if (!YouTubeCookie.hasSapisid(cookie)) {
            return@withContext fail("Geçerli YouTube Music oturumu bulunamadı")
        }

        _state.value = YouTubeAuthState.SigningIn

        val resolvedVisitor = visitorData
            ?.takeIf { it.isNotBlank() }
            ?: try {
                accountInfo.fetchVisitorData(cookie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "visitorData alınamadı", error)
                null
            }

        val info = try {
            accountInfo.fetchAccountInfo(cookie, resolvedVisitor)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Hesap bilgisi alınamadı; oturum yine de kaydedilecek", error)
            null
        }

        val session = YouTubeSession(
            cookie = cookie,
            visitorData = resolvedVisitor?.takeIf { it.isNotBlank() },
            dataSyncId = dataSyncId?.takeIf { it.isNotBlank() },
            accountName = info?.name,
            accountEmail = info?.email,
            accountChannelHandle = info?.channelHandle,
            accountThumbnail = info?.thumbnail,
            signedInAtMillis = System.currentTimeMillis(),
        )

        val saved = runCatching { store.save(session) }
            .onFailure { Log.e(TAG, "Oturum şifreli depoya yazılamadı", it) }
            .isSuccess
        if (!saved) {
            _session.value = null
            return@withContext fail("Oturum güvenli depoya yazılamadı")
        }

        _session.value = session
        _state.value = YouTubeAuthState.SignedIn(session.toAccount())
        _events.tryEmit(YouTubeAuthEvent.SignedIn)
        true
    }

    /** Returns false and emits [YouTubeAuthEvent.Failed] if secure deletion fails. */
    suspend fun signOut(): Boolean = withContext(Dispatchers.IO) {
        clearYouTubeWebCookies()
        val clearFailure = runCatching { store.clear() }.exceptionOrNull()
        _session.value = null
        if (clearFailure == null) {
            _state.value = YouTubeAuthState.SignedOut
            _events.tryEmit(YouTubeAuthEvent.SignedOut)
            true
        } else {
            Log.e(TAG, "Oturum deposu temizlenemedi", clearFailure)
            val message = "YouTube Music oturumu güvenli depodan silinemedi"
            _state.value = YouTubeAuthState.Error(message)
            _events.tryEmit(YouTubeAuthEvent.Failed(message))
            false
        }
    }

    /**
     * InnerTube 401 döndürdüğünde çağrılır. Çerez sunucu tarafından geçersiz
     * sayılmıştır; kullanıcı yeniden giriş yapana kadar anonim moda dönülür.
     */
    override fun onAuthRejected() {
        if (_session.value == null) return
        clearYouTubeWebCookies()
        runCatching { store.clear() }
            .onFailure { Log.w(TAG, "Geçersiz oturum deposu temizlenemedi", it) }
        _session.value = null
        val message = "YouTube Music oturumunun süresi doldu; yeniden giriş yap"
        _state.value = YouTubeAuthState.Error(message)
        _events.tryEmit(YouTubeAuthEvent.Failed(message))
    }

    private fun fail(message: String): Boolean {
        _state.value = YouTubeAuthState.Error(message)
        _events.tryEmit(YouTubeAuthEvent.Failed(message))
        return false
    }

    private companion object {
        const val TAG = "YouTubeAuthRepository"
    }
}

fun clearYouTubeWebCookies() {
    runCatching {
        val manager = android.webkit.CookieManager.getInstance()
        val targets = listOf(
            "https://music.youtube.com" to listOf(".youtube.com", "youtube.com", "music.youtube.com"),
            "https://www.youtube.com" to listOf(".youtube.com", "youtube.com", "www.youtube.com"),
            "https://youtube.com" to listOf(".youtube.com", "youtube.com"),
            "https://accounts.youtube.com" to listOf(".youtube.com", "youtube.com", "accounts.youtube.com"),
            "https://accounts.google.com" to listOf(".google.com", "google.com", "accounts.google.com"),
            "https://myaccount.google.com" to listOf(".google.com", "google.com", "myaccount.google.com"),
            "https://google.com" to listOf(".google.com", "google.com"),
            "https://www.google.com" to listOf(".google.com", "google.com", "www.google.com"),
        )
        for ((url, domains) in targets) {
            val header = manager.getCookie(url).orEmpty()
            if (header.isNotBlank()) {
                val names = header.split(';')
                    .map { it.substringBefore('=', "").trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                for (name in names) {
                    manager.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/")
                    for (domain in domains) {
                        manager.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=$domain")
                    }
                }
            }
        }

        // Also sweep well-known YouTube & Google authentication cookies explicitly across all scoped targets
        val wellKnownAuthCookies = listOf(
            "SAPISID", "APISID", "HSID", "SSID", "SID", "LOGIN_INFO",
            "__Secure-3PAPISID", "__Secure-1PAPISID", "__Secure-3PSID", "__Secure-1PSID",
            "__Secure-3PSIDTS", "__Secure-1PSIDTS", "PREF", "YSC",
            "VISITOR_INFO1_LIVE", "VISITOR_PRIVACY_METADATA", "SIDCC", "__Secure-1PSIDCC", "__Secure-3PSIDCC",
        )
        for ((url, domains) in targets) {
            for (name in wellKnownAuthCookies) {
                manager.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/")
                for (domain in domains) {
                    manager.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=$domain")
                }
            }
        }
        manager.flush()
    }.onFailure { error ->
        Log.w("YouTubeAuthRepository", "Çerez temizleme hatası", error)
    }
}
