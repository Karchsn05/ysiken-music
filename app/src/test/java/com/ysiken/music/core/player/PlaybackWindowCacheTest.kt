package com.ysiken.music.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * P2 (perf-audit) — [PlaybackWindowCache] ve [computeQueueSignature] saf
 * kontratı. Amaç: `PlaybackService.persistSnapshot` her 10 sn'de ve her şarkı
 * geçişinde tüm kuyruğu `getMediaItemAt` ile yeniden okumasın; imza davranışı
 * (kuyruk kimlikleri + kaynak atamaları) birebir korunsun.
 *
 * Önbellek `PlaybackWindowCache<String>` ile test edilir; üretimde tip
 * parametresi `MediaItem`'dır. Böylece test Android framework'e bağlı değildir.
 */
class PlaybackWindowCacheTest {

    // --- PlaybackWindowCache ---

    @Test
    fun `ayni timeline kimliginde pencere yeniden okunmaz`() {
        val cache = PlaybackWindowCache<String>()
        val timeline = Any()
        val backing = listOf("a", "b", "c")
        var reads = 0

        val first = cache.snapshotFor(
            timelineIdentity = timeline,
            itemCount = 3,
            from = 0,
            to = 3,
            idOf = { it },
            readItem = { index ->
                reads++
                backing[index]
            },
        )
        val second = cache.snapshotFor(
            timelineIdentity = timeline,
            itemCount = 3,
            from = 0,
            to = 3,
            idOf = { it },
            readItem = { index -> error("önbellek isabeti bekleniyordu, index=$index") },
        )

        assertEquals(3, reads)
        assertSame(first, second)
        assertEquals(listOf("a", "b", "c"), first.mediaIds)
        assertEquals(3, first.items.size)
    }

    @Test
    fun `timeline kimligi degisince pencere yeniden okunur`() {
        val cache = PlaybackWindowCache<String>()
        val backing = listOf("a", "b")
        var reads = 0

        cache.snapshotFor(Any(), 2, 0, 2, idOf = { it }) { index -> reads++; backing[index] }
        val refreshed = cache.snapshotFor(Any(), 2, 0, 2, idOf = { it }) { index ->
            reads++
            backing[index]
        }

        assertEquals(4, reads)
        assertEquals(listOf("a", "b"), refreshed.mediaIds)
    }

    @Test
    fun `pencere sinirlari veya toplam sayi degisince yeniden okunur`() {
        val cache = PlaybackWindowCache<String>()
        val timeline = Any()
        val backing = listOf("a", "b", "c", "d")
        var reads = 0

        cache.snapshotFor(timeline, 4, 0, 4, idOf = { it }) { index -> reads++; backing[index] }
        assertEquals(4, reads)

        val subset = cache.snapshotFor(timeline, 4, 1, 3, idOf = { it }) { index ->
            reads++
            backing[index]
        }
        assertEquals(6, reads)
        assertEquals(listOf("b", "c"), subset.mediaIds)

        cache.snapshotFor(timeline, 3, 1, 3, idOf = { it }) { index -> reads++; backing[index] }
        assertEquals(8, reads)
    }

    @Test
    fun `pencere alt kumesi dogru sirada kimlik dondurur`() {
        val cache = PlaybackWindowCache<String>()
        val backing = (0 until 10).map { "v$it" }

        val snapshot = cache.snapshotFor(
            timelineIdentity = Any(),
            itemCount = 10,
            from = 4,
            to = 7,
            idOf = { it },
            readItem = { backing[it] },
        )

        assertEquals(listOf("v4", "v5", "v6"), snapshot.mediaIds)
        assertEquals(backing.subList(4, 7), snapshot.items)
    }

    // --- computeQueueSignature ---

    @Test
    fun `imza eski formulun birebir aynisidir`() {
        val ids = listOf("a", "b", "a")
        val radioIds = setOf("b")
        val actual = computeQueueSignature(
            mediaIds = ids,
            itemCount = 3,
            from = 0,
            currentVideoId = "a",
            currentSource = "user",
            radioIds = radioIds,
        )

        // Eski PlaybackService.computeQueueSignature formülü (referans).
        var expected = 1125899906842597L
        expected = 31 * expected + 3
        expected = 31 * expected + 0
        for (id in ids) {
            expected = 31 * expected + id.hashCode()
            expected = 31 * expected + playbackSourceFor(id, "a", "user", radioIds).hashCode()
        }

        assertEquals(expected, actual)
    }

    @Test
    fun `imza ayni icerik icin kararlidir`() {
        val first = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "user", emptySet())
        val second = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "user", emptySet())
        assertEquals(first, second)
    }

    @Test
    fun `imza video id degisiminde farklilasir`() {
        val before = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "user", emptySet())
        val after = computeQueueSignature(listOf("a", "c"), 2, 0, "a", "user", emptySet())
        assertNotEquals(before, after)
    }

    @Test
    fun `imza calan parcanin kaynagi degisince farklilasir`() {
        // currentSource "radio" iken çalan parça değişince iki girdinin kaynağı yer değiştirir.
        val before = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "radio", emptySet())
        val after = computeQueueSignature(listOf("a", "b"), 2, 0, "b", "radio", emptySet())
        assertNotEquals(before, after)
    }

    @Test
    fun `imza radio uyeligi degisince farklilasir`() {
        val before = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "user", emptySet())
        val after = computeQueueSignature(listOf("a", "b"), 2, 0, "a", "user", setOf("b"))
        assertNotEquals(before, after)
    }

    @Test
    fun `imza toplam sayi ve pencere baslangicini kapsar`() {
        val ids = listOf("a", "b")
        val base = computeQueueSignature(ids, 2, 0, "a", "user", emptySet())
        val otherTotal = computeQueueSignature(ids, 3, 0, "a", "user", emptySet())
        val otherFrom = computeQueueSignature(ids, 2, 1, "a", "user", emptySet())

        assertNotEquals(base, otherTotal)
        assertNotEquals(base, otherFrom)
    }

    @Test
    fun `tekrarlanan video id siralama degisince imza degisir`() {
        val before = computeQueueSignature(listOf("a", "b"), 2, 0, null, "user", emptySet())
        val after = computeQueueSignature(listOf("b", "a"), 2, 0, null, "user", emptySet())
        assertNotEquals(before, after)
    }
}
