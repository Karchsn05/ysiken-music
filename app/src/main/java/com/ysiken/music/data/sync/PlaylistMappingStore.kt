package com.ysiken.music.data.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube çalma listesi kimliği → yerel Room çalma listesi kimliği eşlemesi.
 *
 * Room v11 şeması BOZULMAZ: eşleme yeni bir tablo/migration yerine
 * SharedPreferences'ta tutulur. Bu sayede aynı YouTube listesi tekrar
 * eşitlendiğinde yerelde kopya liste oluşmaz.
 */
interface PlaylistMappingStore {
    fun localIdFor(remotePlaylistId: String): Long?

    fun bind(remotePlaylistId: String, localId: Long)
}

@Singleton
class SharedPreferencesPlaylistMappingStore @Inject constructor(
    @ApplicationContext context: Context,
) : PlaylistMappingStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun localIdFor(remotePlaylistId: String): Long? {
        if (remotePlaylistId.isBlank()) return null
        val id = prefs.getLong(key(remotePlaylistId), -1L)
        return id.takeIf { it > 0L }
    }

    override fun bind(remotePlaylistId: String, localId: Long) {
        if (remotePlaylistId.isBlank() || localId <= 0L) return
        prefs.edit().putLong(key(remotePlaylistId), localId).apply()
    }

    private fun key(remotePlaylistId: String): String = "playlist_$remotePlaylistId"

    private companion object {
        const val PREFS_NAME = "ysiken_youtube_sync"
    }
}
