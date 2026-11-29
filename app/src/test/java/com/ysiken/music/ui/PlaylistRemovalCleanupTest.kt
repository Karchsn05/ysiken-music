package com.ysiken.music.ui

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görev R2 — playlistten çıkarma + koşullu disk temizliği SAF kural testleri.
 *
 * Disk kuralı ([shouldDeleteDownloadedFile]) — kullanıcı isteği BİREBİR:
 * "playlistten silinen bir şarkı başka bir playlistte yoksa(geçmiş hariç)
 * diske kayıtlıysa da silinsin":
 *  1. başka playlistte VAR + indirilmiş → dosya KALIR (false);
 *  2. başka playlistte YOK + indirilmiş → dosya SİLİNİR (true);
 *  3. başka playlistte YOK + indirilmemiş → false (silinecek dosya yok);
 *  4. başka playlistte VAR + indirilmemiş → false.
 *
 * "Geçmiş hariç" kapsam garantisi YAPISALDIR: otherPlaylistCount yalnız
 * playlist_songs tablosundan sayar (playlistCountOfSong); Geçmiş /
 * Beğenilenler / Sesle Bulunanlar songs-tablosu görünümleri (playlist DEĞİL)
 * olduğundan sayıma giremezler.
 *
 * Undo yığını ([popBatchOfLastFor] / [popAllFor]):
 *  - REV10 C (K3): tekil geri al üst girişin BATCH'ini (tekil olayda tek
 *    giriş, toplu çıkarmada grubun tamamı) geri koyar — eski popSingleLastFor
 *    sözleşmesinin üst kümesi; batch testleri PlaylistBatchUndoTest'te.
 *  - tümünü geri al yalnız BU playliste ait girişleri, ekleme (= çıkarma
 *    zamanı) sırasıyla döndürür; diğer playlistlerin girişleri yığında kalır.
 */
class PlaylistRemovalCleanupTest {

    private fun song(id: String) = Song(
        videoId = id,
        title = "Şarkı $id",
        artist = "Sanatçı",
        durationSec = 180,
    )

    // ——— Disk kuralı: 4 doğruluk durumu ————————————————————————————————

