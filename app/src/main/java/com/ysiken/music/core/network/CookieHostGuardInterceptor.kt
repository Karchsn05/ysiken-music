package com.ysiken.music.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Y2 — son savunma katmanı.
 *
 * Uygulama interceptor'ı çerezi ekledikten sonra OkHttp yönlendirmeleri kendi
 * içinde izler. Bu ağ interceptor'ı her ağ isteğinde (yönlendirme sıçramaları
 * dahil) çalışır ve hedef host izinli değilse oturum başlıklarını SÖKER.
 */
class CookieHostGuardInterceptor(
    private val allowedHost: (String) -> Boolean = NetworkHostPolicy::isSessionHost,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.isHttps && allowedHost(request.url.host)) {
            return chain.proceed(request)
        }

        val hasSensitive = request.header("Cookie") != null ||
            request.header("Authorization") != null ||
            request.header("X-Goog-AuthUser") != null ||
            request.header("X-Origin") != null ||
            request.header("X-Goog-Visitor-Id") != null
        if (!hasSensitive) return chain.proceed(request)

        val sanitized = request.newBuilder()
            .removeHeader("Cookie")
            .removeHeader("Authorization")
            .removeHeader("X-Goog-AuthUser")
            .removeHeader("X-Origin")
            .removeHeader("X-Goog-Visitor-Id")
            .build()
        return chain.proceed(sanitized)
    }
}
