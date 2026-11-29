package com.ysiken.music.ui.hifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PF-VK-READY sözleşmesi: VK token'ı cold start'ta IO'da hazırlanır.
 * [withVkToken] hazırlığı bekler; istek yalnız token hazırken ve TAM BİR KEZ
 * atılır; token yok/boşsa istek HİÇ atılmaz.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HiFiVkTokenGateTest {

    @Test
    fun `ready false iken bekler hazir olunca istegi tek kez dogru token ile yapar`() = runTest {
        val vkReady = CompletableDeferred<String?>()
        var awaitCalls = 0
        var requestCalls = 0
        val requestedTokens = mutableListOf<String>()
        var outcome: VkTokenOutcome<String>? = null

        val job = launch {
            outcome = withVkToken(awaitToken = { awaitCalls++; vkReady.await() }) { token ->
                requestCalls++
                requestedTokens += token
                "result:$token"
            }
        }

        // Hazırlık sürerken (vkReady == false) istek atılmamış olmalı.
        runCurrent()
        assertEquals(1, awaitCalls)
        assertEquals(0, requestCalls)

        // vkReady false -> true: token yüklenir, istek tam bir kez atılır.
        vkReady.complete("remixsid=token-1")
        advanceUntilIdle()
        job.join()

        assertEquals(1, requestCalls)
        assertEquals(listOf("remixsid=token-1"), requestedTokens)
        assertEquals(VkTokenOutcome.Success("result:remixsid=token-1"), outcome)
    }

    @Test
    fun `token yoksa istek atilmaz`() = runTest {
        var requestCalls = 0

        val outcome = withVkToken(awaitToken = { null }) {
            requestCalls++
            "result"
        }

        assertEquals(VkTokenOutcome.TokenMissing, outcome)
        assertEquals(0, requestCalls)
    }

    @Test
    fun `bos token ile istek atilmaz`() = runTest {
        var requestCalls = 0

        val outcome = withVkToken(awaitToken = { "   " }) {
            requestCalls++
            "result"
        }

        assertTrue(outcome is VkTokenOutcome.TokenMissing)
        assertEquals(0, requestCalls)
    }

    @Test
    fun `token hazirsa istek bir kez dogru token ile yapilir`() = runTest {
        var requestCalls = 0

        val outcome = withVkToken(awaitToken = { "remixsid=ready" }) { token ->
            requestCalls++
            token
        }

        assertEquals(1, requestCalls)
        assertEquals(VkTokenOutcome.Success("remixsid=ready"), outcome)
    }

    @Test
    fun `bekleme iptal edilirse istek atilmaz`() = runTest {
        val neverReady = CompletableDeferred<String?>()
        var requestCalls = 0

        val job = launch {
            withVkToken(awaitToken = { neverReady.await() }) {
                requestCalls++
            }
        }
        runCurrent()
        job.cancel()
        advanceUntilIdle()

        assertEquals(0, requestCalls)
    }
}
