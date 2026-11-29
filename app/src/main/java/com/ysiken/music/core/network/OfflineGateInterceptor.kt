package com.ysiken.music.core.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

class OfflineException(
    message: String = "Çevrimdışı mod aktif: Ağ erişimi kapatıldı",
) : IOException(message)

class OfflineGateInterceptor(
    private val isOffline: () -> Boolean,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (isOffline()) {
            throw OfflineException()
        }
        return chain.proceed(chain.request())
    }
}