    @Test
    fun `başka playlistte varsa indirilmiş şarkının dosyası silinmez`() {
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 1, downloaded = true))
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 3, downloaded = true))
    }

    @Test
    fun `başka playlistte yoksa indirilmiş şarkının dosyası silinir`() {
        assertTrue(shouldDeleteDownloadedFile(otherPlaylistCount = 0, downloaded = true))
    }

    @Test
    fun `indirilmemiş şarkıda disk işlemi yapılmaz`() {
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 0, downloaded = false))
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 2, downloaded = false))
    }

    @Test
    fun `sıfır sayaç kuralın tek silme kapısıdır`() {
        // Kapsam dokümantasyonu: sayaç yalnız kullanıcı playlistlerinden gelir
        // (geçmiş hariç) — kural bunu 0 / ≠0 ayrımıyla uygular.
        assertTrue(shouldDeleteDownloadedFile(0, true))
        assertFalse(shouldDeleteDownloadedFile(0, false))
    }

    // ——— REV9 K2 köprüsü: normalize-anahtar korumacılığı —————————————————

    @Test
    fun `aynı anahtarlı kopya varken kural dosyayı silmeyi durdurur`() {
        // D raporu K-2a: hedef dosya adı videoId'sizdir (AudioTagger.targetFile) —
        // aynı "Sanatçı - Başlık" adını paylaşan BAŞKA downloaded=1 satırı varken
        // silme, o kopyanın offline dosyasını da öldürür. Bu koşul
        // otherPlaylistCount==0 koşulunun ÖNÜNDEDİR (0 sayaçta bile silme YOK).
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 0, downloaded = true, hasSameTrackDuplicate = true))
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 2, downloaded = true, hasSameTrackDuplicate = true))
    }

    @Test
    fun `aynı anahtarlı kopya yokken kural mevcut sözleşmeyi korur`() {
        assertTrue(shouldDeleteDownloadedFile(otherPlaylistCount = 0, downloaded = true, hasSameTrackDuplicate = false))
        assertFalse(shouldDeleteDownloadedFile(otherPlaylistCount = 1, downloaded = true, hasSameTrackDuplicate = false))
        // Varsayılan parametre: eski 2-arg çağrıları K2'siz sözleşmeyle çalışır.
        assertTrue(shouldDeleteDownloadedFile(0, true))
    }

    @Test
    fun `trackKeyOf harf durumu ve noktalama farklarını yok sayar`() {
        assertEquals(trackKeyOf("Şarkı A", "Sanatçı B"), trackKeyOf("şarkı a!", "sanatçı b"))
        assertEquals("şarkı a|sanatçı b", trackKeyOf("Şarkı A", "Sanatçı B"))
    }

    @Test
    fun `isSameTrackKey süre farkına 3 sn tolerans tanır`() {
        assertTrue(isSameTrackKey("A", "B", 180, "A", "B", 183))
        assertTrue(isSameTrackKey("A", "B", 180, "A", "B", 177))
        assertFalse(isSameTrackKey("A", "B", 180, "A", "B", 184))
        assertFalse(isSameTrackKey("A", "B", 180, "A", "B", 176))
    }

    @Test
    fun `isSameTrackKey bilinmeyen sürede yalnız anahtara bakar`() {
        // Korumacı yön: süre bilinmiyorsa (<=0) anahtar eşleşmesi yeterli —
        // şüphede dosya SİLİNMEZ.
        assertTrue(isSameTrackKey("A", "B", 0, "A", "B", 180))
        assertTrue(isSameTrackKey("A", "B", 180, "A", "B", 0))
        assertFalse(isSameTrackKey("A", "B", 0, "C", "D", 0))
    }

    @Test
    fun `isSameTrackKey farklı başlık veya sanatçıda eşleşmez`() {
        assertFalse(isSameTrackKey("A", "B", 180, "C", "B", 180))
        assertFalse(isSameTrackKey("A", "B", 180, "A", "D", 180))
    }

    // ——— Undo penceresi sözleşmesi ——————————————————————————————————————

    @Test
    fun `undo penceresi 2000 ms'dir ve ekran zamanlayıcısıyla ortaktır`() {
        assertEquals(2000L, REMOVAL_UNDO_WINDOW_MS)
    }

    // ——— Undo yığını: tümünü geri al ————————————————————————————————————
    // REV9 B4: diskDeleteScheduled=true girişte undo, ertelenmiş silme job'ını
    // İPTAL eder (AppViewModel.cancelScheduledDiskDelete) — dosya yerindedir,
    // yeniden indirme YAPILMAZ (eski autoEnqueueDownloadIfMissing öldü).
    // REV10 C (K3): tekil geri al popBatchOfLastFor'a devredildi — batch
    // sözleşmeleri PlaylistBatchUndoTest'te doğrulanır.

    @Test
    fun `tümünü geri al yalnız bu playlistin girişlerini çıkarma sırasıyla döndürür`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(RemovedPlaylistEntry(1L, song("a"), diskDeleteScheduled = false))
        stack.addLast(RemovedPlaylistEntry(2L, song("x"), diskDeleteScheduled = true))
        stack.addLast(RemovedPlaylistEntry(1L, song("b"), diskDeleteScheduled = true))

        val restored = popAllFor(stack, playlistId = 1L)

        assertEquals(listOf("a", "b"), restored.map { it.song.videoId })
        assertTrue(restored.all { it.playlistId == 1L })
        // Diğer playlistin girişi yığından DÜŞÜRÜLMEZ.
        assertEquals(1, stack.size)
        assertEquals("x", stack.single().song.videoId)
    }

    @Test
    fun `tümünü geri al eşleşme yoksa boş döner ve yığın aynı kalır`() {
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(RemovedPlaylistEntry(2L, song("x"), diskDeleteScheduled = false))

        val restored = popAllFor(stack, playlistId = 1L)

        assertTrue(restored.isEmpty())
        assertEquals(1, stack.size)
    }

    // ——— REV9 F3: pencere-kapanışı temizliği —————————————————————————————

    @Test
    fun `pencere kapanışı bu playlistin girişlerini düşürür diğerlerini korur`() {
        // discardPlaylistRemovalWindow, popAllFor ile aynı SAF çekirdeği kullanır:
        // kapanmış pencerenin çıkarımları sonraki "Geri Al (tümü)"nde geri gelmez.
        val stack = ArrayDeque<RemovedPlaylistEntry>()
        stack.addLast(RemovedPlaylistEntry(1L, song("a"), diskDeleteScheduled = true))
        stack.addLast(RemovedPlaylistEntry(2L, song("x"), diskDeleteScheduled = false))
        stack.addLast(RemovedPlaylistEntry(1L, song("b"), diskDeleteScheduled = true))

        popAllFor(stack, playlistId = 1L)

        assertEquals(1, stack.size)
        assertEquals("x", stack.single().song.videoId)
    }
}
