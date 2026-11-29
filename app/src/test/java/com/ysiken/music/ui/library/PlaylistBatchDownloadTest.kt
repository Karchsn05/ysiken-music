package com.ysiken.music.ui.library

import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görev P — playlist toplu indirme durumu türetme kontratı
 * ([isPlaylistBatchDownloading]; PlaylistDetail İndir tuşunun çember-çarpıya
 * dönüşme koşulu):
 *  1. Boş kuyruk / boş liste → sürmüyor.
 *  2. Playlistin videoId'si QUEUED veya RUNNING'de → sürüyor (tuş çember-çarpı).
 *  3. Yalnız COMPLETED/FAILED/CANCELLED → sürmüyor (durdurulmuş/biten indirme
 *     tuşu eski İndir formuna döner; indirilenlere dokunulmaz).
 *  4. Kuyruktaki görev playliste ait DEĞİLSE (başka kaynak tekil indirme) → sürmüyor.
 */
class PlaylistBatchDownloadTest {

    private val playlistIds = setOf("aaa", "bbb", "ccc")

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
    fun `boş kuyrukta toplu indirme sürmüyor`() {
        assertFalse(isPlaylistBatchDownloading(playlistIds, emptyList()))
    }

    @Test
    fun `boş playlistte toplu indirme sürmüyor`() {
        val tasks = listOf(task("aaa", DownloadStatus.RUNNING, 40))
        assertFalse(isPlaylistBatchDownloading(emptySet(), tasks))
    }

    @Test
    fun `playlist şarkısı kuyruktayken sürüyor`() {
        val tasks = listOf(
            task("xxx", DownloadStatus.RUNNING, 10), // başka kaynak — sayılmaz
            task("bbb", DownloadStatus.QUEUED),
        )
        assertTrue(isPlaylistBatchDownloading(playlistIds, tasks))
    }

    @Test
    fun `playlist şarkısı inerken sürüyor`() {
        val tasks = listOf(
            task("aaa", DownloadStatus.COMPLETED, 100),
            task("ccc", DownloadStatus.RUNNING, 55),
        )
        assertTrue(isPlaylistBatchDownloading(playlistIds, tasks))
    }

    @Test
    fun `yalnız tamamlanan veya iptal edilen görevler sürmüyor saydırır`() {
        val tasks = listOf(
            task("aaa", DownloadStatus.COMPLETED, 100),
            task("bbb", DownloadStatus.FAILED),
            task("ccc", DownloadStatus.CANCELLED),
        )
        // Durdurma sonrası tuş eski İndir formuna döner; indirilenler korunur.
        assertFalse(isPlaylistBatchDownloading(playlistIds, tasks))
    }

    @Test
    fun `başka kaynağın görevi playlisti etkilemez`() {
        val tasks = listOf(task("zzz", DownloadStatus.RUNNING, 80))
        assertFalse(isPlaylistBatchDownloading(playlistIds, tasks))
    }
}
