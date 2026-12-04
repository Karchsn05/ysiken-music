package com.ysiken.music.data.auth

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Oturum açıksa InnerTube isteklerine web çerezi ve `SAPISIDHASH` ekler.
 *
 * - `Cookie`: music.youtube.com'un oturum çerezleri.
 * - `Authorization`: `SAPISIDHASH <timestamp>_<sha1>`.
 * - `X-Goog-AuthUser`: varsayılan hesap/kanal (0).
 * - `X-Origin`: hash'in üretildiği origin ile aynı olmalı.
 *
 * Oturum yoksa istek hiç değiştirilmeden geçer; anonim InnerTube çalışmaya
 * devam eder. 401 alınırsa oturum geçersiz sayılır.
 */
class YouTubeCookieInterceptor(
    private val sessionProvider: YouTubeSessionProvider,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Y2: çerez yalnız Google/YouTube host'larına eklenir.
        if (!com.ysiken.music.core.network.NetworkHostPolicy.isSessionHost(request.url.host)) {
            return chain.proceed(request)
        }
        if (request.header("Cookie") != null || request.header("Authorization") != null) {
            return chain.proceed(request)
        }

        val session = sessionProvider.currentSession()
        if (session == null) {
            Log.d(TAG, "oturum yok: ${request.url.encodedPath}")
            return chain.proceed(request)
        }
        val requestedOrigin = request.header("X-Origin") ?: YouTubeCookie.ORIGIN
        // Origin, hash'in üretildiği adrestir; allowlist dışındaysa varsayılana dön.
        val origin = requestedOrigin.takeIf {
            com.ysiken.music.core.network.NetworkHostPolicy.isAllowedGoogleUrl(it)
        } ?: YouTubeCookie.ORIGIN
        val authorization = YouTubeCookie.authorization(session.cookie, origin = origin)
        if (authorization == null) {
            Log.w(TAG, "SAPISID yok: ${request.url.encodedPath}")
            return chain.proceed(request)
        }
        Log.d(
            TAG,
            "oturum ekleniyor: ${request.url.encodedPath} cookieLen=${session.cookie.length} " +
                "visitorLen=${session.visitorData?.length ?: 0} origin=$origin",
        )

        val builder = request.newBuilder()
            .header("Cookie", session.cookie)
            .header("Authorization", authorization)
            .header("X-Goog-AuthUser", "0")
            .header("X-Origin", origin)
        session.visitorData
            ?.takeIf { it.isNotBlank() }
            ?.let { builder.header("X-Goog-Visitor-Id", it) }

        val response = chain.proceed(builder.build())
        if (response.code == 401) {
            sessionProvider.onAuthRejected()
        }
        return response
    }

    private companion object {
        const val TAG = "YouTubeCookieInterceptor"
    }
}
