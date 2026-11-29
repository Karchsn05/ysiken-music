package com.ysiken.music.data.updater

/**
 * GitHub güncelleme denetimi için kaynak depo yapılandırması.
 *
 * TEK KAYNAK: Yayın deposunun sahibi/adı değiştiğinde YALNIZCA aşağıdaki
 * [GITHUB_OWNER] ve [GITHUB_REPO] sabitleri güncellenir. GitHub Releases
 * API'si (APK denetimi/indirme) ve jsDelivr/raw CDN üzerinden sunulan
 * Innertube config URL'leri (`RemoteConfigSources`) bu değerlerden türetilir;
 * başka bir dosyada depo adı tekrarlanmamalıdır.
 */
object UpdateConfig {
    const val GITHUB_OWNER = "Karchsn05"
    const val GITHUB_REPO = "ysiken-music"

    /**
     * Faz 4a — Innertube remote config'in yayınlandığı dal ve yol.
     *
     * Aynı depo iki iş için kullanılır: GitHub Releases (APK) + statik
     * konfigürasyon dosyası. Dosya CDN üzerinden sunulur:
     *  - jsDelivr:    https://cdn.jsdelivr.net/gh/{owner}/{repo}@{branch}/{path}
     *  - raw GitHub:  https://raw.githubusercontent.com/{owner}/{repo}/{branch}/{path}
     *
     * GitHub Releases API'si rate-limit'e takıldığı için config ASLA API'den
     * okunmaz (Errata E3).
     */
    const val CONFIG_BRANCH = "main"
    const val INNERTUBE_CONFIG_PATH = "config/innertube.json"
}
