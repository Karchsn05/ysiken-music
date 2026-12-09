package com.ysiken.music.ui

import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** YT Music sanatçı filtresi (SearchFilter.ARTISTS) — arama parametresi. */
internal const val ARTIST_SEARCH_FILTER_PARAMS =
    "EgWKAQIgAWoSEAUQCRADEAoQBBAQEA4QFRAR"

/** Negatif sanatçı çözümlemesinin önbellek ömrü: 10 dk. */
internal const val ARTIST_BROWSE_ID_NEGATIVE_TTL_MS = 10 * 60 * 1000L

/**
 * Sanatçı adı → browseId bellek notu.
 *
 * Pozitif sonuç kalıcıdır (kimlik değişmez); NEGATİF sonuç TTL'lidir —
 * ağ/ayrıştırma geçici olarak boş döndüğünde her şarkı değişiminde aynı
 * hedef için tekrar tekrar ağ araması yapılmaz, TTL dolunca yeniden denenir.
 * [clockMs] enjekte edilebilir; birim testte sahte saat kullanılır.
 */
internal class ArtistBrowseIdMemo(
    private val negativeTtlMs: Long = ARTIST_BROWSE_ID_NEGATIVE_TTL_MS,
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val positives = ConcurrentHashMap<String, String>()
    private val negatives = ConcurrentHashMap<String, Long>()

    fun positive(key: String): String? = positives[key]

    /** Taze negatif var mı? Süresi dolmuş kayıt burada temizlenir. */
    fun hasFreshNegative(key: String): Boolean {
        val until = negatives[key] ?: return false
        if (clockMs() < until) return true
        negatives.remove(key, until)
        return false
    }

    fun recordPositive(key: String, browseId: String) {
        positives[key] = browseId
        negatives.remove(key)
    }

    fun recordNegative(key: String) {
        negatives[key] = clockMs() + negativeTtlMs
    }
}

/**
 * Sanatçı browseId çözümlemesinin ağ ayağı.
 *
 * Önceden genel arama fallback'i AYNI sorguyla `musicRepository.search`
 * çağrısını iki kez yapıyordu (eşleşme yoksa ilk sonuç için tekrar arama).
 * Burada ilk `search` yanıtı TEK kez alınır ve sanatçı listesi bir kez
 * düzleştirilir; ikinci ağ çağrısı YOK.
 */
internal suspend fun resolveArtistBrowseIdFromSearch(
    searchTarget: String,
    searchFiltered: suspend (query: String, params: String) -> Result<Shelf?>,
    search: suspend (query: String) -> Result<SearchResult>,
): String? {
    val fromFiltered = searchFiltered(searchTarget, ARTIST_SEARCH_FILTER_PARAMS)
        .onFailure { if (it is CancellationException) throw it } // WP-09 S1: Result içindeki iptal de yutulmaz
        .getOrNull()
        ?.artists
        ?.firstOrNull()
        ?.browseId
    if (!fromFiltered.isNullOrBlank()) return fromFiltered

    val artists: List<Artist> = search(searchTarget)
        .onFailure { if (it is CancellationException) throw it } // WP-09 S1: Result içindeki iptal de yutulmaz
        .getOrNull()
        ?.shelves
        ?.flatMap { it.artists }
        .orEmpty()
    if (artists.isEmpty()) return null

    return artists.firstOrNull { artist ->
        artist.name.trim().contains(searchTarget, ignoreCase = true) ||
            searchTarget.contains(artist.name.trim(), ignoreCase = true)
    }?.browseId ?: artists.first().browseId
}
