package com.ysiken.music.data.downloader

import kotlinx.coroutines.CancellationException
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException

/**
 * M1-CHALLENGE-CORE — Alan 3 (yarım önbellek / indirme) adversarial sözleşme
 * testleri: DownloadEngine'in saf karar fonksiyonları.
 *
 * Kırma hedefleri:
 *  - `shouldInvalidatePartFiles`: akış sayısı/bayt kayması, yinelenen/eksik
 *    config, sınır indeksleri (-1, numStreams, numStreams-1), beyaz-uzay,
 *    legacy (config=null) parçalar, degenerate numStreams=0,
 *  - `streamCountForRangeSupport`: HTTP 200/206/null/5xx matrisi —
 *    çok akışlı range isteğinde 200 yanıtı (range ihlali) tek akışa düşmeli,
 *  - `shouldDeletePartFilesOnFailure`: SARILMIŞ (wrapped) iptal — yalnız
 *    doğrudan CancellationException part dosyalarını silmeli.
 *
 * Mevcut [DownloadByteResumeContractTest] temel yolları kapsar; buradaki
 * açılar sınır değerler ve hata yollarıdır. Gerçek üretim kodu, mock yok.
 */
class M1ChallengeDownloadContractsAdversarialTest {

    // =========================================================================
    // 1. shouldInvalidatePartFiles — sınır indeksleri ve config kayması
    // =========================================================================

    @Test
    fun `part config tam eslesmede gecerli parcalar korunur`() {
        assertFalse(
            "birebir config + geçerli indeksler → invalidate ETMEMELİ",
            shouldInvalidatePartFiles(
                numStreams = 4, totalBytes = 1000L, savedConfig = "4:1000", existingPartIndices = listOf(0, 1, 2, 3),
            ),
        )
    }

    @Test
    fun `part config beyaz uzay toleransi trim ile eslesir`() {
        assertFalse(
            "config çevresindeki boşluklar trim'lenip eşleşmeli",
            shouldInvalidatePartFiles(
                numStreams = 4, totalBytes = 1000L, savedConfig = "  4:1000\t", existingPartIndices = listOf(0, 3),
            ),
        )
    }

    @Test
    fun `akissayisi kaymesi ve toplam bayt kaymasi parcalari gecersiz kilar`() {
        assertTrue(
            "numStreams değişirse ofsetler kayar → invalidate",
            shouldInvalidatePartFiles(3, 1000L, "4:1000", listOf(0, 1, 2)),
        )
        assertTrue(
            "totalBytes değişirse ofsetler kayar → invalidate",
            shouldInvalidatePartFiles(4, 2048L, "4:1000", listOf(0, 1, 2, 3)),
        )
    }

    @Test
    fun `legacy config siz parcalar her zaman gecersizdir`() {
        assertTrue(
            "config yok + diskte parça → eski şemadan kalma → invalidate",
            shouldInvalidatePartFiles(4, 1000L, null, listOf(0)),
        )
        assertFalse(
            "config yok + parça da yok → temiz başlangıç",
            shouldInvalidatePartFiles(4, 1000L, null, emptyList()),
        )
    }

    @Test
    fun `sinir indeksleri -1 ve numStreams gecersiz numStreams-1 gecerli`() {
        assertTrue(
            "indeks == numStreams sınır DIŞI → invalidate",
            shouldInvalidatePartFiles(4, 1000L, "4:1000", listOf(0, 4)),
        )
        assertTrue(
            "negatif indeks → invalidate",
            shouldInvalidatePartFiles(4, 1000L, "4:1000", listOf(-1)),
        )
        assertFalse(
            "indeks == numStreams-1 son geçerli sınır → KORUNUR",
            shouldInvalidatePartFiles(4, 1000L, "4:1000", listOf(3)),
        )
    }

    @Test
    fun `bos parca listesi degenerate numStreams 0 ve sifir bayt sinirlari`() {
        assertFalse(
            "boş parça listesi + eşleşen config → invalidate ETMEMELİ",
            shouldInvalidatePartFiles(3, 0L, "3:0", emptyList()),
        )
        // Degenerate: sıfır akışta tek parça bile geçersiz.
        assertTrue(shouldInvalidatePartFiles(0, 5L, "0:5", listOf(0)))
        assertFalse(shouldInvalidatePartFiles(0, 5L, "0:5", emptyList()))
    }

