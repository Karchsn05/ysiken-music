package com.ysiken.music.ui.settings

import com.ysiken.music.data.updater.UpdateUiState

/**
 * P1-3 — "Hakkında & Güncellemeler" bölümünün SAF UI eşlemesi.
 *
 * Play'den kurulan sürümlerde self-update kanalı kapalıdır
 * ([com.ysiken.music.data.updater.UpdateRepository.isSelfUpdateAllowed] == false):
 *  - sürüm satırı sabit bilgi metni gösterir,
 *  - tıklama AĞ ÇAĞRISI YAPMAZ (yalnız bilgi),
 *  - "Otomatik Güncelleme Kontrolü" anahtarı devre dışıdır.
 *
 * Compose/Android bağımlılığı YOKTUR; JVM birim testiyle doğrulanır.
 */
internal enum class UpdateSource {
    /** GitHub Releases üzerinden denetim/indirme serbest. */
    SELF_UPDATE,

    /** Play'den kuruldu: güncellemeyi Play Store yönetir. */
    PLAY_MANAGED,
}

internal data class UpdateSectionUi(
    val source: UpdateSource,
    /** "Otomatik Güncelleme Kontrolü" anahtarı kullanılabilir mi? Play'de false. */
    val autoCheckSwitchEnabled: Boolean,
    /** Sürüm satırının alt metni. Play'de sabittir; geçici denetim durumundan etkilenmez. */
    val versionSubtitle: String,
    /** true → tıklama GitHub denetimi yapar; false → yalnız bilgi verir (ağ çağrısı YOK). */
    val performsUpdateCheckOnClick: Boolean,
)

internal fun updateSectionUi(
    isPlayManaged: Boolean,
    updateState: UpdateUiState,
): UpdateSectionUi {
    if (isPlayManaged) {
        return UpdateSectionUi(
            source = UpdateSource.PLAY_MANAGED,
            autoCheckSwitchEnabled = false,
            versionSubtitle = "Play Store üzerinden güncellenir",
            performsUpdateCheckOnClick = false,
        )
    }
    return UpdateSectionUi(
        source = UpdateSource.SELF_UPDATE,
        autoCheckSwitchEnabled = true,
        versionSubtitle = selfUpdateSubtitle(updateState),
        performsUpdateCheckOnClick = true,
    )
}

private fun selfUpdateSubtitle(state: UpdateUiState): String = when (state) {
    is UpdateUiState.Checking -> "GitHub Releases üzerinden denetleniyor..."
    is UpdateUiState.UpToDate -> "En son sürümdesiniz • Yeniden denetle"
    is UpdateUiState.Available -> "Yeni sürüm yayında: v${state.updateInfo.latestVersion} (Dokun ve kur)"
    is UpdateUiState.Downloading -> "Güncelleme indiriliyor: %${state.progressPercent}"
    is UpdateUiState.Error -> "${state.message} • Tekrar dene"
    is UpdateUiState.Idle -> "GitHub Releases üzerinden denetle"
}
