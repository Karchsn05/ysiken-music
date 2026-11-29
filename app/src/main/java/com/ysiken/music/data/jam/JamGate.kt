package com.ysiken.music.data.jam

import com.ysiken.music.domain.model.Song

/**
 * Misafir oynatma kilidi: Jam misafiri yalnız host'un yansıttığını dinler —
 * kendi başına şarkı AÇAMAZ ("biri hostken diğeri şarkı açamayacak" kuralı).
 * PlayerConnection.play() bunu okur; JamController aynalama sırasında geçici
 * olarak kapalı bırakır (Hilt döngüsünü kırmak için ayrı singleton).
 */
object JamGate {
    @Volatile var guestLock: Boolean = false
    @Volatile var onGuestSongAttempt: ((Song) -> Unit)? = null

    /** Ev Sahibi milisaniyelik senkronize kontrol kancaları. */
    @Volatile var isHost: Boolean = false
    @Volatile var hasGuest: Boolean = false
    @Volatile var onHostPlay: ((songs: List<Song>, startIndex: Int) -> Boolean)? = null
    @Volatile var onHostTogglePlayPause: (() -> Boolean)? = null
    @Volatile var onHostSeek: ((positionMs: Long) -> Boolean)? = null
    @Volatile var onHostNext: (() -> Boolean)? = null
    @Volatile var onHostPrevious: ((force: Boolean) -> Boolean)? = null
    @Volatile var onHostAutoTransition: (() -> Unit)? = null
}
