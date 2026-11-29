package com.ysiken.music.ui.settings

import com.ysiken.music.data.updater.AppUpdateInfo
import com.ysiken.music.data.updater.UpdateUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-3 — Play/self-update UI eşlemesinin saf yardımcı testleri.
 * Play kurulumunda güncelleme satırı ağ çağrısı YAPMAMALI ve otomatik
 * kontrol anahtarı devre dışı olmalıdır.
 */
class UpdateSectionStateTest {

    private fun updateInfo(latestVersion: String = "2.0.0") = AppUpdateInfo(
        currentVersion = "1.0.0",
        latestVersion = latestVersion,
        releaseTitle = "v$latestVersion",
        changelog = "",
        releaseUrl = "https://example.invalid/release",
        downloadUrl = "https://example.invalid/app.apk",
        assetName = "app.apk",
        assetSize = 1L,
        isNewer = true,
        isPrerelease = false,
    )

    @Test
    fun `play managed build disables auto check and never checks on click`() {
        val ui = updateSectionUi(
            isPlayManaged = true,
            updateState = UpdateUiState.Idle,
        )

        assertEquals(UpdateSource.PLAY_MANAGED, ui.source)
        assertFalse(ui.autoCheckSwitchEnabled)
        assertFalse(ui.performsUpdateCheckOnClick)
        assertEquals("Play Store üzerinden güncellenir", ui.versionSubtitle)
    }

    @Test
    fun `play managed subtitle ignores transient update state`() {
        val ui = updateSectionUi(
            isPlayManaged = true,
            updateState = UpdateUiState.Error("ağ hatası"),
        )

        assertEquals("Play Store üzerinden güncellenir", ui.versionSubtitle)
        assertFalse(ui.performsUpdateCheckOnClick)
    }

    @Test
    fun `self update build keeps auto check and click check`() {
        val ui = updateSectionUi(
            isPlayManaged = false,
            updateState = UpdateUiState.Idle,
        )

        assertEquals(UpdateSource.SELF_UPDATE, ui.source)
        assertTrue(ui.autoCheckSwitchEnabled)
        assertTrue(ui.performsUpdateCheckOnClick)
        assertEquals("GitHub Releases üzerinden denetle", ui.versionSubtitle)
    }

    @Test
    fun `self update subtitle maps update states`() {
        assertEquals(
            "GitHub Releases üzerinden denetleniyor...",
            updateSectionUi(false, UpdateUiState.Checking).versionSubtitle,
        )
        assertEquals(
            "En son sürümdesiniz • Yeniden denetle",
            updateSectionUi(false, UpdateUiState.UpToDate("1.0.0", 0L)).versionSubtitle,
        )
        assertEquals(
            "Yeni sürüm yayında: v2.0.0 (Dokun ve kur)",
            updateSectionUi(false, UpdateUiState.Available(updateInfo())).versionSubtitle,
        )
        assertEquals(
            "Güncelleme indiriliyor: %42",
            updateSectionUi(false, UpdateUiState.Downloading(42)).versionSubtitle,
        )
        assertEquals(
            "ağ hatası • Tekrar dene",
            updateSectionUi(false, UpdateUiState.Error("ağ hatası")).versionSubtitle,
        )
    }
}
