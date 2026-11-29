package com.ysiken.music.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * B5 — PlaybackHistoryCursor sinir testleri (SAFE; Android import YOK).
 *
 * Matris: REPEAT_OFF / REPEAT_ALL / REPEAT_ONE × shuffle OFF/ON — aslında
 * shuffle bu sınıfı hiç etkilemez (cursor mantığı yalnız "en son çalınan"
 * şarkıya geri dönmeye yarar); iki bit aynı sonucu doğrular.
 *
 *     [A→B→C çal; prev×3; next×2] → osilasyon YOK;
 *     prev adımları birebir geri, next adımları birer ileri.
 */
class PlaybackHistoryCursorTest {

    private fun cursor(capacity: Int = DEFAULT_CAPACITY) =
        PlaybackHistoryCursor(capacity = capacity)

    private companion object {
        const val DEFAULT_CAPACITY = 100
    }

    @Test
    fun `mevcut yıldız ileri gidiş için boştur`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C") // current = C (cursor 2)
        // Geriye tek adım: C'den B'ye.
        assertEquals("B", c.previousTarget())
        // İleri gidiş yolu: C'ten sonra bir şey yok.
        assertNull(c.forwardTarget())
    }

    @Test
    fun `geri adım exact once per press`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        assertEquals("B", c.previousTarget())
        c.onBackward("B") // current = B
        assertEquals("B", c.currentMediaId)
        assertEquals("A", c.previousTarget()) // bir adım geri: A
        c.onBackward("A")
        assertNull(c.previousTarget()) // yığın başında
    }

    @Test
    fun `geri geçişte push yapılmaz yığın bozulmaz`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C") // current = C
        c.onBackward("B") // geri: current = B (push YASAK)
        // Forward yolu "cursor sonrası" indislerden hesaplanır: [C].
        assertEquals("C", c.forwardTarget())
        c.onBackward("A") // current = A
        // İleri gidiş: B, C sırası geri sayılabilir.
        assertEquals("B", c.forwardTarget())
    }

    @Test
    fun `ileri gidiş ileri yolda oynatilir`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onBackward("B") // current = B, forward = [C]
        assertEquals("C", c.forwardTarget())
        // Forward ilerlenince yeni current bağlanır (push YASAK DEĞİL —
        // ileri geçiş push'tur; osilasyon yaratmaz).
        c.onPlaybackStarted("C")
        assertEquals("C", c.currentMediaId)
        assertNull(c.forwardTarget())
    }

    @Test
    fun `ileri gidişte forward yığını ezer`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onBackward("B") // forward = [C]
        c.onPlaybackStarted("D") // ileri geçiş push -> forward boşaltılır
        assertNull(c.forwardTarget())
        assertEquals("D", c.currentMediaId)
    }

    @Test
    fun `repeat one ayni medyanin tekrarinda push eklenmez`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("A") // REPEAT_MODE_ONE: aynı medyaId tekrarlar
        assertEquals("A", c.currentMediaId)
        assertNull(c.forwardTarget())
    }

    @Test
    fun `repeat all wrap ileri geçişi normal push yapar`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        // REPEAT_MODE_ALL: wrap -> A'ya geri dönülür (transition tetiklenir).
        c.onPlaybackStarted("A")
        assertEquals("A", c.currentMediaId)
        assertEquals("C", c.previousTarget()) // wrap yeni playback olayı olarak kaydedilir
    }

    @Test
    fun `A B A chronology retains repeated track as separate playback event`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("A")

        assertEquals("B", c.previousTarget())
        c.onBackward("B")
        assertEquals("A", c.previousTarget())
        assertEquals("A", c.forwardTarget())
        c.onPlaybackStarted("A")
        assertEquals("A", c.currentMediaId)
        assertEquals("B", c.previousTarget())
        assertNull(c.forwardTarget())
    }

    @Test
    fun `kapasite sınırı eski kayıtları düşer`() {
        val c = cursor(capacity = 3)
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onPlaybackStarted("D") // A düşer; history [B, C, D]
        assertEquals("C", c.previousTarget()) // cursor-1 indis
        c.onBackward("C")
        assertEquals("B", c.previousTarget())
    }

    @Test
    fun `shuffle bayrak bu modeli etkilemez`() {
        // Shuffle açık/kapalı — önceki hedef aynıdır (cursor mantığı
        // yalnız "en son çalınan" şarkıya döner).
        val kapali = cursor()
        kapali.onPlaybackStarted("A")
        kapali.onPlaybackStarted("B")
        kapali.onPlaybackStarted("C")
        val acik = cursor()
        acik.onPlaybackStarted("A")
        acik.onPlaybackStarted("B")
        acik.onPlaybackStarted("C")
        assertEquals("B", kapali.previousTarget())
        assertEquals("B", acik.previousTarget())
        // Forward yolu henüz boştur (geri adım yapılmadı) — yalnız okur.
        assertNull(kapali.forwardTarget())
        assertNull(acik.forwardTarget())
    }

    @Test
    fun `clearForward forward yığınını boşaltır`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onBackward("B") // forward = [C]
        assertEquals("C", c.forwardTarget())
        c.clearForward()
        assertNull(c.forwardTarget())
    }

    @Test
    fun `forwardTarget currentId ile aynı hedefi listeden çıkarıp bir sonrakini döndürür`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onBackward("A") // current = A, forward = [B, C]
        // Reflection ile forward başına currentId ("A") ekleyerek takılma senaryosunu simüle et
        val forwardField = PlaybackHistoryCursor::class.java.getDeclaredField("forward").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val forwardList = forwardField.get(c) as MutableList<String>
        forwardList.add(0, "A")
        assertEquals(listOf("A", "B", "C"), forwardList)

        // forwardTarget() currentId olan "A"'yı listeden çıkarıp "B"'yi döndürmeli
        assertEquals("B", c.forwardTarget())
        assertEquals(listOf("B", "C"), forwardList)
    }

    @Test
    fun `forwardTarget currentId tek hedef ise onu çıkarıp null döndürür`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onBackward("A") // current = A, forward = [B]
        val forwardField = PlaybackHistoryCursor::class.java.getDeclaredField("forward").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val forwardList = forwardField.get(c) as MutableList<String>
        forwardList.clear()
        forwardList.add("A")

        assertNull(c.forwardTarget())
        assertEquals(emptyList<String>(), forwardList)
    }

    @Test
    fun `ardışık backward ve forward geçişlerinde ileri adımları sırayla izler`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onPlaybackStarted("D")

        // Geri adımlar: D -> C -> B -> A
        c.onBackward("C")
        assertEquals("C", c.currentMediaId)
        assertEquals("D", c.forwardTarget())

        c.onBackward("B")
        assertEquals("B", c.currentMediaId)
        assertEquals("C", c.forwardTarget())

        c.onBackward("A")
        assertEquals("A", c.currentMediaId)
        assertEquals("B", c.forwardTarget())

        // İleri adımlar: A -> B -> C -> D
        c.onPlaybackStarted("B")
        assertEquals("B", c.currentMediaId)
        assertEquals("C", c.forwardTarget())

        c.onPlaybackStarted("C")
        assertEquals("C", c.currentMediaId)
        assertEquals("D", c.forwardTarget())

        c.onPlaybackStarted("D")
        assertEquals("D", c.currentMediaId)
        assertNull(c.forwardTarget())
    }

    @Test
    fun `onBackward ayni parca icin ikinci kez cagrildiginda cift adim veya ping-pong uretmez`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")

        c.onBackward("B")
        assertEquals("B", c.currentMediaId)
        assertEquals("A", c.previousTarget())
        assertEquals("C", c.forwardTarget())

        // Ikinci kez ayni hedefle onBackward cagrilirsa no-op olmali
        c.onBackward("B")
        assertEquals("B", c.currentMediaId)
        assertEquals("A", c.previousTarget())
        assertEquals("C", c.forwardTarget())
    }

    @Test
    fun `onForward mevcut parca veya bos hedef icin guvenli no-op olur`() {
        val c = cursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onBackward("A")

        c.onForward("A")
        c.onForward("")
        assertEquals("A", c.currentMediaId)
        assertEquals("B", c.forwardTarget())
    }
}
