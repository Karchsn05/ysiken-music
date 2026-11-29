package com.ysiken.music.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.ysiken.music.data.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * E.19: Bildirim paneli (Quick Settings) "Çevrimdışı Mod" hızlı kontrol karosu.
 *
 * Dokunulduğunda [SettingsRepository.setOfflineMode] üzerinden Ysiken Çevrimdışı Mod'u
 * anında açıp kapatır ve karo durumunu (`STATE_ACTIVE` / `STATE_INACTIVE`) günceller.
 */
@AndroidEntryPoint
class OfflineModeTileService : TileService() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private var tileScope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        tileScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        tileScope = scope
        scope.launch {
            settingsRepository.settings.collect { settings ->
                syncTile(settings.offlineMode)
            }
        }
    }

    override fun onStopListening() {
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val nextOffline = !settingsRepository.settings.value.offlineMode
        settingsRepository.setOfflineMode(nextOffline)
        val offlineMode = settingsRepository.settings.value.offlineMode
        syncTile(offlineMode)
        Toast.makeText(
            applicationContext,
            if (offlineMode) "Ysiken: Çevrimdışı mod açıldı" else "Ysiken: Çevrimdışı mod kapatıldı",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun syncTile(isOffline: Boolean) {
        val tile = qsTile ?: return
        tile.label = getString(com.ysiken.music.R.string.tile_offline_label)
        tile.state = if (isOffline) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (isOffline) "Açık" else "Kapalı"
        }
        tile.updateTile()
    }
}
