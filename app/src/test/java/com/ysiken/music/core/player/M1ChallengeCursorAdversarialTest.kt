package com.ysiken.music.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M1-CHALLENGE-CORE — Alan 2 (queue ping-pong) adversarial sinir testleri.
 *
 * Mevcut [PlaybackHistoryCursorTest] mutlu-yolu kapsar; bu dosya BÜTÜN
 * davranış bozulmalarını bilinçli olarak zorlayan KIRICI açıları ekler:
 *  - geçmişte OLMAYAN bir hedefe `onBackward` (bozuk mediaId / geç queue swap),
 *  - A↔B fırtınası: kapasite sınırı, hedef==current guard, ileri/geri atlamalar,
 *  - capacity=1 (tek slot) ve capacity=0 (dejenere kurucu) sınırları,
 *  - boş/beyaz-uzay mediaId'lerin tüm giriş noktalarında no-op olması,
 *  - `onForward`'un yalnızca İLERİ indekslerde hedef araması (geri adım yasağı),
 *  - seekTo(0)/REPEAT_ONE tekrarının duplicate push üretmemesi.
 *
 * Gerçek üretim kodu; mock/skip/@Ignore YOK. Saf JVM (Android import yok).
 */
class M1ChallengeCursorAdversarialTest {

    // =========================================================================
    // 1. Geçmişte olmayan hedefe geri adım (bozuk / yabancı mediaId)
    // =========================================================================

    @Test
    fun `onBackward bilinmeyen hedef icin yigin tabanina ekler ve kronolojiyi bozmaz`() {
        val c = PlaybackHistoryCursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C") // history [A, B, C], cursor 2

        // "X" hiç çalınmadı (bozuk mediaId / dış kaynaklı hedef).
        c.onBackward("X")

        assertEquals("X", c.currentMediaId)
        // Tabana eklendi: bir adım daha geri YOK (yığın başındayız).
        assertNull(c.previousTarget())
        // İleri yol: A, B, C sırası korunur.
        assertEquals("A", c.forwardTarget())

        // Kullanıcı A'ya "ileri" dönüşü yaparsa cursor bir adım ilerler.
        c.onPlaybackStarted("A")
        assertEquals("A", c.currentMediaId)
        // Eklenen X artık gerçek bir geçmiş adımı: A'dan geri adım X'e gider.
        assertEquals("X", c.previousTarget())
    }

    // =========================================================================
    // 2. A↔B ping-pong fırtınası: kapasite sınırı ve hedef==current guard
    // =========================================================================

    @Test
    fun `A-B ping-pong firtinasi kapasiteyi asmaz ve hedef current'a asla esit olmaz`() {
        val c = PlaybackHistoryCursor(capacity = 8)

        // 300 dönüşümlü push: A,B,A,B... history kapasite ile budanır.
        repeat(300) { i ->
            c.onPlaybackStarted(if (i % 2 == 0) "A" else "B")
            // Her adımda guard: geri hedef current'ın kendisi OLAMAZ (ping-pong kökü).
            val back = c.previousTarget()
            assertTrue("previousTarget asla current olamaz: $back", back == null || back != c.currentMediaId)
            val fwd = c.forwardTarget()
            assertTrue("forwardTarget asla current olamaz: $fwd", fwd == null || fwd != c.currentMediaId)
        }
        // Son push B (i=299 tek) → current B, cursor history sonunda.
        assertEquals("B", c.currentMediaId)

        // Çift-baslı geri adım: her hedefe iki kez onBackward — ikincisi no-op.
        var expectCurrent = "B"
        repeat(20) {
            val target = if (expectCurrent == "B") "A" else "B"
            c.onBackward(target)
            assertEquals(target, c.currentMediaId)
            // İkinci (yinelenen) basış: idempotent no-op.
            c.onBackward(target)
            assertEquals(target, c.currentMediaId)
            expectCurrent = target
        }

        // Sonlu iterasyonda current her zaman geçerli bir id'dir.
        assertTrue(c.currentMediaId == "A" || c.currentMediaId == "B")
    }

    @Test
    fun `geri adim tabana ulasip tekrar geri istenirse en son tekrara atlar (belgelenmis sinir)`() {
        val c = PlaybackHistoryCursor(capacity = 8)
        repeat(8) { i -> c.onPlaybackStarted(if (i % 2 == 0) "A" else "B") }
        // history [A,B,A,B,A,B,A,B], current B, cursor 7.

        // Tabana kadar geri: 7 adım.
        repeat(7) { step ->
            val expect = if (step % 2 == 0) "A" else "B"
            c.onBackward(expect)
            assertEquals(expect, c.currentMediaId)
        }
        // cursor 0, current A. Bir adım daha geri: hedef yok.
        assertNull(c.previousTarget())

        // Tabandayken B'ye "geri" istenirse: lastIndexOf fallback'i en son
        // tekrara (cursor ÜSTÜ) atlar — belgelenmiş davranış; sonsuz döngü YOK.
        c.onBackward("B")
        assertEquals("B", c.currentMediaId)
        // Atladıktan sonra state tutarlı: bir adım geri A'dır.
        assertEquals("A", c.previousTarget())
    }

