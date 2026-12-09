package com.ysiken.music.core.network.potoken

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BoundedPoTokenCacheTest {

    @Test
    fun `ttl expiry drops entry and returns null`() {
        var clock = 1_000L
        val cache = BoundedPoTokenCache(maxEntries = 4, ttlMs = 5_000L, now = { clock })

        cache.put("a", "token-a")
        assertEquals("token-a", cache.get("a"))
        assertEquals(1, cache.size())

        clock += 4_999L // TTL dolmadı
        assertEquals("token-a", cache.get("a"))

        clock += 1L // tam TTL doldu (1_000 + 5_000)
        assertNull(cache.get("a"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `missing key returns null`() {
        val cache = BoundedPoTokenCache(now = { 0L })
        assertNull(cache.get("yok"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `lru eviction removes least recently used entry`() {
        val cache = BoundedPoTokenCache(maxEntries = 2, ttlMs = 60_000L, now = { 0L })

        cache.put("a", "token-a")
        cache.put("b", "token-b")
        // a'ya eriş: b en eski hâline gelir.
        assertEquals("token-a", cache.get("a"))

        cache.put("c", "token-c")

        assertNull(cache.get("b"))
        assertEquals("token-a", cache.get("a"))
        assertEquals("token-c", cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun `concurrent puts never exceed max entries`() {
        val maxEntries = 64
        val cache = BoundedPoTokenCache(maxEntries = maxEntries, ttlMs = 60_000L, now = { 0L })
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { threadIndex ->
                pool.submit {
                    repeat(250) { index ->
                        cache.put("key-$threadIndex-$index", "token-$threadIndex-$index")
                        cache.get("key-$threadIndex-$index")
                    }
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertTrue("size=${cache.size()} max=$maxEntries", cache.size() <= maxEntries)
    }
}
