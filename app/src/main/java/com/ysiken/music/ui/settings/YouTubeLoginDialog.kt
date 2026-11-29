package com.ysiken.music.ui.settings

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import com.ysiken.music.R
import com.ysiken.music.data.auth.YouTubeCookie
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogCloseButton
import com.ysiken.music.ui.components.GlassDialogPanel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * RiMusic/InnerTune tarzı, resmi OAuth istemcisi GEREKTİRMEYEN giriş.
 *
 * Google hesabı music.youtube.com'un normal web giriş sayfasında açılır.
 * Yönlendirme music.youtube.com'a döndüğünde `SAPISID` çerezi okunur ve
 * [onLogin] ile şifreli depoya yazılmak üzere yukarı iletilir.
 *
 * Not: Gömülü WebView'de Google bazen "bu tarayıcı güvenli değil" diyebilir;
 * bu yöntem RiMusic'in de kullandığı resmî olmayan fakat istemci kimliği
 * gerektirmeyen yaklaşımdır.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeLoginDialog(
    onDismiss: () -> Unit,
    onLogin: (cookie: String, visitorData: String?, dataSyncId: String?) -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loginCaptured by remember { mutableStateOf(false) }
    var autoContinued by remember { mutableStateOf(false) }
    val delivered = remember { AtomicBoolean(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val evalInFlight = remember { AtomicBoolean(false) }
    val destroyPending = remember { AtomicBoolean(false) }
    val webViewDestroyed = remember { AtomicBoolean(false) }

    fun destroyWebViewOnce(wv: WebView) {
        if (webViewDestroyed.compareAndSet(false, true)) {
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
    }

    fun readLoginCookie(): String? {
        val manager = CookieManager.getInstance()
        val combined = buildString {
            val music = manager.getCookie("https://music.youtube.com").orEmpty()
            if (music.isNotBlank()) append(music)
            val www = manager.getCookie("https://www.youtube.com").orEmpty()
            if (www.isNotBlank()) {
                if (isNotEmpty()) append("; ")
                append(www)
            }
        }
        val cookie = YouTubeCookie.normalize(combined)
        return cookie.takeIf { YouTubeCookie.hasSapisid(it) }
    }

    /**
     * Çerezi URL'den bağımsız okur. Google girişi bazen doğrudan
     * music.youtube.com'a dönmez; hesap/güvenlik panelinde kalır. Bu yüzden
     * music.youtube.com yüklenmesini beklemek yerine SAPISID oluşur oluşmaz
     * oturumu tamamlıyoruz.
     */
    fun captureCookie(): Boolean {
        if (loginCaptured) return true
        val cookie = readLoginCookie() ?: return false
        if (!delivered.compareAndSet(false, true)) return true
        CookieManager.getInstance().flush()

        val webView = webViewRef
        if (webView == null) {
            Handler(Looper.getMainLooper()).post {
                onLogin(cookie, null, null)
                loginCaptured = true
            }
            return true
        }

        val completed = AtomicBoolean(false)
        evalInFlight.set(true)
        fun finishLogin(visitorData: String?, dataSyncId: String?) {
            if (completed.compareAndSet(false, true)) {
                evalInFlight.set(false)
                onLogin(cookie, visitorData, dataSyncId)
                loginCaptured = true
                if (destroyPending.get()) {
                    destroyWebViewOnce(webView)
                }
            }
        }

        val timeoutRunnable = Runnable {
            finishLogin(null, null)
        }
        mainHandler.postDelayed(timeoutRunnable, 2000L)

        mainHandler.post {
            if (webViewDestroyed.get()) {
                mainHandler.removeCallbacks(timeoutRunnable)
                finishLogin(null, null)
                return@post
            }
            val visitorScript =
                "(function() { try { return (typeof window.ytcfg !== 'undefined' && typeof window.ytcfg.get === 'function') ? window.ytcfg.get('VISITOR_DATA') : null; } catch(e) { return null; } })()"
            val syncScript =
                "(function() { try { return (typeof window.ytcfg !== 'undefined' && typeof window.ytcfg.get === 'function') ? window.ytcfg.get('DATASYNC_ID') : null; } catch(e) { return null; } })()"

            webView.evaluateJavascript(visitorScript) { visitorResult ->
                val visitorData = cleanJsString(visitorResult)
                if (webViewDestroyed.get()) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    finishLogin(visitorData, null)
                    return@evaluateJavascript
                }
                webView.evaluateJavascript(syncScript) { syncResult ->
                    mainHandler.removeCallbacks(timeoutRunnable)
                    val dataSyncId = cleanJsString(syncResult)
                    finishLogin(visitorData, dataSyncId)
                }
            }
        }
        return true
    }

    /**
     * Hesap yönetimi sayfasında kalan akışı tamamlar. Kullanıcı zaten
     * doğrulandıysa music.youtube.com'a dönerek YouTube çerezlerinin
     * oluşmasını sağlar.
     */
    fun maybeContinueToMusic(url: String?) {
        if (autoContinued || loginCaptured || url.isNullOrBlank()) return
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return
        if (host == "myaccount.google.com") {
            autoContinued = true
            webViewRef?.loadUrl("https://music.youtube.com/")
        }
    }

    // Giriş çerezi herhangi bir sayfa geçişinde oluşabilir; URL beklemeden
    // periyodik kontrol et. Pencere kapanınca bu döngü iptal edilir.
    LaunchedEffect(Unit) {
        while (!loginCaptured) {
            captureCookie()
            delay(1000)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val wv = webViewRef
            webViewRef = null
            if (wv != null) {
                if (evalInFlight.get()) {
                    destroyPending.set(true)
                    mainHandler.postDelayed({
                        destroyWebViewOnce(wv)
                    }, 2200L)
                } else {
                    destroyWebViewOnce(wv)
                }
            }
        }
    }

    GlassDialog(
        onDismiss = {
            // Kullanıcı pencereyi kapatırken de son bir kez yakalamayı dene.
            captureCookie()
            onDismiss()
        },
        dismissOnClickOutside = false,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) { requestClose ->
        LaunchedEffect(loginCaptured) {
            if (loginCaptured) requestClose()
        }
        GlassDialogPanel(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(0.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.youtube_login_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = stringResource(R.string.youtube_login_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
                IconButton(onClick = {
                    delivered.set(false)
                    isLoading = true
                    webViewRef?.reload()
                }) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.youtube_login_refresh),
                        tint = Color.White.copy(alpha = 0.85f),
                    )
                }
                GlassDialogCloseButton(onClick = requestClose)
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            webViewRef = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)
                            settings.loadsImagesAutomatically = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            // Yerel dosya erişimini kapat: yalnız HTTPS giriş
                            // sayfası yüklenir.
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.allowFileAccessFromFileURLs = false
                            settings.allowUniversalAccessFromFileURLs = false
                            // Google, gömülü WebView'i "wv" ve "Version/4.0"
                            // belirteçlerinden tanır. Sabit, sade bir mobil
                            // Chrome UA'sı kullanarak bu imzayı kaldırıyoruz.
                            val defaultUserAgent = settings.userAgentString
                            settings.userAgentString = LOGIN_USER_AGENT
                            android.util.Log.d(
                                "YouTubeLogin",
                                "WebView UA: $defaultUserAgent -> $LOGIN_USER_AGENT",
                            )

                            webChromeClient = WebChromeClient()
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            webViewClient = object : WebViewClient() {
                                override fun doUpdateVisitedHistory(
                                    view: WebView,
                                    url: String,
                                    isReload: Boolean,
                                ) {
                                    isLoading = false
                                    captureCookie()
                                    maybeContinueToMusic(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    isLoading = false
                                    captureCookie()
                                    maybeContinueToMusic(url)
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val target = request?.url?.toString().orEmpty()
                                    return !(target.startsWith("https://") || target.startsWith("http://"))
                                }
                            }

                            loadUrl(YOUTUBE_LOGIN_URL)
                        }
                    },
                )
            }
        }
    }
}

private const val LOGIN_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/138.0.0.0 Mobile Safari/537.36"

private const val YOUTUBE_LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true" +
        "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue" +
        "%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"

private fun cleanJsString(raw: String?): String? {
    if (raw == null || raw == "null" || raw == "undefined" || raw == "\"\"") return null
    var s = raw.trim()
    if (s.startsWith("\"") && s.endsWith("\"") && s.length >= 2) {
        s = s.substring(1, s.length - 1)
    }
    return s.replace("\\\"", "\"").replace("\\\\", "\\").takeIf { it.isNotBlank() }
}
