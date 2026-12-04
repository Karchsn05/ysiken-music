package com.ysiken.music.ui.settings

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogCloseButton
import com.ysiken.music.ui.components.GlassDialogPanel

private const val VK_AUTH_URL =
    "https://oauth.vk.com/authorize?client_id=2685278&scope=audio,docs,offline&redirect_uri=https://oauth.vk.com/blank.html&display=mobile&response_type=token&v=5.131"

/**
 * 100% otomatik ve resmi VKontakte OAuth giriş ekranı.
 * 
 * VK OAuth tamamlandığında 'oauth.vk.com/blank.html' veya 'oauth.vk.ru/blank.html' sayfasına yönlendirir.
 * blank.html üzerinde VK'nın 'Пожалуйста, не копируйте данные...' Rusça uyarısı yer alır.
 * Bu bileşen:
 * 1) Yönlendirmeyi authorize URL'i ile karıştırmadan kesin olarak ayırt eder.
 * 2) blank.html tetiklendiği an sayfayı gizler, Rusça metni kullanıcıya asla göstermez.
 * 3) JS Bridge ve evaluateJavascript ile access_token'ı anında yakalar, kaydeder ve pencereyi kapatır.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VkLoginDialog(
    onDismiss: () -> Unit,
    onSuccess: (user: String, token: String) -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var isAuthenticating by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // E3 (REV9/P1-3): M3 Surface (uygulamanın TEK beyaz/krem penceresi) →
    // ORTAK GlassDialog kabuğu + koyu cam panel (0xFF141416 @ 0.94 + beyaz
    // 0.35 kenarlık, r24). WebView ayakta kalır; açılış fadeIn+scaleIn(0.92→1),
    // çıkış fade. Dış dokunuşla kapatma KAPALI (eski karar korunur) — X ile.
    GlassDialog(
        onDismiss = onDismiss,
        dismissOnClickOutside = false,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(0.dp),
        ) {
            // Üst Başlık Çubuğu
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "VKontakte Girişi",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        // P3-6 (REV9): pazarlama süsü + siz-ton → kısa sen-ton.
                        text = if (isAuthenticating) "Bağlantı kuruluyor..." else "Güvenli VK girişi",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }

                Row {
                    IconButton(onClick = {
                        isLoading = true
                        isAuthenticating = false
                        webViewRef?.visibility = View.VISIBLE
                        webViewRef?.reload()
                    }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Yenile",
                            tint = Color.White.copy(alpha = 0.85f),
                        )
                    }
                    GlassDialogCloseButton(
                        onClick = requestClose,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }

            if (isLoading || isAuthenticating) {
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
                            settings.databaseEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)

                            webChromeClient = android.webkit.WebChromeClient()

                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            // O3: JavaScript köprüsü KALDIRILDI. Token yalnız
                            // doğrulanmış VK blank.html yönlendirmesinden okunur;
                            // yüklenen her sayfaya Kotlin köprüsü açılmaz.

                            webViewClient = object : WebViewClient() {
                                private fun checkRedirect(view: WebView?, targetUrl: String?): Boolean {
                                    val url = targetUrl.orEmpty()
                                    if (isBlankRedirect(url)) {
                                        // Hedef yönlendirme geldi — sayfayı derhal gizle
                                        isAuthenticating = true
                                        view?.visibility = View.INVISIBLE

                                        // 1) Doğrudan URL üzerinden ayrıştırmayı dene
                                        if (parseAndDeliver(url, onSuccess, onDismiss)) {
                                            return true
                                        }

                                        // 2) JavaScript üzerinden window.location.hash ve href'i oku
                                        view?.evaluateJavascript(
                                            "(function() { return (window.location.hash || '') + '|||' + (window.location.href || ''); })();",
                                        ) { jsResult ->
                                            val clean = jsResult?.trim('"', '\'') ?: ""
                                            parseAndDeliver(clean, onSuccess, onDismiss)
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    isLoading = true
                                    checkRedirect(view, url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    isLoading = false
                                    if (checkRedirect(view, url)) return

                                    // Fragman tarayıcıdan sunucuya gitmez; yönlendirme
                                    // URL'inde görünmüyorsa location'dan oku ve doğrula.
                                    view?.evaluateJavascript(
                                        "(function() { return (window.location.hash || '') + '|||' + (window.location.href || ''); })();",
                                    ) { jsResult ->
                                        val clean = jsResult?.trim('"', '\'') ?: ""
                                        parseAndDeliver(clean, onSuccess, onDismiss)
                                    }
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    checkRedirect(view, url)
                                }

                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    if (checkRedirect(view, url)) {
                                        return true
                                    }
                                    return super.shouldOverrideUrlLoading(view, request)
                                }
                            }

                            loadUrl(VK_AUTH_URL)
                        }
                    },
                    onRelease = { webView ->
                        webViewRef = null
                        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                        webView.stopLoading()
                        webView.loadUrl("about:blank")
                        webView.clearHistory()
                        webView.removeAllViews()
                        webView.destroy()
                    },
                )

                // Yetkilendirme tamamlanırken kullanıcıya gösterilecek durum
                if (isAuthenticating) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Hesabın bağlanıyor...",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        Text(
                            "Erişim anahtarı doğrulanıyor ve kaydediliyor.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.65f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * URL'in OAuth hedef blank.html yönlendirmesi olup olmadığını kontrol eder.
 * Başlangıçtaki authorize parametresi olan redirect_uri=...blank.html ile karışmasını kesinlikle engeller.
 */
