package com.ysiken.music.core.network

import com.ysiken.music.data.settings.ConnectivityMode
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConnectivityPolicyTest {

    @Test
    fun `computeEffectiveNetworkState returns OFFLINE_FORCED when mode is ALWAYS_OFFLINE even if online`() {
        val state = computeEffectiveNetworkState(
            isOnline = true,
            isMetered = false,
            mode = ConnectivityMode.ALWAYS_OFFLINE,
            legacyOfflineMode = false,
        )
        assertEquals(EffectiveNetworkState.OFFLINE_FORCED, state)
    }

    @Test
    fun `computeEffectiveNetworkState returns OFFLINE_FORCED when legacyOfflineMode is true`() {
        val state = computeEffectiveNetworkState(
            isOnline = true,
            isMetered = false,
            mode = ConnectivityMode.AUTO,
            legacyOfflineMode = true,
        )
        assertEquals(EffectiveNetworkState.OFFLINE_FORCED, state)
    }

    @Test
    fun `computeEffectiveNetworkState returns OFFLINE_AUTO when network is offline`() {
        val state = computeEffectiveNetworkState(
            isOnline = false,
            isMetered = false,
            mode = ConnectivityMode.AUTO,
            legacyOfflineMode = false,
        )
        assertEquals(EffectiveNetworkState.OFFLINE_AUTO, state)
    }

    @Test
    fun `computeEffectiveNetworkState returns METERED_DATA_SAVER on metered network in DATA_SAVER mode`() {
        val state = computeEffectiveNetworkState(
            isOnline = true,
            isMetered = true,
            mode = ConnectivityMode.DATA_SAVER,
            legacyOfflineMode = false,
        )
        assertEquals(EffectiveNetworkState.METERED_DATA_SAVER, state)
    }

    @Test
    fun `computeEffectiveNetworkState returns ONLINE on unmetered Wi-Fi in DATA_SAVER mode`() {
        val state = computeEffectiveNetworkState(
            isOnline = true,
            isMetered = false,
            mode = ConnectivityMode.DATA_SAVER,
            legacyOfflineMode = false,
        )
        assertEquals(EffectiveNetworkState.ONLINE, state)
    }

    @Test
    fun `computeEffectiveNetworkState returns ONLINE on metered network in AUTO mode`() {
        val state = computeEffectiveNetworkState(
            isOnline = true,
            isMetered = true,
            mode = ConnectivityMode.AUTO,
            legacyOfflineMode = false,
        )
        assertEquals(EffectiveNetworkState.ONLINE, state)
    }

    @Test
    fun `computeAllowBackgroundDownload respects wifiOnlyDownloads and connectivity mode`() {
        assertTrue(
            computeAllowBackgroundDownload(
                isOnline = true,
                isMetered = false,
                mode = ConnectivityMode.AUTO,
                wifiOnlyDownloads = true,
            )
        )
        assertFalse(
            computeAllowBackgroundDownload(
                isOnline = true,
                isMetered = true,
                mode = ConnectivityMode.AUTO,
                wifiOnlyDownloads = true,
            )
        )
        assertTrue(
            computeAllowBackgroundDownload(
                isOnline = true,
                isMetered = true,
                mode = ConnectivityMode.AUTO,
                wifiOnlyDownloads = false,
            )
        )
        assertTrue(
            computeAllowBackgroundDownload(
                isOnline = true,
                isMetered = false,
                mode = ConnectivityMode.DATA_SAVER,
                wifiOnlyDownloads = false,
            )
        )
        assertFalse(
            computeAllowBackgroundDownload(
                isOnline = true,
                isMetered = true,
                mode = ConnectivityMode.DATA_SAVER,
                wifiOnlyDownloads = false,
            )
        )
        assertFalse(
            computeAllowBackgroundDownload(
                isOnline = false,
                isMetered = false,
                mode = ConnectivityMode.AUTO,
                wifiOnlyDownloads = false,
            )
        )
    }

    @Test(expected = OfflineException::class)
    fun `OfflineGateInterceptor throws OfflineException immediately when offline`() {
        val interceptor = OfflineGateInterceptor { true }
        interceptor.intercept(FakeChain())
    }

    @Test
    fun `OfflineGateInterceptor proceeds when online`() {
        var proceeded = false
        val interceptor = OfflineGateInterceptor { false }
        val response = interceptor.intercept(FakeChain { proceeded = true })
        assertTrue(proceeded)
        assertEquals(200, response.code)
    }

    private class FakeChain(
        private val onProceed: () -> Unit = {},
    ) : Interceptor.Chain {
        private val req = Request.Builder().url("https://music.youtube.com/").build()

        override fun request(): Request = req

        override fun proceed(request: Request): Response {
            onProceed()
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{}".toResponseBody())
                .build()
        }

        override fun connection(): Connection? = null
        override fun call() = throw UnsupportedOperationException()
        override fun connectTimeoutMillis(): Int = 1000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 1000
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 1000
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }
}
