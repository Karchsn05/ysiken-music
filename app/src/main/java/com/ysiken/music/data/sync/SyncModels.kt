package com.ysiken.music.data.sync

/**
 * Faz 5b — kullanıcının onayladığı eşitleme kapsamı.
 *
 * Varsayılan olarak üç alan da seçilidir; ancak bu nesne TEK BAŞINA eşitleme
 * BAŞLATMAZ. [com.ysiken.music.ui.settings.sync.SyncScopeDialog] üzerinden
 * kullanıcı onayı alınmadan [YouTubeSyncEngine.executeSync] çağrılmaz.
 */
data class SyncScope(
    val syncLikedSongs: Boolean = true,
    val syncArtists: Boolean = true,
    val syncPlaylists: Boolean = true,
) {
    val selectedCount: Int
        get() = (if (syncLikedSongs) 1 else 0) +
            (if (syncArtists) 1 else 0) +
            (if (syncPlaylists) 1 else 0)

    val hasSelection: Boolean get() = selectedCount > 0

    companion object {
        val ALL: SyncScope = SyncScope()
        val NONE: SyncScope = SyncScope(
            syncLikedSongs = false,
            syncArtists = false,
            syncPlaylists = false,
        )
    }
}

/**
 * Eşitleme sonucu — SettingsRepository'de kalıcılaştırılan alanlar buradan
 * türetilir. Sayaçlar yalnız EKLENEN/GÖNDERİLEN kayıtları ifade eder; yerel
 * veri silme diye bir işlem yoktur (fail-safe).
 */
data class SyncResult(
    val completedAtMillis: Long,
    val scope: SyncScope,
    val likedSongsImported: Int = 0,
    val likedSongsPushed: Int = 0,
    val artistsImported: Int = 0,
    val artistsPushed: Int = 0,
    val playlistsImported: Int = 0,
    val playlistSongsImported: Int = 0,
    val partial: Boolean = false,
    val skipped: Boolean = false,
    val errorMessage: String? = null,
    /** Bölüm bazlı, kullanıcıya gösterilebilir uyarılar (kısmi hata). */
    val warnings: List<String> = emptyList(),
) {
    /** Özet satırındaki "N şarkı" değeri (iki yönün toplamı). */
    val songsSynced: Int
        get() = likedSongsImported + likedSongsPushed + playlistSongsImported

    val playlistsSynced: Int get() = playlistsImported

    val artistsSynced: Int get() = artistsImported + artistsPushed

    val successful: Boolean get() = !skipped && errorMessage == null

    companion object {
        fun skipped(reason: String? = null): SyncResult = SyncResult(
            completedAtMillis = System.currentTimeMillis(),
            scope = SyncScope.NONE,
            skipped = true,
            errorMessage = reason,
        )
    }
}

/** API katmanının döndürdüğü uzak sanatçı kaydı (browseId = UC…). */
data class RemoteArtist(
    val artistId: String,
    val name: String,
    val thumbnail: String? = null,
)

/** API katmanının döndürdüğü uzak çalma listesi (şarkılarıyla birlikte). */
data class RemotePlaylist(
    val playlistId: String,
    val title: String,
    val thumbnail: String? = null,
    val songs: List<com.ysiken.music.domain.model.Song> = emptyList(),
)
