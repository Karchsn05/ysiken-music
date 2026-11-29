package com.ysiken.music.data.repository

import com.ysiken.music.domain.repository.LibraryRepository
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV9 B2 — "İndirileni Sil" TEK kaynak sözleşme testleri.
 *
 * Eski durum: silme gövdesi 3 yerde, 2 varyanttaydı (AppViewModel.deleteDownload /
 * AppViewModel R2 hattı / LibraryViewModel.commitDelete) — kapak/thumb temizliği
 * yalnız üçüncüsündeydi; diğer yollar kapak dosyalarını yetim bırakıyordu.
 * Yeni sözleşme: tüm yollar [LibraryRepository.deleteDownloadedFiles]'ı çağırır
 * (ses + thumb + cover dosyaları Hepsi silinir).
 */
class DeleteDownloadedFilesContractTest {

    @Test
    fun `deleteDownloadedFiles tek kaynak LibraryRepository arayüzündedir`() {
        val m = LibraryRepository::class.java.methods.filter { it.name == "deleteDownloadedFiles" }
        assertTrue("LibraryRepository.deleteDownloadedFiles tanımlı olmalı", m.isNotEmpty())
        // suspend fun: (videoId, Continuation) parametreleriyle derlenir.
        assertNotNull(m.firstOrNull { it.parameterTypes.size == 2 })
    }

    @Test
    fun `downloadedSongsOnce K2 anahtar-eslesmesi icin arayuzdedir`() {
        // K2 köprüsü indirilen satırları DAO'dan çeker ve Kotlin'de normalize
        // anahtarı karşılaştırır (SQL'de normalize OLMAZ) — arayüz üyeliği şart.
        val m = LibraryRepository::class.java.methods.filter { it.name == "downloadedSongsOnce" }
        assertTrue(m.isNotEmpty())
    }

    @Test
    fun `LibraryRepositoryImpl tek kaynak govdesini uygular`() {
        val m = LibraryRepositoryImpl::class.java.methods.filter { it.name == "deleteDownloadedFiles" }
        assertTrue("LibraryRepositoryImpl.deleteDownloadedFiles uygulanmış olmalı", m.isNotEmpty())
    }
}
