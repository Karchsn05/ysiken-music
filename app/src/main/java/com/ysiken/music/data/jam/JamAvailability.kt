package com.ysiken.music.data.jam

/**
 * v1.0.3 güvenlik kill-switch'i.
 *
 * Jam v1 protokolü (public broker + oda kodu = komut token'ı + şifresiz
 * retained kitaplık) güvenlik açıkları nedeniyle v1.0.3'te devre dışıdır.
 * v2 protokolü (HKDF + AEAD + Ed25519 host imzası) hazır olana kadar bu
 * bayrak üretimde `false` kalır; birim testleri bayrağı açıkça açar.
 */
object JamAvailability {
    @Volatile
    var enabled: Boolean = false

    fun isEnabled(): Boolean = enabled
}
