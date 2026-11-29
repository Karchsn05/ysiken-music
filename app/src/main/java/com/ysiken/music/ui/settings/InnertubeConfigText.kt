package com.ysiken.music.ui.settings

import com.ysiken.music.core.network.config.ConfigTier
import com.ysiken.music.core.network.config.InnertubeConfigResolution

/**
 * Faz 4a — Ayarlar ekranındaki Innertube satırının SAF metin eşlemesi.
 *
 * Kullanıcıya hangi kademenin kazandığını (`tier`) ve kaynağı (`source`)
 * kısa biçimde gösterir. Compose/Android bağımlılığı yoktur.
 */
internal fun innertubeTierLabel(tier: ConfigTier): String = when (tier) {
    ConfigTier.REMOTE_CDN -> "CDN"
    ConfigTier.DISK_LKG -> "Disk önbelleği"
    ConfigTier.BASELINE_ASSET -> "APK içi temel"
    ConfigTier.NONE -> "Yok"
}

internal fun innertubeConfigSubtitle(resolution: InnertubeConfigResolution?): String =
    if (resolution == null) {
        "Henüz yüklenmedi • Yenile ile getir"
    } else {
        "Kaynak: ${resolution.source} • Kademe: ${innertubeTierLabel(resolution.tier)}"
    }
