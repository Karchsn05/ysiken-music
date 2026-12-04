package com.ysiken.music.domain.model

/**
 * WP-23: Hi-Fi kaynak ve format filtreleri domain katmanında tanımlıdır.
 * UI paketi bunları typealias ile yeniden dışa aktarır; data/domain artık
 * `ui.hifi` paketine bağımlı değildir.
 */
enum class HiFiSource(val displayName: String, val subtitle: String, val badge: String) {
    ARCHIVE("Archive.org", "Internet Archive · CC ve canlı konser kayıtları", "FLAC"),
    VK("VKontakte", "VK Topluluk · MP3 ve FLAC dokümanları", "MP3/FLAC"),
}

enum class AudioFormatFilter(val displayName: String, val badge: String, val extension: String?) {
    ALL("Tüm Kaliteler", "Tümü", null),
    FLAC("FLAC (Kayıpsız)", "FLAC", "flac"),
    MP3_320("MP3", "MP3", "mp3"),
    WAV("WAV (Ham Ses)", "WAV", "wav"),
}
