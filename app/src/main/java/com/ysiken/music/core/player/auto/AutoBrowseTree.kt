package com.ysiken.music.core.player.auto

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.ysiken.music.core.database.SongEntity

/**
 * Android Auto / medya tarayıcı browse ağacı kimlikleri ve öğe kurucuları.
 *
 * Saf fonksiyonlar: [MediaItem] media3-common'dan geldiği için birim testte
 * (Robolectric) olduğu gibi kullanılabilir. Şarkı öğeleri `mediaId = videoId`
 * taşır; oynatma URI'si servis tarafında mevcut `buildMediaItem` hattından
 * üretilir (bkz. PlaybackService — Auto kökenli URI'siz öğeler zarflanır).
 */
object AutoBrowseTree {
    const val ROOT_ID = "root"
    const val FAVORITES_ID = "favorites"
    const val DOWNLOADS_ID = "downloads"
    const val PLAYLISTS_ID = "playlists"
    const val HISTORY_ID = "history"
    const val PLAYLIST_PREFIX = "playlist:"

    fun playlistMediaId(id: Long): String = "$PLAYLIST_PREFIX$id"

    /** `playlist:<id>` biçimini çözer; önek yoksa veya sayı değilse null döner. */
    fun playlistIdOf(mediaId: String): Long? =
        if (mediaId.startsWith(PLAYLIST_PREFIX)) {
            mediaId.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
        } else {
            null
        }
}

/** Şarkıyı Auto'da çalınabilir (browsable olmayan) öğe olarak sunar. */
internal fun songToAutoMediaItem(entity: SongEntity): MediaItem =
    MediaItem.Builder()
        .setMediaId(entity.videoId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(entity.title)
                .setArtist(entity.artist)
                .setArtworkUri(
                    entity.thumbnail.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                )
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build(),
        )
        .build()

/** Kategori klasörü: gezilebilir, çalınamaz. */
internal fun categoryMediaItem(id: String, title: String): MediaItem =
    MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsPlayable(false)
                .setIsBrowsable(true)
                .build(),
        )
        .build()