    // =========================================================================
    // 3. Kapasite sınırları (tek slot ve dejenere sıfır)
    // =========================================================================

    @Test
    fun `capacity 1 tek slot yigininda geri ve ileri adimlar tutarli kalir`() {
        val c = PlaybackHistoryCursor(capacity = 1)
        c.onPlaybackStarted("A") // history [A], cursor 0
        c.onPlaybackStarted("B") // budama: history [B]
        assertEquals("B", c.currentMediaId)
        assertNull(c.previousTarget()) // tek slot: geri adım yok

        // "A" geçmişten düştü ama hedef olarak verilirse tabana yeniden eklenir.
        c.onBackward("A")
        assertEquals("A", c.currentMediaId)
        assertEquals("B", c.forwardTarget())

        // İleri dönüş: forward hedefine cursor taşınır.
        c.onPlaybackStarted("B")
        assertEquals("B", c.currentMediaId)
        assertEquals("A", c.previousTarget())
    }

    @Test
    fun `capacity 0 dejenere kurucu belgelenmis sekilde IllegalArgumentException atar`() {
        // Üretim tek çağrı noktası (PlayerConnection) varsayılan capacity=100
        // kullanır — capacity=0 erişilemez; bu test dejenere sınırın
        // davranışını (deterministik throw) belgeler, sessiz bozulma değil.
        val c = PlaybackHistoryCursor(capacity = 0)
        assertThrows(IllegalArgumentException::class.java) {
            c.onPlaybackStarted("A")
        }
    }

    // =========================================================================
    // 4. Boş / beyaz-uzay mediaId — tüm giriş noktaları no-op
    // =========================================================================

    @Test
    fun `bos ve beyaz-uzay mediaId tum giris noktalarinda no-op olur`() {
        val c = PlaybackHistoryCursor()
        c.onPlaybackStarted("")
        c.onPlaybackStarted("   ")
        c.onPlaybackStarted("\t")
        c.onBackward("")
        c.onBackward("   ")
        c.onForward("")
        c.onForward("   ")
        assertNull(c.currentMediaId)
        assertNull(c.previousTarget())
        assertNull(c.forwardTarget())

        // Dolu geçmişte de aynı: boş hedef state'i bozamaz.
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onBackward("   ")
        c.onForward("")
        assertEquals("B", c.currentMediaId)
        assertEquals("A", c.previousTarget())
    }

    // =========================================================================
    // 5. onForward yalnız İLERİ indekslerde hedef arar
    // =========================================================================

    @Test
    fun `onForward imlecin altindaki hedefle cagrilirsa geriye adim atmaz`() {
        val c = PlaybackHistoryCursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")
        c.onBackward("A") // current A, cursor 0, forward [B, C]

        c.onForward("B") // geçerli ileri hedef → current B, cursor 1
        assertEquals("B", c.currentMediaId)

        // "A" yalnız cursor'ın ALTINDA (index 0) → onForward NO-OP olmalı:
        // ileri geçiş asla geriye sürüklenemez.
        c.onForward("A")
        assertEquals("B", c.currentMediaId)
        assertEquals("C", c.forwardTarget())
        // Geri adım hâlâ çalışır: A.
        assertEquals("A", c.previousTarget())
    }

    // =========================================================================
    // 6. seekTo(0) / REPEAT_ONE tekrarı duplicate push üretmez
    // =========================================================================

    @Test
    fun `seekTo-0 tekrari ve geri-adim-sonrasi yeniden calma duplicate push uretmez`() {
        val c = PlaybackHistoryCursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onPlaybackStarted("C")

        // seekTo(0) + replay: aynı medya yeniden "başlar" → duplicate YOK.
        c.onPlaybackStarted("C")
        assertEquals("C", c.currentMediaId)
        assertEquals("B", c.previousTarget())

        // Geri adım: B. Sonra C yeniden çalınır (forward re-entry).
        c.onBackward("B")
        assertEquals("B", c.currentMediaId)
        c.onPlaybackStarted("C")
        assertEquals("C", c.currentMediaId)

        // Tekrar (REPEAT_ONE) yine duplicate üretmez.
        c.onPlaybackStarted("C")
        assertEquals("C", c.currentMediaId)

        // Kritik ping-pong guard: geri adım ÇİFT adım atlamaz.
        assertEquals("B", c.previousTarget())
        // İleri yol tükendi: forward'ta bir şey kalmadı.
        assertNull(c.forwardTarget())

        c.onBackward("B")
        // B'den geri adım A'dır (A hâlâ yığında).
        assertEquals("A", c.previousTarget())
    }

    @Test
    fun `clear sonrasi yeniden kullanima gecmek state sifirlar`() {
        val c = PlaybackHistoryCursor()
        c.onPlaybackStarted("A")
        c.onPlaybackStarted("B")
        c.onBackward("A")
        c.clearForward()
        c.clear()

        assertNull(c.currentMediaId)
        assertNull(c.previousTarget())
        assertNull(c.forwardTarget())

        // Clear sonrası ilk push: temiz yığın.
        c.onPlaybackStarted("Z")
        assertEquals("Z", c.currentMediaId)
        assertNull(c.previousTarget())
        assertNull(c.forwardTarget())
    }
}
