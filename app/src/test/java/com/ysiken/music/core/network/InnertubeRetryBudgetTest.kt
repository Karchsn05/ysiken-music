package com.ysiken.music.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * D5 kontratı: RetryBudget toplamı aşmaz; ClientCooldown soğuyanları sona
 * atar, süre dolunca orijinal sırayı geri verir, success temizler;
 * post(maxAttempts = 1) tek istek yapar (visitor refresh yok).
 */
class InnertubeRetryBudgetTest {

    @Test
    fun `retry budget never exceeds total under concurrency`() {
        val budget = RetryBudget(total = 100)
        val successes = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) {
                pool.submit {
                    repeat(250) {
                        if (budget.tryAcquire()) successes.incrementAndGet()
                    }
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(100, successes.get())
        assertTrue(budget.exhausted)
        assertFalse(budget.tryAcquire())
    }

    @Test
    fun `cooldown moves client to end and restores original order after expiry`() {
        var clock = 10_000L
        val cooldown = ClientCooldown(now = { clock })
        val a = client("A")
        val b = client("B")
        val c = client("C")
        val clients = listOf(a, b, c)

        assertEquals(clients, cooldown.ordered(clients))

        cooldown.markFailure(b, 120_000L)
        assertTrue(cooldown.isCooling(b))
        assertFalse(cooldown.isCooling(a))
        assertEquals(120_000L, cooldown.remainingMs(b))
        assertEquals(listOf(a, c, b), cooldown.ordered(clients))

        clock += 120_000L // tam süre doldu
        assertFalse(cooldown.isCooling(b))
        assertEquals(0L, cooldown.remainingMs(b))
        assertEquals(clients, cooldown.ordered(clients))
    }

    @Test
    fun `multiple cooling keep relative order and success clears cooldown`() {
        var clock = 0L
        val cooldown = ClientCooldown { clock }
        val a = client("A")
        val b = client("B")
        val c = client("C")
        val clients = listOf(c, a, b)

        cooldown.markFailure(c, 5_000L)
        cooldown.markFailure(a, 1_000L)
        // İkisi de soğuyor: göreli sıra (c önce, a sonra) korunarak sona giderler.
        assertEquals(listOf(b, c, a), cooldown.ordered(clients))

        cooldown.markSuccess(c)
        assertFalse(cooldown.isCooling(c))
        // c temizlendi, a hâlâ soğuk: sıralama [c, b, a] olmalı.
        assertEquals(listOf(c, b, a), cooldown.ordered(clients))

        clock += 1_000L
        assertEquals(clients, cooldown.ordered(clients))
    }

    @Test
    fun `single attempt budget makes one request and no visitor refresh`() = runBlocking {
        MockWebServer().use { server ->
            // Retry-After, OkHttp 4.12'nin 408'i kendi içinde yeniden denemesini engeller;
            // böylece test bizim katmanımızın tek deneme yaptığını ve visitor refresh yapmadığını ölçer.
            server.enqueue(
                MockResponse()
                    .setResponseCode(408)
                    .setHeader("Retry-After", "1"),
            )

            try {
                InnertubeClient(null).post(
                    endpoint = "search",
                    client = testClient(server),
                    body = buildJsonObject {},
                    maxAttempts = 1,
                )
                fail("HTTP 408, maxAttempts=1 ile tek denemede IOException vermeliydi")
            } catch (_: IOException) {
                assertEquals(1, server.requestCount)
                assertEquals("/youtubei/v1/search?prettyPrint=false", server.takeRequest().path)
            }
        }
    }

    private fun client(name: String) = ClientContext(
        clientName = name,
        clientVersion = "1",
        clientIndex = "1",
        userAgent = "test",
        baseUrl = "https://example.invalid/",
    )

    private fun testClient(server: MockWebServer) = ClientContext(
        clientName = "TEST",
        clientVersion = "1",
        clientIndex = "1",
        userAgent = "test",
        baseUrl = server.url("/youtubei/v1/").toString(),
    )
}
