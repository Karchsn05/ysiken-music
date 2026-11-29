package com.ysiken.music.data.downloader

import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görev J — kuyruk durumu türetme kontratı (mini oynatıcı kutucuğu):
 *  1. Aktif olmayan görevler (COMPLETED/FAILED/CANCELLED) kutuya sızmaz.
 *  2. "O an indirilen" = İLK RUNNING görev; ilerlemesi birebir taşınır.
 *  3. "Sırada" = QUEUED görevler; kuyruk sırası korunur.
 *  4. Paralel indirmede (MAX_CONCURRENT=3) ikinci RUNNING "sırada" sayılmaz.
 *  5. Boş/aktif-olmayan kuyruk pasiftir → kutucuk gizlenir.
 */
class DownloadQueueStateTest {

    private fun task(
        id: String,
        status: DownloadStatus,
        progress: Int = 0,
    ) = DownloadTask(
        videoId = id,
        title = "Şarkı $id",
        artist = "Sanatçı $id",
        status = status,
        progress = progress,
    )

    @Test
    fun `boş kuyruk pasif durumdur`() {
        val state = emptyList<DownloadTask>().toQueueState()
        assertFalse(state.isActive)
        assertNull(state.currentTitle)
        assertEquals(0, state.pending.size)
        assertEquals(0, state.currentProgress)
    }

    @Test
    fun `tamamlanan ve başarısız görevler kutuya sızmaz`() {
        val state = listOf(
            task("a", DownloadStatus.COMPLETED, 100),
            task("b", DownloadStatus.FAILED),
            task("c", DownloadStatus.CANCELLED),
        ).toQueueState()
        assertFalse(state.isActive)
        assertNull(state.currentTitle)
        assertEquals(0, state.pending.size)
    }

    @Test
    fun `o an indirilen şarkı ilk RUNNING görevdir ve ilerlemesi taşınır`() {
        val state = listOf(
            task("q1", DownloadStatus.QUEUED),
            task("r1", DownloadStatus.RUNNING, 42),
            task("r2", DownloadStatus.RUNNING, 7),
        ).toQueueState()
        assertTrue(state.isActive)
        assertEquals("Şarkı r1", state.currentTitle)
        assertEquals(42, state.currentProgress)
    }

    @Test
    fun `pending yalnızca QUEUED görevlerdir ve kuyruk sırası korunur`() {
        val state = listOf(
            task("done", DownloadStatus.COMPLETED, 100),
            task("r1", DownloadStatus.RUNNING, 10),
            task("q3", DownloadStatus.QUEUED),
            task("q1", DownloadStatus.QUEUED),
            task("q2", DownloadStatus.QUEUED),
        ).toQueueState()
        assertTrue(state.isActive)
        assertEquals(listOf("Şarkı q3", "Şarkı q1", "Şarkı q2"), state.pending.map { it.title })
        assertEquals(setOf("q3", "q1", "q2"), state.pending.map { it.videoId }.toSet())
        // Restore sadakati: videoId + artist da taşınır.
        assertEquals("q3", state.pending.first().videoId)
        assertEquals("Sanatçı q3", state.pending.first().artist)
    }

    @Test
    fun `paralel indirmede ikinci RUNNING sırada sayılmaz`() {
        val state = listOf(
            task("r1", DownloadStatus.RUNNING, 30),
            task("r2", DownloadStatus.RUNNING, 55),
            task("r3", DownloadStatus.RUNNING, 80),
        ).toQueueState()
        assertTrue(state.isActive)
        assertEquals("Şarkı r1", state.currentTitle)
        assertEquals(0, state.pending.size)
    }

    @Test
    fun `hiç RUNNING yokken QUEUED görevler bekleyen olarak görünür`() {
        val state = listOf(task("q1", DownloadStatus.QUEUED), task("q2", DownloadStatus.QUEUED)).toQueueState()
        assertTrue(state.isActive)
        assertNull(state.currentTitle)
        assertEquals(2, state.pending.size)
        assertEquals(0, state.currentProgress)
    }

    // --- A6 (rev9) — auto-prune ve aktif görev sayacı kontratları ---

