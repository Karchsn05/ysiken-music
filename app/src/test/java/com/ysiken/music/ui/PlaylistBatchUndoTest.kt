package com.ysiken.music.ui

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV10 Görev C (K3) — batchId'li undo yığını SAF çekirdek testleri.
 *
 * PlaylistCleanupRule.kt deseni: bu dosya Android/Hilt bağımlılığı TAŞIMAZ —
 * toplu-çıkarma undo sözleşmesi JVM'de birebir doğrulanır.
 *
 * Sözleşme (C raporu §5.2 + K3):
 *  1. Toplu çıkarma N girişi AYNI batchId ile iter; ↶ "son olayı geri al"
 *     üst girişin batchId'sine ait TÜM girişleri geri koyar (popBatchOfLastFor)
 *     — kapsül "n şarkı çıkarıldı" sayacıyla çelişki biter.
 *  2. Tekil swipe TEK girişlik batch üretir → ↶ davranışı eski
 *     popSingleLastFor ile birebir eşdeğer kalır (R2 sözleşmesi bozulmaz).
 *  3. ↺ "tümünü geri al" (popAllFor) playliste ait HER ŞEYİ geri koyar —
 *     batchId'den bağımsız; karışık yığında da değişmez.
 *  4. Üstteki giriş başka playliste aitse ↶ NO-OP — yığın dokunulmaz.
 */
class PlaylistBatchUndoTest {

    private fun song(id: String) = Song(
        videoId = id,
        title = "Şarkı $id",
        artist = "Sanatçı",
        durationSec = 180,
    )

    /** Test kurulumu için aynı batchId'li girişler üretir. */
    private fun entry(
        playlistId: Long,
        id: String,
        batchId: Long,
        diskDeleteScheduled: Boolean = false,
    ) = RemovedPlaylistEntry(playlistId, song(id), diskDeleteScheduled, batchId)

    // ——— batchId üretimi ————————————————————————————————————————————————

    @Test
    fun `newRemovalBatchId benzersiz ve artan kimlik üretir`() {
        val a = newRemovalBatchId()
        val b = newRemovalBatchId()
        assertNotEquals(a, b)
        assertTrue(b > a)
    }

    @Test
    fun `varsayılan batchId her girişte farklıdır`() {
        // Tekil swipe yolu batchId vermeden kurar (default param) — iki girişin
        // kazara AYNI olaya bağlanmaması default üretimle garanti edilir.
        val e1 = RemovedPlaylistEntry(1L, song("a"), diskDeleteScheduled = false)
        val e2 = RemovedPlaylistEntry(1L, song("b"), diskDeleteScheduled = false)
        assertNotEquals(e1.batchId, e2.batchId)
    }

    // ——— ↶ toplu olayın tamamını geri koyar ——————————————————————————————

    @Test
    fun `toplu çıkarma tüm girişlere aynı batchId verir ve ↶ batch'i bütünüyle geri koyar`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        val batch = newRemovalBatchId()
        stack.addLast(entry(1L, "a", batch))
        stack.addLast(entry(1L, "b", batch, diskDeleteScheduled = true))
        stack.addLast(entry(1L, "c", batch))

        val restored = popBatchOfLastFor(stack, playlistId = 1L)

