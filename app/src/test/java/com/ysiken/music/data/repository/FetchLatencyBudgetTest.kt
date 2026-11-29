package com.ysiken.music.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Zaman aşımı sözleşmesi: TimeoutCancellationException (CancellationException'ın
 * alt sınıfı) çağıran feed işini sessizce iptal ETMEMELİ, fallback dönmeli;
 * gerçek iptaller ise yutulmadan dışarı taşınmalı.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FetchLatencyBudgetTest {

    @Test
    fun `returns block result when the block finishes within budget`() = runTest {
        val result = fetchWithLatencyBudget(4_000L, fallback = emptyList<String>()) {
            delay(10L)
            listOf("ok")
        }
        assertEquals(listOf("ok"), result)
    }

    @Test
    fun `returns fallback when the block exceeds the budget instead of cancelling the caller`() = runTest {
        val result = fetchWithLatencyBudget(4_000L, fallback = listOf("fallback")) {
            delay(10_000L)
            listOf("late")
        }
        assertEquals(listOf("fallback"), result)
    }

    @Test
    fun `returns fallback when the block throws an ordinary exception`() = runTest {
        val result = fetchWithLatencyBudget<Int>(4_000L, fallback = -1) {
            error("radyo ağ hatası")
        }
        assertEquals(-1, result)
    }

    @Test
    fun `external cancellation is rethrown and never converted to fallback`() = runTest {
        var rethrownCancellation = false
        val job = launch {
            try {
                fetchWithLatencyBudget(4_000L, fallback = "fallback") {
                    awaitCancellation()
                }
            } catch (c: CancellationException) {
                rethrownCancellation = true
                throw c
            }
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(rethrownCancellation)
    }
}
