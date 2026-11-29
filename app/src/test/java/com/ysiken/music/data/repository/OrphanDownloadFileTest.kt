package com.ysiken.music.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * REV9 A2 — ters-reconcile (disk→DB) SAF karar testleri.
 *
 * [isOrphanDownloadFile] LibraryRepositoryImpl.reconcileDownloads'ın yeni ikinci
 * yönünü karar verir: musicDir'deki dosyalardan (1) hiçbir songs.filePath'ının
 * referans etmediği VE (2) lastModified ≥ 24 saat eski olanlar yetim indirme
 * artığıdır (cancel-during-tag / Hi-Fi "(n)" kopyaları / süreç ölümü) ve silinir.
 * Yaş eşiği in-flight indirmeleri (merge bitmiş, addDownloaded henüz çalışmamış
 * dosya) ve taze kopyaları korur.
 */
class OrphanDownloadFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val nowMs: Long = System.currentTimeMillis()
    private val minAgeMs = ORPHAN_MIN_AGE_MS

    @Test
    fun `referans edilen dosya yetim değildir`() {
        val file = tmp.newFile("Artist - Title.m4a")
        file.setLastModified(nowMs - minAgeMs - 1) // eski AMA referanslı

        assertFalse(isOrphanDownloadFile(file, referencedPaths = setOf(file.absolutePath), nowMs))
    }

    @Test
    fun `taze referanssız dosya korunur - in-flight indirme`() {
        val file = tmp.newFile("Artist - Title.m4a")
        file.setLastModified(nowMs - 1_000) // 1 sn önce yazılmış (merge bitmiş, register edilmemiş olabilir)

        assertFalse(isOrphanDownloadFile(file, referencedPaths = emptySet(), nowMs))
    }

    @Test
    fun `referanssız ve eski dosya yetimdir`() {
        val file = tmp.newFile("Artist - Title (2).m4a")
        file.setLastModified(nowMs - minAgeMs - 60_000) // 24 saat + 1 dk

        assertTrue(isOrphanDownloadFile(file, referencedPaths = emptySet(), nowMs))
    }

    @Test
    fun `tam 24 saat sınırında dosya yetim sayılır`() {
        val file = tmp.newFile("Artist - Title.m4a")
        file.setLastModified(nowMs - minAgeMs) // age == 24h (eşik dahil)

        assertTrue(isOrphanDownloadFile(file, referencedPaths = emptySet(), nowMs))
    }

    @Test
    fun `dizinler yetim sayılmaz`() {
        val dir = tmp.newFolder("songs") // listFiles() dizinleri de döndürür; karar dosya ister

        assertFalse(isOrphanDownloadFile(dir, referencedPaths = emptySet(), nowMs))
    }
}