private fun isBlankRedirect(url: String): Boolean {
    if (url.isBlank()) return false
    // Eğer istek henüz giriş ekranı ise (authorize veya redirect_uri içeriyorsa) yönlendirme değildir
    if (url.contains("authorize") || url.contains("redirect_uri=")) return false

    // O3: yalnız TAM eşleşen VK OAuth host'u + /blank.html kabul edilir.
    // "access_token= içeren herhangi host" kuralı kaldırıldı.
    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    val isVkHost = host == "oauth.vk.com" || host == "oauth.vk.ru"
    val isBlankPath = uri.path.orEmpty() == "/blank.html"
    return uri.scheme == "https" && isVkHost && isBlankPath &&
        (url.contains("access_token=") || url.contains("error="))
}

/**
 * URL veya Hash dizesinden access_token ve user_id'yi ayıklar ve ana iş parçacığına iletir.
 */
private fun parseAndDeliver(
    rawText: String,
    onSuccess: (user: String, token: String) -> Unit,
    onDismiss: () -> Unit,
): Boolean {
    if (rawText.isBlank()) return false

    // O3: yalnız gerçek VK blank.html URL'si işlenir. Alt-dizgi kontrolü
    // yeterli değildir; href'i Uri olarak ayrıştırıp host+path'i doğrula.
    val href = rawText.substringAfterLast("|||").trim().ifBlank { rawText.trim() }
    val redirectUri = runCatching { android.net.Uri.parse(href) }.getOrNull() ?: return false
    val redirectHost = redirectUri.host?.lowercase()
    val isVkRedirect = redirectUri.scheme == "https" &&
        (redirectHost == "oauth.vk.com" || redirectHost == "oauth.vk.ru") &&
        redirectUri.path.orEmpty() == "/blank.html"
    if (!isVkRedirect) return false

    if (rawText.contains("access_token=")) {
        val accessToken = rawText.substringAfter("access_token=").substringBefore("&").substringBefore("|||").trim()
        val userId = if (rawText.contains("user_id=")) {
            rawText.substringAfter("user_id=").substringBefore("&").substringBefore("|||").trim()
        } else ""

        val cm = CookieManager.getInstance()
        val domains = listOf(
            "https://vk.com",
            "https://m.vk.com",
            "https://vk.ru",
            "https://m.vk.ru",
            "https://login.vk.com",
            "https://id.vk.com",
            "https://id.vk.ru"
        )
        val sb = StringBuilder()
        for (domain in domains) {
            val c = cm.getCookie(domain).orEmpty()
            if (c.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("; ")
                sb.append(c)
            }
        }
        val allCookies = sb.toString()
        val tokenToSave = if (allCookies.contains("remixsid")) allCookies else accessToken

        if (tokenToSave.isNotBlank()) {
            val userLabel = if (userId.isNotBlank()) "VK-$userId" else "VK Kullanıcısı"
            Handler(Looper.getMainLooper()).post {
                onSuccess(userLabel, tokenToSave)
            }
            return true
        }
    }

    if (isErrorRedirect(rawText)) {
        Handler(Looper.getMainLooper()).post {
            onDismiss()
        }
        return true
    }

    return false
}

/** OAuth hata parametresi: gerçek anahtar=değer çifti olarak error= —
 *  ?&# ayraçlarından biri ile başlar ve boş olmayan bir değer alır
 *  (örn. error=access_denied&error_description=...). Serbest metin içinde
 *  'error=' geçişi bu eşleşmeye girmez. */
private val VK_ERROR_PARAM = Regex("[?&#]error=([^&#]+)")

/**
 * Sıkılaştırma (2026-10-05): eski 'rawText.contains("error=")' araması çok
 * gevşekti — VK sayfasındaki herhangi bir query/hash parçasında 'error='
 * geçerse diyalog sessizce kapanıp token'ı kaçırabiliyordu. Artık diyalog
 * yalnız blank.html yönlendirmesinde VE error parametresi gerçekten
 * anahtar=değer çifti olarak bulunuyorsa kapatılır. Token yakalama yoluna
 * dokunulmadı; eşleşmezse diyaloğu kullanıcıya açık bırakır.
 */
private fun isErrorRedirect(rawText: String): Boolean {
    if (!isBlankRedirect(rawText)) return false
    val match = VK_ERROR_PARAM.find(rawText) ?: return false
    return match.groupValues[1].isNotBlank()
}
