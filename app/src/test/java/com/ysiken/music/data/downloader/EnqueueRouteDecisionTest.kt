package com.ysiken.music.data.downloader

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * REV11 D — indirme görevi öncesi hat kararı sözleşmesi ([enqueueRouteFor]).
 *
 * Tek gövde [DownloadEngine.enqueuePreferringCache]: TÜM indirme tetikleyicileri
 * (tekil İndir / playlist oto-indirme / toplu seçim / satır + kuyruk
 * indirmeleri — hepsi DownloadService üzerinden) bu karardan geçer.
 * Tam cache → CACHE hattı (enqueueFromCache — "Kalıcı Kaydet" deseni,
 * CacheDataSource okuması, AĞ IO YOK, A9 DownloadOrigin.CACHE ile uyumlu);
 * kısmi/eksik cache → NETWORK hattı (turbo paralel segment).
 */
class EnqueueRouteDecisionTest {

    @Test
    fun `1 tam cache CACHE hattına yönlendirir - ağ indirmesi başlamaz`() {
        assertEquals(EnqueueRoute.CACHE, enqueueRouteFor(fullyCached = true))
    }

    @Test
    fun `2 kısmi veya eksik cache NETWORK hattına düşer`() {
        assertEquals(EnqueueRoute.NETWORK, enqueueRouteFor(fullyCached = false))
    }

    @Test
    fun `3 CACHE hattı A9 DownloadOrigin ile uyumlu - restore sözleşmesi bozulmaz`() {
        // enqueueFromCache görevi taskOrigins'e DownloadOrigin.CACHE yazar;
        // kesilen cache görevi restorePending'de yine CACHE hattına döner
        // (A9 kararı — restoreRouteFor) — yeni rota bu sözleşmeyi değiştirmez.
        assertEquals(
            RestoreRoute.CACHE,
            restoreRouteFor(
                item = PendingDownload(videoId = "abcDefGhiJK", title = "Şarkı", origin = DownloadOrigin.CACHE),
                hasHifiRecord = false,
            ),
        )
        assertEquals(
            RestoreRoute.NETWORK,
            restoreRouteFor(
                item = PendingDownload(videoId = "abcDefGhiJK", title = "Şarkı", origin = DownloadOrigin.NETWORK),
                hasHifiRecord = false,
            ),
        )
    }
}
