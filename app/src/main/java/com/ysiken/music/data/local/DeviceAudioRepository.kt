package com.ysiken.music.data.local

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.os.Build
import androidx.core.content.ContextCompat
import com.ysiken.music.domain.model.Song
import com.ysiken.music.util.TurkishDiacriticNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

typealias LocalAudioRepository = DeviceAudioRepository

data class DeviceAudioRow(
    val id: Long,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val displayName: String?,
    val isMusic: Boolean,
    val albumId: Long? = null,
    val dateAddedSec: Long = 0L,
)

object DeviceAudioMediaId {
    private const val PREFIX = "device-audio:"

    fun encode(id: Long): String = "$PREFIX$id"

    fun decode(mediaId: String): Long? =
        mediaId.takeIf { it.startsWith(PREFIX) }
            ?.removePrefix(PREFIX)
            ?.toLongOrNull()

    fun contentUri(id: Long) =
        ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

internal fun mapDeviceAudioRows(
    rows: Iterable<DeviceAudioRow>,
    uriForId: (Long) -> String = { DeviceAudioMediaId.contentUri(it).toString() },
    albumArtUriForAlbumId: (Long) -> String = { "content://media/external/audio/albumart/$it" },
): List<Song> =
    rows.asSequence()
        .filter { it.isMusic && it.durationMs >= 15_000L && it.id >= 0L }
        .mapNotNull { row ->
            val title = row.title?.takeIf(String::isNotBlank)
                ?: row.displayName?.substringBeforeLast('.')?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val uri = uriForId(row.id)
            val thumbUri = row.albumId?.takeIf { it > 0 }?.let(albumArtUriForAlbumId).orEmpty()
            Song(
                videoId = DeviceAudioMediaId.encode(row.id),
                title = title,
                artist = row.artist?.takeIf { it.isNotBlank() && it != "<unknown>" }.orEmpty(),
                durationSec = row.durationMs / 1_000L,
                thumbnail = thumbUri,
                albumId = row.albumId?.takeIf { it > 0 }?.toString(),
                albumName = row.album?.takeIf(String::isNotBlank),
                localAudioUri = uri,
                dateAddedSec = row.dateAddedSec,
            )
        }
        .toList()

@Singleton
class DeviceAudioRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun hasReadPermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        permissionName(),
    ) == PackageManager.PERMISSION_GRANTED

    fun permissionName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }

    suspend fun queryTracks(searchQuery: String? = null): List<Song> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATE_ADDED,
        )
        val rows = mutableListOf<DeviceAudioRow>()
        val cursor = context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 15000",
            null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        ) ?: throw IllegalStateException("MediaStore returned no cursor")
        cursor.use {
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val musicColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_MUSIC)
            val albumIdColumn = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val dateAddedColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            while (cursor.moveToNext()) {
                rows += DeviceAudioRow(
                    id = cursor.getLong(idColumn),
                    title = cursor.getString(titleColumn),
                    artist = cursor.getString(artistColumn),
                    album = cursor.getString(albumColumn),
                    durationMs = cursor.getLong(durationColumn),
                    displayName = cursor.getString(nameColumn),
                    isMusic = cursor.getInt(musicColumn) != 0,
                    albumId = if (albumIdColumn >= 0 && !cursor.isNull(albumIdColumn)) cursor.getLong(albumIdColumn) else null,
                    dateAddedSec = if (dateAddedColumn >= 0 && !cursor.isNull(dateAddedColumn)) cursor.getLong(dateAddedColumn) else 0L,
                )
            }
        }
        val tracks = mapDeviceAudioRows(rows)
        if (!searchQuery.isNullOrBlank()) {
            filterTracks(tracks, searchQuery)
        } else {
            tracks
        }
    }

    /**
     * Filters a list of [Song] items using Turkish diacritic folding with Locale("tr", "TR").
     * Resolves Turkish dotted/dotless I/ı mismatch (e.g. "Işık", "Barış", "İsmail", "Gülşen")
     * across song title, artist, and album name.
     */
    fun filterTracks(
        tracks: List<Song>,
        query: String,
        locale: Locale = TurkishDiacriticNormalizer.TR_LOCALE,
    ): List<Song> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return tracks
        val normalizedQuery = TurkishDiacriticNormalizer.normalize(trimmed, locale)
        return tracks.filter { track ->
            TurkishDiacriticNormalizer.normalize(track.title, locale).contains(normalizedQuery) ||
                TurkishDiacriticNormalizer.normalize(track.artist, locale).contains(normalizedQuery) ||
                (track.albumName != null && TurkishDiacriticNormalizer.normalize(track.albumName, locale).contains(normalizedQuery))
        }
    }

    /**
     * Searches MediaStore tracks matching [query] after applying Turkish diacritic normalization.
     */
    suspend fun searchTracks(
        query: String,
        tracks: List<Song>? = null,
        locale: Locale = TurkishDiacriticNormalizer.TR_LOCALE,
    ): List<Song> = withContext(Dispatchers.IO) {
        val allTracks = tracks ?: queryTracks()
        filterTracks(allTracks, query, locale)
    }

    fun observeChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            observer,
        )
        trySend(Unit)
        awaitClose {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }
}