        // Grubun TAMAMI, çıkarma sırasıyla geri döner.
        assertEquals(listOf("a", "b", "c"), restored.map { it.song.videoId })
        assertTrue(restored.all { it.batchId == batch })
        assertTrue(restored.all { it.playlistId == 1L })
        // Yığın boşalır.
        assertTrue(stack.isEmpty())
    }

    @Test
    fun `tekil swipe tek girişlik batch üretir ve ↶ yalnız onu geri koyar`() {
        // R2 sözleşmesi: ↶ eski popSingleLastFor davranışının birebir üst kümesi.
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(entry(1L, "a", newRemovalBatchId()))
        val singleBatch = newRemovalBatchId()
        stack.addLast(entry(1L, "b", singleBatch, diskDeleteScheduled = true))

        val restored = popBatchOfLastFor(stack, playlistId = 1L)

        assertEquals(listOf("b"), restored.map { it.song.videoId })
        assertEquals(singleBatch, restored.single().batchId)
        assertEquals(true, restored.single().diskDeleteScheduled)
        assertEquals(1, stack.size)
        assertEquals("a", stack.last().song.videoId)
    }

    // ——— ↶ bir seferde YALNIZ SON batch'i düşürür ————————————————————————

    @Test
    fun `karışık sıralarda ↶ son olayı alır önceki olaylar yığında kalır`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        // Sıra: tekil A → toplu B (3 şarkı) → tekil C.
        stack.addLast(entry(1L, "A", newRemovalBatchId()))
        val batchB = newRemovalBatchId()
        stack.addLast(entry(1L, "B1", batchB))
        stack.addLast(entry(1L, "B2", batchB))
        stack.addLast(entry(1L, "B3", batchB))
        stack.addLast(entry(1L, "C", newRemovalBatchId()))

        // 1. ↶ → C geri gelir; A + B(3) yığında kalır.
        val first = popBatchOfLastFor(stack, playlistId = 1L)
        assertEquals(listOf("C"), first.map { it.song.videoId })
        assertEquals(4, stack.size)

        // 2. ↶ → B grubunun TAMAMI (3 şarkı) geri gelir.
        val second = popBatchOfLastFor(stack, playlistId = 1L)
        assertEquals(listOf("B1", "B2", "B3"), second.map { it.song.videoId })
        assertEquals(1, stack.size)

        // 3. ↶ → A geri gelir; yığın boşalır.
        val third = popBatchOfLastFor(stack, playlistId = 1L)
        assertEquals(listOf("A"), third.map { it.song.videoId })
        assertTrue(stack.isEmpty())
    }

    @Test
    fun `aynı playlistte art arda iki toplu çıkarmada ↶ yalnız son grubu alır`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        val batch1 = newRemovalBatchId()
        stack.addLast(entry(1L, "x1", batch1))
        stack.addLast(entry(1L, "x2", batch1))
        val batch2 = newRemovalBatchId()
        stack.addLast(entry(1L, "y1", batch2))
        stack.addLast(entry(1L, "y2", batch2))

        val restored = popBatchOfLastFor(stack, playlistId = 1L)

        assertEquals(listOf("y1", "y2"), restored.map { it.song.videoId })
        assertEquals(listOf("x1", "x2"), stack.map { it.song.videoId })
    }

    // ——— ↶ playlist guard'ı ————————————————————————————————————————————————

    @Test
    fun `↶ üstteki giriş başka playliste aitse yığını dokunmaz`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(entry(1L, "a", newRemovalBatchId()))
        stack.addLast(entry(2L, "b", newRemovalBatchId()))

        val restored = popBatchOfLastFor(stack, playlistId = 1L)

        assertTrue(restored.isEmpty())
        assertEquals(2, stack.size)
    }

    @Test
    fun `↶ boş yığında boş liste döner`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        assertTrue(popBatchOfLastFor(stack, playlistId = 1L).isEmpty())
        assertTrue(stack.isEmpty())
    }

    @Test
    fun `eski çıkarma işi yeni batch girişini güncelleyemez`() {
        val oldBatch = newRemovalBatchId()
        val newBatch = newRemovalBatchId()
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(entry(1L, "same-song", newBatch))

        assertEquals(-1, findPlaylistRemovalEntryIndex(stack, 1L, "same-song", oldBatch))
        assertEquals(0, findPlaylistRemovalEntryIndex(stack, 1L, "same-song", newBatch))
    }

    @Test
    fun `batch undo çıkarma işlemlerinin ters sırasıyla konumları geri yükler`() {
        val batchId = newRemovalBatchId()
        val batch = listOf(
            entry(1L, "first", batchId).copy(position = 0),
            entry(1L, "second", batchId).copy(position = 0),
        )

        assertEquals(
            listOf("second", "first"),
            playlistRemovalRestoreOrder(batch).map { it.song.videoId },
        )
    }

    // ——— ↺ (popAllFor) sözleşmesi batchId'den bağımsız kalır ————————————————

    @Test
    fun `tümünü geri al toplu girişleri de batch'ten bağımsız komple geri koyar`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        val batchBulk = newRemovalBatchId()
        stack.addLast(entry(1L, "a", newRemovalBatchId()))
        stack.addLast(entry(2L, "x", newRemovalBatchId()))
        stack.addLast(entry(1L, "b1", batchBulk, diskDeleteScheduled = true))
        stack.addLast(entry(1L, "b2", batchBulk))

        val restored = popAllFor(stack, playlistId = 1L)

        // Tekil + toplu karışık: playlist 1'e ait HER ŞEY, ekleme sırasıyla.
        assertEquals(listOf("a", "b1", "b2"), restored.map { it.song.videoId })
        // Diğer playlistin girişi yığından DÜŞÜRÜLMEZ.
        assertEquals(1, stack.size)
        assertEquals("x", stack.single().song.videoId)
        assertFalse(restored.isEmpty())
    }

    @Test
    fun `pencere kapanışı toplu girişleri de düşürür`() {
        // discardPlaylistRemovalWindow popAllFor kullanır: batchId'li toplu
        // girişler de kapanan pencerede sonraki ↺'ya sızmaz (F3 sözleşmesi).
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        val batch = newRemovalBatchId()
        stack.addLast(entry(1L, "b1", batch, diskDeleteScheduled = true))
        stack.addLast(entry(1L, "b2", batch, diskDeleteScheduled = true))
        stack.addLast(entry(2L, "x", newRemovalBatchId()))

        popAllFor(stack, playlistId = 1L)

        assertEquals(1, stack.size)
        assertEquals("x", stack.single().song.videoId)
    }
}
