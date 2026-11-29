package com.ysiken.music.ui.hifi

/**
 * 3-nokta menüsünden "Hi-Fi Versiyonunu Bul" köprüsü: arama sorgusu burada
 * taşınır, HiFiViewModel açılışta tüketip otomatik arar. (Navigation arg'ı
 * eklemek yerine hafif geçiş noktası.)
 */
object HiFiPending {
    @Volatile var query: String? = null

    fun consume(): String? {
        val q = query
        query = null
        return q?.takeIf { it.isNotBlank() }
    }
}
