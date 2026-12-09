package com.ysiken.music.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * `ClientHealthTracker` kontratı: puan yükselmesi/düşüşü, üstel ve tavanlı
 * soğuma, sınırlı haritada en eski `lastSeen` tahliyesi, `ordered`
 * sıralaması (soğuyanlar sonda, skor DESC, eşitlikte kararlı), tek anlık
 * saat kullanımı ve eşzamanlı erişim güvenliği.
 */
class ClientHealthTrackerTest {

    @Test
    fun `score starts at 50 rises on success and caps at 100`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        assertEquals(50, tracker.scoreOf(client))
        assertEquals(50, tracker.scoreOf("A"))

        tracker.recordSuccess(client)
        assertEquals(60, tracker.scoreOf(client))
        assertEquals(1, tracker.successStreakOf(client))
        assertEquals(0, tracker.consecutiveFailuresOf(client))

        repeat(10) {
            tracker.recordSuccess(client)
        }
        assertEquals(100, tracker.scoreOf(client))
        assertEquals(11, tracker.successStreakOf(client))
    }

    @Test
    fun `score drops on failure and floors at 0`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(25, tracker.scoreOf(client))
        assertEquals(1, tracker.consecutiveFailuresOf(client))
        assertEquals(0, tracker.successStreakOf(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(0, tracker.scoreOf(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(0, tracker.scoreOf(client))
        assertEquals(3, tracker.consecutiveFailuresOf(client))
    }

    @Test
    fun `red cooldown doubles each failure and caps at ten minutes`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(120_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(240_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(480_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(600_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(600_000L, tracker.remainingMs(client))
    }

    @Test
    fun `transport cooldown doubles each failure and caps at thirty minutes`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        tracker.recordFailure(client, ClientFailureKind.TRANSPORT)
        assertEquals(600_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.TRANSPORT)
        assertEquals(1_200_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.TRANSPORT)
        assertEquals(1_800_000L, tracker.remainingMs(client))

        tracker.recordFailure(client, ClientFailureKind.TRANSPORT)
        assertEquals(1_800_000L, tracker.remainingMs(client))
    }

    @Test
    fun `success clears cooldown resets consecutive failures and next failure restarts at base`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        tracker.recordFailure(client, ClientFailureKind.RED)
        tracker.recordFailure(client, ClientFailureKind.RED)
        assertTrue(tracker.isCooling(client))
        assertEquals(240_000L, tracker.remainingMs(client))

        tracker.recordSuccess(client)
        assertFalse(tracker.isCooling(client))
        assertEquals(0L, tracker.remainingMs(client))
        assertEquals(0, tracker.consecutiveFailuresOf(client))
        // 50 - 25 - 25 + 10 = 10
        assertEquals(10, tracker.scoreOf(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(120_000L, tracker.remainingMs(client))
        assertEquals(1, tracker.consecutiveFailuresOf(client))
        // 10 - 25 tabana takıldı (0)
        assertEquals(0, tracker.scoreOf(client))
    }

    @Test
    fun `cooldown expires exactly at its deadline`() {
        var clock = 10_000L
        val tracker = ClientHealthTracker(now = { clock })
        val client = client("A")

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertTrue(tracker.isCooling(client))

        clock += 119_999L
        assertTrue(tracker.isCooling(client))
        assertEquals(1L, tracker.remainingMs(client))

        clock += 1L
        assertFalse(tracker.isCooling(client))
        assertEquals(0L, tracker.remainingMs(client))
    }

    @Test
    fun `tracked map evicts oldest last seen beyond the bound`() {
        var clock = 0L
        val tracker = ClientHealthTracker(now = { clock })

        for (index in 1..ClientHealthTracker.MAX_TRACKED_CLIENTS) {
            clock += 1
            tracker.recordSuccess(client("C$index"))
        }
        assertEquals(ClientHealthTracker.MAX_TRACKED_CLIENTS, tracker.snapshot().size)
        assertEquals(60, tracker.snapshot()["C1"])

        // C1'e dokun: lastSeen en yeni olur, tahliye sırası C2'ye geçer.
        clock += 1
        tracker.recordSuccess(client("C1"))
        assertEquals(70, tracker.snapshot()["C1"])

        clock += 1
        tracker.recordSuccess(client("C${ClientHealthTracker.MAX_TRACKED_CLIENTS + 1}"))

        val snapshot = tracker.snapshot()
        assertEquals(ClientHealthTracker.MAX_TRACKED_CLIENTS, snapshot.size)
        assertTrue(snapshot.containsKey("C1"))
        assertFalse(snapshot.containsKey("C2"))
        assertTrue(snapshot.containsKey("C${ClientHealthTracker.MAX_TRACKED_CLIENTS + 1}"))
        // Tahliye edilen istemci başlangıç puanına döner.
        assertEquals(50, tracker.scoreOf("C2"))
    }

    @Test
    fun `ordered puts cooling last sorted by score descending with stable ties`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val a = client("A")
        val b = client("B")
        val c = client("C")
        val d = client("D")
        val e = client("E")
        val clients = listOf(a, b, c, d, e)

        // Soğumayanlar: B 70, D 60, A 50. Soğuyanlar: C 25, E 35.
        tracker.recordSuccess(b)
        tracker.recordSuccess(b)
        tracker.recordSuccess(d)
        tracker.recordFailure(c, ClientFailureKind.RED)
        tracker.recordSuccess(e)
        tracker.recordFailure(e, ClientFailureKind.RED)

        // Soğuyanlar sonda kendi göreli sıralarıyla (C, E); skorları bunu bozmaz.
        assertEquals(listOf(b, d, a, c, e), tracker.ordered(clients))
    }

    @Test
    fun `ordered is stable when scores tie`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val p = client("P")
        val q = client("Q")
        val r = client("R")

        tracker.recordSuccess(p)
        tracker.recordSuccess(q)
        // P ve Q eşit puan (60): girdi sıralamasındaki göreli sıra korunur.
        // R puansız (50) olduğu için geriye düşer.
        assertEquals(listOf(q, p, r), tracker.ordered(listOf(r, q, p)))
        assertEquals(listOf(p, q), tracker.ordered(listOf(p, q)))
    }

    @Test
    fun `ordered uses a single clock snapshot`() {
        var current = 10_000L
        var nowCalls = 0
        val tracker = ClientHealthTracker(
            now = {
                nowCalls++
                val value = current
                current += 50_000L
                value
            }
        )
        val a = client("A")
        val b = client("B")
        val c = client("C")

        // İlk now() çağrısı 10_000 verir; B'nin soğuması 130_000'de biter.
        tracker.recordFailure(b, ClientFailureKind.RED)

        // Sıralama anında saat tam sınırın 1 ms öncesinde olsun; her
        // çağrıda 50 sn ilerleyen saatle bile tek anlık değer kullanılmalıdır.
        current = 129_999L
        nowCalls = 0

        val ordered = tracker.ordered(listOf(a, b, c))

        assertEquals(1, nowCalls)
        assertEquals(listOf(a, c, b), ordered)
    }

    @Test
    fun `concurrent mixed records keep snapshot within bound and scores in range`() {
        val tracker = ClientHealthTracker()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map { threadIndex ->
                pool.submit {
                    repeat(200) { iteration ->
                        val name = "S${(threadIndex * 200 + iteration) % 40}"
                        if ((threadIndex + iteration) % 2 == 0) {
                            tracker.recordSuccess(name)
                        } else if (iteration % 3 == 0) {
                            tracker.recordFailure(
                                name,
                                ClientFailureKind.TRANSPORT,
                            )
                        } else {
                            tracker.recordFailure(name, ClientFailureKind.RED)
                        }
                        tracker.scoreOf(name)
                        tracker.isCooling(name)
                        tracker.remainingMs(name)
                    }
                }
            }
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        val snapshot = tracker.snapshot()
        assertTrue(snapshot.size <= ClientHealthTracker.MAX_TRACKED_CLIENTS)
        assertTrue(snapshot.values.all { it in 0..100 })
    }

    @Test
    fun `snapshot is a copy detached from later records`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("A")

        tracker.recordSuccess(client)
        val before = tracker.snapshot()
        tracker.recordFailure(client, ClientFailureKind.RED)

        assertEquals(mapOf("A" to 60), before)
        assertEquals(mapOf("A" to 35), tracker.snapshot())
    }

    @Test
    fun `string and context APIs share the same state`() {
        val tracker = ClientHealthTracker(now = { 0L })
        val client = client("VISIONOS")

        tracker.recordSuccess("VISIONOS")
        assertEquals(60, tracker.scoreOf(client))

        tracker.recordFailure(client, ClientFailureKind.RED)
        assertEquals(35, tracker.scoreOf("VISIONOS"))
        assertTrue(tracker.isCooling("VISIONOS"))
        assertEquals(120_000L, tracker.remainingMs(client))
    }

    private fun client(name: String) = ClientContext(
        clientName = name,
        clientVersion = "1",
        clientIndex = "1",
        userAgent = "test",
        baseUrl = "https://example.invalid/",
    )
}
