package com.ysiken.music.ui.settings

import com.ysiken.music.testutil.ProjectPaths
import com.ysiken.music.ui.search.SHAZAM_CONSENT_REQUIRED_MESSAGE
import com.ysiken.music.ui.search.ShazamRecognitionGate
import com.ysiken.music.ui.search.shazamRecognitionGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-06 — Shazam rıza UX'i: anahtar varsayılan kapalı; açma açık rıza
 * diyaloğu ister, rıza yoksa hiçbir tanıma yolu `recognize` çağırmaz.
 */
class ShazamConsentGateTest {

    @Test
    fun `acma istegi once riza diyalogunu ister kapatma dogrudan uygulanir`() {
        assertEquals(ShazamConsentToggle.ShowConsentDialog, shazamConsentToggle(enabled = true))
        assertEquals(ShazamConsentToggle.ApplyDisabled, shazamConsentToggle(enabled = false))
    }

    @Test
    fun `riza yoksa kapı tanımayı bloklar ve ayarlara yönlendirir`() {
        val gate = shazamRecognitionGate(consentGranted = false)

        assertTrue(gate is ShazamRecognitionGate.Blocked)
        val message = (gate as ShazamRecognitionGate.Blocked).message
        assertEquals(SHAZAM_CONSENT_REQUIRED_MESSAGE, message)
        assertTrue(message.contains("Ayarlar"))
        assertTrue(message.contains("Shazam"))
    }

    @Test
    fun `riza varsa kapı tanımaya izin verir`() {
        assertEquals(ShazamRecognitionGate.Allowed, shazamRecognitionGate(consentGranted = true))
    }

    @Test
    fun `arama ve baloncuk yolları rıza kapısından sonra recognize çağırır`() {
        val searchSource = readMainSource(
            "src/main/java/com/ysiken/music/ui/search/SearchViewModel.kt",
        )
        val gateIndex = searchSource.indexOf("shazamRecognitionGate(settingsRepository.settings.first().shazamConsent)")
        val recognizeIndex = searchSource.indexOf("recognitionManager.recognize(")
        assertTrue("SearchViewModel rıza kapısı bulunmalı", gateIndex >= 0)
        assertTrue("SearchViewModel recognize çağrısı bulunmalı", recognizeIndex >= 0)
        assertTrue(
            "Rıza kapısı recognize çağrısından ÖNCE gelmeli",
            gateIndex < recognizeIndex,
        )

        val serviceSource = readMainSource(
            "src/main/java/com/ysiken/music/service/RecognitionBubbleService.kt",
        )
        val serviceGateIndex = serviceSource.indexOf("!settingsRepository.settings.value.shazamConsent")
        val serviceRecognizeIndex = serviceSource.indexOf("recognitionManager.recognize(")
        assertTrue("RecognitionBubbleService rıza kapısı bulunmalı", serviceGateIndex >= 0)
        assertTrue("RecognitionBubbleService recognize çağrısı bulunmalı", serviceRecognizeIndex >= 0)
        assertTrue(
            "Servis rıza kapısı recognize çağrısından ÖNCE gelmeli",
            serviceGateIndex < serviceRecognizeIndex,
        )
        assertTrue(
            "Servis rıza mesajını string kaynağından okumalı",
            serviceSource.contains("R.string.shazam_consent_required"),
        )
    }

    @Test
    fun `ayarlar ekranı anahtarı ve kabul vazgec diyalogunu baglar`() {
        val screenSource = readMainSource(
            "src/main/java/com/ysiken/music/ui/settings/SettingsScreen.kt",
        )
        assertTrue(screenSource.contains("R.string.shazam_consent_title"))
        assertTrue(screenSource.contains("checked = settings.shazamConsent"))
        assertTrue(screenSource.contains("ShazamConsentToggle.ShowConsentDialog"))
        assertTrue(screenSource.contains("R.string.shazam_consent_dialog_body"))
        assertTrue(screenSource.contains("viewModel.setShazamConsent(true)"))
        assertTrue(screenSource.contains("viewModel.setShazamConsent(false)"))
        assertTrue(screenSource.contains("R.string.shazam_consent_accept"))
        assertTrue(screenSource.contains("R.string.shazam_consent_decline"))
    }

    @Test
    fun `string kaynakları parmak izi ve saat dilimini yazar konumu yazar`() {
        val strings = readMainSource("src/main/res/values/strings.xml")
            .replace("\\'", "'")

        assertTrue(strings.contains("amp.shazam.com"))
        assertTrue(strings.contains("parmak izin"))
        assertTrue(strings.contains("saat dilimin"))
        assertTrue(strings.contains("Konumun gönderilmez"))
        assertTrue(strings.contains("name=\"shazam_consent_accept\">Kabul et"))
        assertTrue(strings.contains("name=\"shazam_consent_decline\">Vazgeç"))
        assertTrue(
            "strings.xml rıza mesajı ViewModel kapı mesajıyla aynı olmalı",
            strings.contains(SHAZAM_CONSENT_REQUIRED_MESSAGE),
        )
    }

    private fun readMainSource(relativeFromApp: String): String {
        val file: File = ProjectPaths.appFile(relativeFromApp)
        assertTrue("Kaynak bulunamadı: ${file.path}", file.isFile)
        return file.readText()
    }
}
