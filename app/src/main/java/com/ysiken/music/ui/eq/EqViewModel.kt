package com.ysiken.music.ui.eq

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.player.audio.EqPresetIds
import com.ysiken.music.core.player.audio.EqPresets
import com.ysiken.music.core.player.audio.EqSettings
import com.ysiken.music.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class EqViewModel @Inject constructor(
    private val repository: SettingsRepository,
) : ViewModel() {

    val eq: StateFlow<EqSettings> = repository.settings
        .map { it.eq }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            repository.settings.value.eq,
        )

    fun setEnabled(enabled: Boolean) {
        repository.updateEq({ it.copy(enabled = enabled) }, immediate = true)
    }

    fun setBandGain(index: Int, gainDb: Float) {
        repository.updateEq({
            val updatedGains = it.bandGainsDb.toMutableList()
            if (index in updatedGains.indices) {
                updatedGains[index] = gainDb
            }
            it.copy(
                bandGainsDb = updatedGains,
                presetId = EqPresetIds.CUSTOM,
            )
        })
    }

    fun selectPreset(id: String) {
        val preset = EqPresets.byId(id) ?: return
        repository.updateEq({
            it.copy(presetId = id, bandGainsDb = preset.gainsDb)
        }, immediate = true)
    }

    fun setPreamp(db: Float) {
        repository.updateEq({ it.copy(preampDb = db) })
    }

    fun reset() {
        repository.updateEq({ EqSettings(enabled = it.enabled) }, immediate = true)
    }

    override fun onCleared() {
        repository.flushEq()
        super.onCleared()
    }
}
