package com.ysiken.music.core.network.potoken

/** PoToken üreticisi sözleşmesi (BotGuard minter ileride bunu uygular). */
fun interface PoTokenProvider {
    /** Verilen video için token; üretilemezse null. */
    suspend fun poToken(videoId: String?): String?
}

/** Token üretimi yok: varsayılan; istemci davranışı değişmez. */
object NoopPoTokenProvider : PoTokenProvider {
    override suspend fun poToken(videoId: String?): String? = null
}
