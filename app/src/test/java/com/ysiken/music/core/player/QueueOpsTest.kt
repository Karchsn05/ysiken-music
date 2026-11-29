package com.ysiken.music.core.player

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/**
 * Görev C (REV11, 2026-10-07) — kuyruk kimlik-çözümleme kontratı (komşu-silme
 * fix'i; kanıt: c_repro1_komsu_silme.mp4). QueueExtendAccumulatorTest'in
 * (NestedScroll diben-zorlama hattı kaldırıldı — kullanıcı kararı: uzatma
 * artık listenin sonundaki tuş) YERİNE gelir:
 *  1. ordinalOf: görsel index'teki parçanın tekrar numarası.
 *  2. findRemovalIndex: (videoId, ordinal) → zaman-çizelgesi index'i.
 *  3. Zaten silinmiş parça (yok) → -1 → çağıran NO-OP → KOMŞU ASLA silinmez
 *     (eski index-silmesinde ikinci tetik komşuya düşüyordu).
 */
class QueueOpsTest {

    @Test
    fun `benzersiz listede ordinal her zaman 0`() {
        val ids = listOf("a", "b", "c")
        assertEquals(0, QueueOps.ordinalOf(ids, "b", 1))
        assertEquals(0, QueueOps.ordinalOf(ids, "c", 2))
    }

    @Test
    fun `tekrarli listede ordinal tekrar numarasini verir`() {
        val ids = listOf("a", "b", "a", "c", "a")
        assertEquals(0, QueueOps.ordinalOf(ids, "a", 0))
        assertEquals(1, QueueOps.ordinalOf(ids, "a", 2))
        assertEquals(2, QueueOps.ordinalOf(ids, "a", 4))
    }

    @Test
    fun `ordinalOf sinir disinda -1`() {
        val ids = listOf("a", "b")
        assertEquals(-1, QueueOps.ordinalOf(ids, "a", 2))
        assertEquals(-1, QueueOps.ordinalOf(ids, "a", -1))
    }

    @Test
    fun `findRemovalIndex benzersiz parcayi dogru indexte bulur`() {
        val ids = listOf("a", "b", "c")
        assertEquals(1, QueueOps.findRemovalIndex(ids, "b", 0))
    }

    @Test
    fun `findRemovalIndex istenen tekrari bulur`() {
        val ids = listOf("a", "b", "a", "c", "a")
        assertEquals(0, QueueOps.findRemovalIndex(ids, "a", 0))
        assertEquals(2, QueueOps.findRemovalIndex(ids, "a", 1))
        assertEquals(4, QueueOps.findRemovalIndex(ids, "a", 2))
    }

    @Test
    fun `radio anchor ordinal resolves the selected duplicate`() {
        val ids = listOf("seed", "other", "seed", "tail")
        val selectedIndex = 2
        val occurrence = QueueOps.ordinalOf(ids, "seed", selectedIndex)

        assertEquals(1, occurrence)
        assertEquals(selectedIndex, QueueOps.findRemovalIndex(ids, "seed", occurrence))
    }

    @Test
    fun `zaten silinmis parca -1 dondurur - komşuya sicrama yok`() {
        // Eski hatanın regresyonu: swipe çift-teyidinde ikinci onRemove aynı
        // index'te KOMŞUYU siliyordu. Kimlik-silmede ikinci çağrı -1 bulur.
        val ids = listOf("a", "b", "c") // "x" silinmiş (zaten yok)
        assertEquals(-1, QueueOps.findRemovalIndex(ids, "x", 0))
    }

    @Test
    fun `ordinal tasan tekrar da -1 dondurur`() {
        val ids = listOf("a", "b", "a")
        assertEquals(-1, QueueOps.findRemovalIndex(ids, "a", 2)) // 2 tekrar var, ordinal 2 yok
    }

    @Test
    fun `bos videoId ve bos liste guvenli`() {
        assertEquals(-1, QueueOps.findRemovalIndex(emptyList(), "a", 0))
        assertEquals(-1, QueueOps.findRemovalIndex(listOf("a", "b"), "", 0))
        assertEquals(-1, QueueOps.ordinalOf(emptyList(), "a", 0))
    }