    @Test
    fun `formatPartConfig ayirac ve degerleri deterministik uretir`() {
        assertEquals("4:1000", formatPartConfig(4, 1000L))
        assertEquals("0:0", formatPartConfig(0, 0L))
        assertEquals("12:-1", formatPartConfig(12, -1L))
    }

    // =========================================================================
    // 2. streamCountForRangeSupport — HTTP range ihlali matrisi
    // =========================================================================

    @Test
    fun `cok akisli istekte 200 yaniti tek akisa dususer - range ihlali reddi`() {
        // Sunucu Range başlığını yok sayarsa (200 + tam gövde) segmentlerin
        // ofset kayması M4A bozulması üretir: motor tek akışa düşmeli.
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 4, probeResponseCode = 200))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 3, probeResponseCode = 200))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 4, probeResponseCode = null))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 4, probeResponseCode = 500))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 2, probeResponseCode = 403))
    }

    @Test
    fun `206 partial content cok akisi korur tek akis istegi aynen kalir`() {
        assertEquals(4, streamCountForRangeSupport(requestedStreams = 4, probeResponseCode = 206))
        assertEquals(2, streamCountForRangeSupport(requestedStreams = 2, probeResponseCode = 206))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 1, probeResponseCode = 200))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 1, probeResponseCode = 206))
        // Degenerate: sıfır akış istegi sıfır kalır (koşul requestedStreams > 1).
        assertEquals(0, streamCountForRangeSupport(requestedStreams = 0, probeResponseCode = 206))
    }

    // =========================================================================
    // 3. shouldDeletePartFilesOnFailure — sarilmiş iptal ayrımı
    // =========================================================================

    @Test
    fun `yalnizca dogrudan iptal part dosyalarini siler sarilmiş iptal silmez`() {
        // Doğrudan iptal → byte-resume DEVRE DIŞI: partlar temizlenir.
        assertTrue(shouldDeletePartFilesOnFailure(CancellationException("user cancel")))
        assertTrue(shouldDeletePartFilesOnFailure(object : CancellationException("sub") {}))

        // SARILMIŞ iptal: RuntimeException içinde CancellationException →
        // sözleşme gereği partlar KORUNUR (catch bloğu sarmalayıcı görür).
        val wrapped = RuntimeException("wrapper", CancellationException("inner"))
        assertFalse(shouldDeletePartFilesOnFailure(wrapped))

        // Ağ/IO hataları → byte-resume: partlar korunur.
        assertFalse(shouldDeletePartFilesOnFailure(IOException("reset")))
        assertFalse(shouldDeletePartFilesOnFailure(SocketTimeoutException("timeout")))
        assertFalse(shouldDeletePartFilesOnFailure(TimeoutException("timed out")))
        assertFalse(shouldDeletePartFilesOnFailure(OutOfMemoryError("oom")))
    }

    // =========================================================================
    // 4. Kuyruk türetme — terminal görev otomatik budama sınırı
    // =========================================================================

    @Test
    fun `terminal gorevler yalniz kuyruk tamamen bosalinca duser`() {
        // (saf türetme sözleşmesi: aktif görev varken terminal kayıt DÜŞMEMELİ)
        val tasks = listOf(
            DownloadTask(videoId = "t1", title = "Biten", artist = "", status = DownloadStatus.COMPLETED),
            DownloadTask(videoId = "t2", title = "Kalan", artist = "", status = DownloadStatus.RUNNING),
        )
        val pruned = tasks.pruneTerminalIfIdle()
        assertEquals(
            "aktif görev varken COMPLETED kayıt listede kalmalı",
            2,
            pruned.size,
        )
        assertEquals(1, tasks.activeTaskCount())
        // Tümü terminal → liste tamamen boşalır (oturum boyunca birikme yok).
        val allTerminal = listOf(
            DownloadTask("a", "A", "", DownloadStatus.COMPLETED),
            DownloadTask("b", "B", "", DownloadStatus.FAILED),
        )
        assertTrue(allTerminal.pruneTerminalIfIdle().isEmpty())
        assertEquals(0, allTerminal.activeTaskCount())
    }
}