    @Test
    fun `prune idle kuyrukta tüm terminal görevleri düşürür`() {
        val pruned = listOf(
            task("a", DownloadStatus.COMPLETED, 100),
            task("b", DownloadStatus.FAILED),
            task("c", DownloadStatus.CANCELLED),
        ).pruneTerminalIfIdle()
        assertTrue(pruned.isEmpty())
    }

    @Test
    fun `prune aktif görev varken listeye dokunmaz`() {
        val list = listOf(
            task("done", DownloadStatus.COMPLETED, 100),
            task("r1", DownloadStatus.RUNNING, 40),
        )
        assertEquals(list, list.pruneTerminalIfIdle())
    }

    @Test
    fun `prune aktif görev varken terminal birikmiş listeyi de korur`() {
        val list = listOf(
            task("a", DownloadStatus.COMPLETED, 100),
            task("b", DownloadStatus.CANCELLED),
            task("c", DownloadStatus.COMPLETED, 100),
            task("q1", DownloadStatus.QUEUED),
        )
        assertEquals(list, list.pruneTerminalIfIdle())
    }

    @Test
    fun `prune boş listeyi boş döndürür`() {
        assertTrue(emptyList<DownloadTask>().pruneTerminalIfIdle().isEmpty())
    }

    @Test
    fun `aktif görev sayacı yalnız QUEUED ve RUNNING görevleri sayar`() {
        val count = listOf(
            task("a", DownloadStatus.COMPLETED, 100),
            task("b", DownloadStatus.FAILED),
            task("c", DownloadStatus.CANCELLED),
            task("r1", DownloadStatus.RUNNING, 10),
            task("q1", DownloadStatus.QUEUED),
            task("q2", DownloadStatus.QUEUED),
        ).activeTaskCount()
        assertEquals(3, count)
    }

    @Test
    fun `aktif görev sayacı terminal kuyrukta sıfırdır`() {
        val count = listOf(
            task("a", DownloadStatus.COMPLETED, 100),
            task("b", DownloadStatus.CANCELLED),
        ).activeTaskCount()
        assertEquals(0, count)
    }

    // --- A9 (rev10) — restore köken yönlendirme kontratları ---

    @Test
    fun `restore kararı Hi-Fi kaydı varken diğer önceliklere bakmadan HIFI hattıdır`() {
        // CACHE kökenli olsa bile Hi-Fi restore kaydı önceliklidir — orijinal
        // Hi-Fi hattı birebir kurulur (Görev J sözleşmesi korunur).
        val route = restoreRouteFor(
            PendingDownload("x", "Şarkı x", origin = DownloadOrigin.CACHE),
            hasHifiRecord = true,
        )
        assertEquals(RestoreRoute.HIFI, route)
    }

    @Test
    fun `restore kararı cache kökenli görevde CACHE hattıdır`() {
        // A9: cache hattından kesilen görev AĞ hattına dönerse cache ısınmışken
        // bile yeniden ağ indirilirdi — karar CACHE olmalı.
        val route = restoreRouteFor(
            PendingDownload("x", "Şarkı x", origin = DownloadOrigin.CACHE),
            hasHifiRecord = false,
        )
        assertEquals(RestoreRoute.CACHE, route)
    }

    @Test
    fun `restore kararı ağ kökenli görevde NETWORK hattıdır`() {
        val route = restoreRouteFor(
            PendingDownload("x", "Şarkı x", origin = DownloadOrigin.NETWORK),
            hasHifiRecord = false,
        )
        assertEquals(RestoreRoute.NETWORK, route)
    }

    @Test
    fun `PendingDownload kökeni belirtilmezse NETWORK varsayılanıdır`() {
        // origin'siz kurucu kullanan eski çağıranlar (toQueueState vb.) ağ hattı
        // varsayımıyla uyumludur — davranış değişikliği yok.
        assertEquals(DownloadOrigin.NETWORK, PendingDownload("x", "Şarkı x").origin)
        assertEquals(DownloadOrigin.NETWORK, PendingDownload("x", "Şarkı x", "Sanatçı").origin)
    }
}