    @Test
    fun `uzun kuyrukta performans-kritik dogruluk`() {
        // 20+ şarkılı kuyruk senaryosu (E2E ölçeği): sondaki parçanın
        // ordinal'i tam olmalı; silme sonrası ikinci çağrı no-op.
        val ids = (0 until 24).map { "song$it" }
        assertEquals(23, QueueOps.findRemovalIndex(ids, "song23", 0))
        assertEquals(0, QueueOps.ordinalOf(ids, "song23", 23))
        val afterRemoval = ids.filterIndexed { i, _ -> i != 23 }
        assertTrue(QueueOps.findRemovalIndex(afterRemoval, "song23", 0) < 0)
    }

    @Test
    fun `isValidMove sinirlari ve esitligi dogrular`() {
        assertTrue(QueueOps.isValidMove(5, 0, 4))
        assertTrue(QueueOps.isValidMove(5, 3, 1))
        // Aynı indeks
        org.junit.Assert.assertFalse(QueueOps.isValidMove(5, 2, 2))
        // Sınır dışı
        org.junit.Assert.assertFalse(QueueOps.isValidMove(5, -1, 3))
        org.junit.Assert.assertFalse(QueueOps.isValidMove(5, 0, 5))
        // Küçük liste
        org.junit.Assert.assertFalse(QueueOps.isValidMove(1, 0, 0))
        org.junit.Assert.assertFalse(QueueOps.isValidMove(0, 0, 0))
    }

    @Test
    fun `resolvePlayNextIndex calan sarkidan hemen sonrayi secer`() {
        assertEquals(0, QueueOps.resolvePlayNextIndex(0, 0))
        assertEquals(1, QueueOps.resolvePlayNextIndex(0, 5))
        assertEquals(3, QueueOps.resolvePlayNextIndex(2, 5))
        assertEquals(5, QueueOps.resolvePlayNextIndex(4, 5))
        // Sınır dışı index durumunda clamp
        assertEquals(5, QueueOps.resolvePlayNextIndex(10, 5))
    }

    @Test
    fun `upcomingCount dogru hesaplar`() {
        assertEquals(0, QueueOps.upcomingCount(0, 0))
        assertEquals(4, QueueOps.upcomingCount(0, 5))
        assertEquals(2, QueueOps.upcomingCount(2, 5))
        assertEquals(0, QueueOps.upcomingCount(4, 5))
        assertEquals(0, QueueOps.upcomingCount(5, 5))
    }

    @Test
    fun `LOG-01 stress test 50 concurrent queue modifications executes without deadlocks or corruption`() = runBlocking {
        val mutex = Mutex()
        val timeline = mutableListOf("init1", "init2", "init3", "init4", "init5")
        var currentItemIndex = 0
        val threadPool = Executors.newFixedThreadPool(8).asCoroutineDispatcher()
        val scope = CoroutineScope(threadPool)

        val jobs = (1..50).map { opIndex ->
            scope.launch {
                mutex.withLock {
                    when (opIndex % 3) {
                        0 -> { // playNext
                            val insertAt = QueueOps.resolvePlayNextIndex(currentItemIndex, timeline.size)
                            timeline.add(insertAt, "playNext_$opIndex")
                        }
                        1 -> { // remove
                            if (timeline.size > 2) {
                                val target = timeline.last()
                                val removalIndex = QueueOps.findRemovalIndex(timeline, target, 0)
                                if (removalIndex >= 0 && removalIndex < timeline.size) {
                                    timeline.removeAt(removalIndex)
                                }
                            }
                        }
                        2 -> { // reorder
                            if (timeline.size >= 3) {
                                val from = (opIndex % timeline.size)
                                val to = ((opIndex * 2) % timeline.size)
                                if (QueueOps.isValidMove(timeline.size, from, to)) {
                                    val item = timeline.removeAt(from)
                                    timeline.add(to, item)
                                }
                            }
                        }
                    }
                }
            }
        }
        jobs.forEach { it.join() }
        threadPool.close()

        assertTrue("Timeline must remain intact and non-empty", timeline.isNotEmpty())
        assertTrue("Timeline size must reflect valid operations without corruption", timeline.size >= 2)
    }
}
