package com.ysiken.music.service

import android.Manifest
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.ysiken.music.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * GÖREV K — Bildirim panelindeki kontrol tuşu (mobil veri/lokasyon tuşları gibi).
 *
 * Davranış:
 *  - Tuş AÇIK (STATE_ACTIVE, renkli): baloncuk servisi yaşıyor.
 *  - Tuş KAPALI (STATE_INACTIVE): baloncuk yok.
 *  - Dokunuş: kapalıysa baloncuğu başlatır VE hemen tanıma başlatır
 *    (autoRecognize); açıksa baloncuğu kapatır (service öldürür, Ayarlar
 *    anahtarı da onDestroy'da kapanır).
 *
 * Durum kaynağı: [RecognitionSession.serviceRunning] (process-içi tekil; servis
 * onCreate/onDestroy'da yazar). Tuş her bağlanışında ve her dokunuşta tazelenir.
 *
 * REV9/G3 izin disiplini: tuş tıklaması her koşulda ÇÖKMEZ — FGS tipi
 * RecognitionBubbleService.startInForeground içinde RECORD_AUDIO granted
 * durumuna göre seçilir (izin yoksa yalnız specialUse ile yüzer). mic izni
 * yokken otomatik tanıma ÇAĞRILMAZ (bilinen-sonuçlu istek israfı); bunun
 * yerine baloncuk boşta yüzer + tuş kısa bir uyarı gösterir — kullanıcı
 * simgeye dokunduğunda "Mikrofon izni yok" rozeti akışı bilgilendirir.
 */
@AndroidEntryPoint
class RecognitionTileService : TileService() {

    @Inject lateinit var session: RecognitionSession

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onStopListening() {
        refreshTile()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val running = session.serviceRunning.value
        if (running) {
            RecognitionBubbleService.stop(applicationContext)
            session.serviceRunning.value = false // iyimser: onDestroy ile zaten kapanır
        } else {
            // REV9/G3: mic izni yoksa autoRecognize=false — servis izinsiz
            // specialUse tipiyle güvenle yüzer, tanıma isteği yapılmaz.
            val micGranted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            session.serviceRunning.value = true // iyimser: onCreate onaylar
            RecognitionBubbleService.start(applicationContext, autoRecognize = micGranted)
            if (!micGranted) {
                Toast.makeText(applicationContext, R.string.overlay_error_mic, Toast.LENGTH_SHORT)
                    .show()
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = session.serviceRunning.value
        tile.state = if (active) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
