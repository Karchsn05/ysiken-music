package com.ysiken.music.core.network.config

import com.ysiken.music.core.network.ClientContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Faz 4a — Dinamik istemci enjeksiyonu.
 *
 * `Clients` erişimcileri her çağrıda bu kayıt defterine bakar:
 *  - Kayıt defterinde (doğrulanmış, uzaktan gelen) bir override varsa o döner.
 *  - Yoksa APK içindeki statik baseline döner.
 *
 * Böylece remote config tamamen opsiyoneldir: indirme başarısız, çevrimdışı
 * veya belge geçersiz olsa bile istemci parametreleri her zaman mevcuttur.
 * Güncelleme atomiktir (`AtomicReference.set`), okuma kilitsizdir.
 */
object InnertubeClientRegistry {

    private val overrides = AtomicReference<Map<String, ClientContext>>(emptyMap())

    /** Doğrulanmış uzak istemcileri kurar. Boş harita = saf baseline. */
    fun install(contexts: Map<String, ClientContext>) {
        if (contexts.isEmpty()) {
            clear()
            return
        }
        overrides.set(java.util.Collections.unmodifiableMap(HashMap(contexts)))
    }

    fun resolve(key: String, baseline: ClientContext): ClientContext =
        overrides.get()[key] ?: baseline

    /** Şu an aktif olan override yuvaları (teşhis/test). */
    fun activeKeys(): Set<String> = overrides.get().keys

    fun clear() {
        overrides.set(emptyMap())
    }
}
