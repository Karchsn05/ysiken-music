package com.ysiken.music.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Serializable
@Immutable
data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long = 0,
    val thumbnail: String = "",
    val thumbnailHigh: String? = null,
    val localThumbPath: String? = null,
    val localCoverPath: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val artistBrowseId: String? = null,
    val isVideo: Boolean = false,
    val playCount: Long = 0,
    val kind: String = "",   // "Şarkı" (resmi katalog) | "Video" | ""
    val localAudioUri: String? = null,
    val dateAddedSec: Long = 0L,
)

@Serializable
@Immutable
data class Album(
    val browseId: String,
    val title: String,
    val artist: String,
    val thumbnail: String,
    val year: String? = null,
)

@Serializable
@Immutable
data class Artist(
    val browseId: String,
    val name: String,
    val thumbnail: String,
)

@Serializable
@Immutable
data class PlaylistSummary(
    val playlistId: String,
    val title: String,
    val thumbnail: String,
    val count: Int? = null,
)

@Serializable
@Immutable
data class SearchResult(
    val shelves: List<Shelf>,
    val continuation: String? = null,
)

@Serializable
@Immutable
data class Shelf(
    val title: String,
    val songs: List<Song>,
    val albums: List<Album>,
    val artists: List<Artist>,
    val playlists: List<PlaylistSummary>,
    val filterParams: String? = null,
    val continuation: String? = null,
) {
    fun isEmpty() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()
}

@Serializable
@Immutable
data class StreamFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val bitrate: Int,
    val contentLength: Long = 0,
    val loudnessDb: Double? = null,
    val hasVideo: Boolean = false,
    /** Muxed/adaptive klip çözünürlüğü (örn. 720); ses formatlarında null. */
    val height: Int? = null,
    /** true = progressive (video+ses tek URL); false = adaptive video-only (merge gerekir). */
    val isMuxed: Boolean = false,
) {
    val isM4a: Boolean get() = mimeType.contains("mp4") && !hasVideo
}

@Immutable
sealed interface BrowseResult {
    @Immutable
    data class AlbumDetail(
        val album: Album,
        val songs: List<Song>,
        val continuation: String? = null,
    ) : BrowseResult

    @Immutable
    data class ArtistDetail(
        val artist: Artist,
        val songs: List<Song>,
        val albums: List<Album>,
        val continuation: String? = null,
    ) : BrowseResult

    @Immutable
    data class PlaylistDetail(
        val playlist: PlaylistSummary,
        val songs: List<Song>,
        val continuation: String? = null,
    ) : BrowseResult
}
