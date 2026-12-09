package com.ysiken.music.ui.settings

import com.ysiken.music.data.backup.BackupInfo
import com.ysiken.music.data.backup.RestoreOutcome
import com.ysiken.music.testutil.ProjectPaths
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Veri yedeği — SAF sonuç → mesaj/yeniden başlatma eşlemesi ve ekranın
 * SAF + onay kapısı bağları. Karar fonksiyonları Android sınıfı
 * gerektirmez; ağır UI testi yoktur.
 */
class BackupDecisionTest {

    @Test
    fun `disari aktar basarisi dosya adini tasir yeniden baslatma istemez`() {
        val decision = exportResultDecision(
            Result.success(
                BackupInfo(
                    fileName = "ysiken-backup-20261209-1200.zip",
                    createdAtMs = 1_700_000_000_000L,
                    schemaVersion = 3,
                    sizeBytes = 42_000L,
                ),
            ),
        )

        assertEquals(BackupMessageKind.ExportSuccess, decision.kind)
        assertEquals("ysiken-backup-20261209-1200.zip", decision.detail)
        assertFalse(decision.requiresRestart)
    }

    @Test
    fun `disari aktar hatasi genel hata mesajina duser yeniden baslatma yok`() {
        val decision = exportResultDecision(
            Result.failure(IllegalStateException("disk dolu")),
        )

        assertEquals(BackupMessageKind.Failure, decision.kind)
        assertEquals("disk dolu", decision.detail)
        assertFalse(decision.requiresRestart)
    }

    @Test
    fun `geri yukleme basarisi yeniden baslatma gereksinimini aynen tasir`() {
        val restart = restoreResultDecision(
            Result.success(RestoreOutcome.Success(schemaVersion = 3, requiresRestart = true)),
        )
        val noRestart = restoreResultDecision(
            Result.success(RestoreOutcome.Success(schemaVersion = 3, requiresRestart = false)),
        )

        assertEquals(BackupMessageKind.RestoreSuccess, restart.kind)
        assertTrue(restart.requiresRestart)
        assertEquals(BackupMessageKind.RestoreSuccess, noRestart.kind)
        assertFalse(noRestart.requiresRestart)
    }

    @Test
    fun `reddedilen yedek gerekceyi tasir yeniden baslatma istemez`() {
        val decision = restoreResultDecision(
            Result.success(RestoreOutcome.Rejected(reason = "Yedek surumu desteklenmiyor")),
        )

        assertEquals(BackupMessageKind.RestoreRejected, decision.kind)
        assertEquals("Yedek surumu desteklenmiyor", decision.detail)
        assertFalse(decision.requiresRestart)
    }

    @Test
    fun `geri yukleme hatasi genel hata mesajidir yeniden baslatma yok`() {
        val decision = restoreResultDecision(
            Result.failure(IllegalArgumentException("bozuk zip")),
        )

        assertEquals(BackupMessageKind.Failure, decision.kind)
        assertEquals("bozuk zip", decision.detail)
        assertFalse(decision.requiresRestart)
    }

    @Test
    fun `onerilen dosya adi zip on eki ve dakika bicimini tasir`() {
        val calendar = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 9, 12, 30, 0)
        }

        assertEquals(
            "ysiken-backup-20261209-1230.zip",
            suggestedBackupFileName(calendar.time),
        )
    }

    @Test
    fun `ekran SAF secicileri ve onay kapisini baglar`() {
        val screen = readMainSource(
            "src/main/java/com/ysiken/music/ui/settings/SettingsScreen.kt",
        )

        assertTrue(screen.contains("ActivityResultContracts.CreateDocument(\"application/zip\")"))
        assertTrue(screen.contains("ActivityResultContracts.OpenDocument()"))
        assertTrue(screen.contains("viewModel.requestRestoreConfirmation(uri)"))
        assertTrue(screen.contains("R.string.backup_restore_confirm_body"))
        assertTrue(screen.contains("viewModel::confirmRestore"))
        assertTrue(screen.contains("enabled = !backupInProgress"))
        assertTrue(screen.contains("Intent.makeRestartActivityTask(component)"))
        assertTrue(screen.contains("exitProcess(0)"))

        val viewModel = readMainSource(
            "src/main/java/com/ysiken/music/ui/settings/SettingsViewModel.kt",
        )
        val confirmBodyIndex = viewModel.indexOf("fun confirmRestore()")
        val importIndex = viewModel.indexOf("backupRepository.importDatabase(uri)")
        assertTrue("ViewModel confirmRestore içinde import çağırmalı", confirmBodyIndex >= 0)
        assertTrue("importDatabase çağrısı bulunmalı", importIndex >= 0)
        assertTrue("import onay fonksiyonundan sonra gelmeli", confirmBodyIndex < importIndex)
        assertTrue(viewModel.contains("backupRepository.exportDatabase(uri)"))
    }

    @Test
    fun `string kaynaklari yikici onay metnini yazar`() {
        val strings = readMainSource("src/main/res/values/strings.xml")
            .replace("\\'", "'")

        assertTrue(strings.contains("name=\"backup_section_title\">Veri Yedeği"))
        assertTrue(strings.contains("DEĞİŞTİRİLECEK ve uygulama yeniden başlatılacak"))
        assertTrue(strings.contains("name=\"backup_export_title\">Veritabanını dışa aktar"))
        assertTrue(strings.contains("name=\"backup_restore_title\">Yedeği geri yükle"))
    }

    private fun readMainSource(relativeFromApp: String): String {
        val file: File = ProjectPaths.appFile(relativeFromApp)
        assertTrue("Kaynak bulunamadı: ${file.path}", file.isFile)
        return file.readText()
    }
}
