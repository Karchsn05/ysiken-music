package com.ysiken.music.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * D4 kontratı: BoundedTtlCache TTL/LRU/sınır davranışı, BoundedAgeSet en
 * yeniyi tutma + duplicate tazeleme davranışı ve shouldApplyShelfRefresh
 * üretim eşitliği kararı.
 */
class HomeRecommendationCacheTest {

    @Test
    fun `ttl expiry drops entry`() {
        var clock = 1_000L
        val cache = BoundedTtlCache<String, String>(maxSize = 4, ttlMs = 500L, now = { clock })
        cache.put("a", "A")

        clock += 499L
        assertEquals("A", cache.get("a"))

        clock += 2L // yaş 501ms > ttl 500ms
        assertNull(cache.get("a"))
    }

    @Test
    fun `lru eviction removes least recently used`() {
        var clock = 0L
        val cache = BoundedTtlCache<String, String>(maxSize = 2, ttlMs = 60_000L) { clock }
        cache.put("a", "A")
        cache.put("b", "B")

        // a'yı oku: MRU olur, b en yaşlı kalır.
        assertEquals("A", cache.get("a"))

        cache.put("c", "C") // b tahliye olmalı

        assertEquals("A", cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals("C", cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun `concurrent puts never exceed max size`() {
        val cache = BoundedTtlCache<Int, String>(maxSize = 16, ttlMs = 60_000L)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { threadIndex ->
                pool.submit {
                    repeat(500) { i -> cache.put(threadIndex * 10_000 + i, "v$i") }
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("size <= max olmalı, gelen: ${cache.size()}", cache.size() <= 16)
    }

    @Test
    fun `bounded age set keeps newest and refreshes duplicate`() {
        val set = BoundedAgeSet(maxSize = 3)
        assertTrue(set.add("a"))
        assertTrue(set.add("b"))
        assertTrue(set.add("c"))

        // Duplicate: false döner ve "a" en yeni konuma taşınır.
        assertFalse(set.add("a"))

        // En yaşlı artık "b" olduğu için tahliye edilir.
        assertTrue(set.add("d"))

        assertEquals(listOf("c", "a", "d"), set.toList())
        assertEquals(setOf("c", "a", "d"), set.toSet())
        assertFalse("b" in set)
        assertEquals(3, set.size)
    }

    @Test
    fun `bounded age set concurrent adds never exceed max size`() {
        val set = BoundedAgeSet(maxSize = 32)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { threadIndex ->
                pool.submit {
                    repeat(500) { i -> set.add("t$threadIndex-$i") }
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("size <= max olmalı, gelen: ${set.size}", set.size <= 32)
    }

    @Test
    fun `shouldApplyShelfRefresh requires equal generations`() {
        assertTrue(shouldApplyShelfRefresh(expectedGeneration = 5L, currentGeneration = 5L))
        assertFalse(shouldApplyShelfRefresh(expectedGeneration = 5L, currentGeneration = 6L))
    }

    @Test
    fun `cache entry caps are sixty four`() {
        assertEquals(64, HomeRecommendationRepository.RADIO_CACHE_MAX_ENTRIES)
        assertEquals(64, HomeRecommendationRepository.ARTIST_TRACKS_CACHE_MAX_ENTRIES)
    }
}
