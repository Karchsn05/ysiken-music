package com.ysiken.music.data.importer

import com.ysiken.music.domain.model.Song

/** Platforms a playlist can be imported from. */
enum class ImportPlatform(val label: String) {
    YOUTUBE("YouTube"),
    SPOTIFY("Spotify"),
    DEEZER("Deezer"),
    APPLE_MUSIC("Apple Music"),
}

/** A track as described by the source platform, before YTM matching. */
data class ImportedTrack(
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long = 0,
)

/** Full track list pulled from the source platform. */
data class ImportedPlaylist(
    val platform: ImportPlatform,
    val name: String,
    val tracks: List<ImportedTrack>,
    /** Kısmi içe aktarma uyarısı (ör. sayfalama/servis sınırı);
     *  null → uyarı yok. Done durumuna taşınıp diyalogda gösterilir. */
    val notice: String? = null,
)

internal fun importTruncationNotice(platform: ImportPlatform): String = when (platform) {
    ImportPlatform.YOUTUBE ->
        "YouTube listesinin tamamı alınamadı; yalnızca yüklenebilen parçalar içe aktarıldı."
    ImportPlatform.SPOTIFY ->
        "Spotify girişsiz erişimde yalnızca ilk 100 parçayı paylaşıyor (2026 API kısıtı). " +
            "Listenin tamamı için listeyi YouTube Music'e aktarıp YouTube bağlantısıyla içe aktar."
    ImportPlatform.DEEZER ->
        "Deezer aktarım sınırına ulaşıldı; listenin geri kalanı içe aktarılmadı."
    ImportPlatform.APPLE_MUSIC ->
        "Apple Music listesinin tamamı alınamadı; yalnızca yüklenebilen parçalar içe aktarıldı."
}

/** A source track with the YTM song it was matched to (null = no confident match). */
data class TrackMatchResult(
    val imported: ImportedTrack,
    val song: Song?,
)

sealed interface ImportProgress {
    data object Idle : ImportProgress
    data class Detecting(val url: String) : ImportProgress
    /** FAZ 4 — YouTube continuation sayfalamasında canlı sayaç: [fetched] çekilen
     *  şarkı adedi (0 → henüz ilk sayfa gelmedi, eski metin kalır), [total]
     *  kaynak listenin bildirdiği toplam (bilinmiyorsa null → "N şarkı aktarılıyor…"). */
    data class Fetching(
        val platform: ImportPlatform,
        val fetched: Int = 0,
        val total: Int? = null,
    ) : ImportProgress
    data class Matching(
        val platform: ImportPlatform,
        val playlistName: String,
        val total: Int,
        val completed: Int,
        val matched: Int,
        val currentTitle: String,
    ) : ImportProgress {
        val fraction: Float get() = if (total == 0) 0f else completed.toFloat() / total
    }
    data class Saving(val playlistName: String, val matched: Int, val total: Int) : ImportProgress
    data class Done(
        val playlistId: Long,
        val playlistName: String,
        val platform: ImportPlatform,
        val matched: Int,
        val total: Int,
        val missing: List<String>,
        /** Kısmi liste uyarısı; null → kaynak liste tamamlandı. */
        val notice: String? = null,
    ) : ImportProgress {
        val failed: Int get() = total - matched
    }
    data class Error(val platform: ImportPlatform?, val message: String) : ImportProgress
}
