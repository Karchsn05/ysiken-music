package com.ysiken.music.data.sync

import android.util.Log
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.domain.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Faz 5b — YouTube Music ile SEÇİMLİ ve ÇİFT YÖNLÜ eşitleme motoru.
 *
 * ## Değişmez güvenlik kuralları
 * 1. **Onaysız çalışmaz.** Bu sınıfın `executeSync` metodunu çağıran tek yer
 *    Ayarlar ekranındaki [com.ysiken.music.ui.settings.sync.SyncScopeDialog]
 *    onayıdır. Oturum açılması / uygulama açılışı eşitlemeyi TETİKLEMEZ.
 * 2. **Silme yoktur.** İndirilenler, dinleme geçmişi ve yerel ses dosyaları
 *    bu motordan geçmez; hiçbir DAO silme metodu çağrılmaz. Uzak listelerden
 *    gelen şarkılar yalnız EKLENİR, mevcut satırların indirme/geçmiş alanları
 *    korunur.
 * 3. **Fail-safe.** Bölümlerden biri ağ hatası verirse diğerleri devam eder;
 *    o ana kadar yazılan yerel veri geri alınmaz/silinmez, sonuç `partial`
 *    olarak işaretlenir.
 * 4. **Arka plan.** Tüm iş `Dispatchers.IO` üzerinde çalışır; UI iş parçacığı
 *    bloklanmaz.
 */
@Singleton
class YouTubeSyncEngine @Inject constructor(
    private val api: YouTubeMusicApi,
    private val localStore: SyncLocalStore,
    private val playlistMappings: PlaylistMappingStore,
    private val sessionProvider: YouTubeSessionProvider,
) {

    suspend fun executeSync(scope: SyncScope): SyncResult = withContext(Dispatchers.IO) {
        if (!scope.hasSelection) {
            return@withContext SyncResult.skipped("Eşitleme kapsamı seçilmedi")
        }

        // Oturum yoksa ağa HİÇ çıkılmaz. Dialog yalnız giriş yapılmışken
        // açılır; bu kontrol yine de savunma katmanıdır.
        val session = try {
            sessionProvider.currentSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return@withContext fatal(error.message)
        }
        if (session == null || !session.isLoggedIn) {
            return@withContext fatal("YouTube Music oturumu bulunamadı")
        }

        val now = System.currentTimeMillis()
        val warnings = mutableListOf<String>()
        var partial = false

        var likedImported = 0
        var likedPushed = 0
        var likedSkipped = 0
        var artistsImported = 0
        var artistsPushed = 0
        var artistsSkipped = 0
        var playlistsImported = 0
        var playlistSongsImported = 0

        if (scope.syncLikedSongs) {
            runSection(
                label = "Beğenilen şarkılar",
                warnings = warnings,
                onPartial = { partial = true },
            ) {
                val result = syncLikedSongs(now)
                likedImported = result.imported
                likedPushed = result.pushed
                likedSkipped = result.skipped
            }
        }

        if (scope.syncArtists) {
            runSection(
                label = "Takip edilen sanatçılar",
                warnings = warnings,
                onPartial = { partial = true },
            ) {
                val result = syncArtists()
                artistsImported = result.imported
                artistsPushed = result.pushed
                artistsSkipped = result.skipped
            }
        }

        if (scope.syncPlaylists) {
            runSection(
                label = "Çalma listeleri",
                warnings = warnings,
                onPartial = { partial = true },
            ) {
                val result = syncPlaylists(now)
                playlistsImported = result.playlists
                playlistSongsImported = result.songs
            }
        }

        if (likedSkipped > 0) {
            warnings += "$likedSkipped beğeni YouTube'da bulunamadığı için atlandı"
        }
        if (artistsSkipped > 0) {
            warnings += "$artistsSkipped sanatçı YouTube'da bulunamadığı için atlandı"
        }

        SyncResult(
            completedAtMillis = System.currentTimeMillis(),
            scope = scope,
            likedSongsImported = likedImported,
            likedSongsPushed = likedPushed,
            artistsImported = artistsImported,
            artistsPushed = artistsPushed,
            playlistsImported = playlistsImported,
            playlistSongsImported = playlistSongsImported,
            partial = partial,
            warnings = warnings,
        )
    }

    // ─────────────────────────── beğenilen şarkılar ───────────────────────────

    private suspend fun syncLikedSongs(now: Long): LikedSync {
        val remote = api.fetchLikedSongs()
            .filter { it.videoId.isNotBlank() }
            .distinctBy { it.videoId }
        val localLiked = localStore.likedSongsOnce()
        Log.d(TAG, "Beğenilenler: uzak=${remote.size}, yerel=${localLiked.size}")
        val localLikedIds = localLiked.mapTo(HashSet(localLiked.size)) { it.videoId }
        val remoteIds = remote.mapTo(HashSet(remote.size)) { it.videoId }

        var imported = 0
        for (song in remote) {
            if (song.videoId in localLikedIds) continue

            // Timestamp conflict resolution: eliminate zombie re-liking loop
            val localSong = localStore.getSong(song.videoId)
            if (localSong != null && !localSong.liked) {
                val localChangedAt = if (localSong.likedStateChangedAt > 0L) {
                    localSong.likedStateChangedAt
                } else {
                    localSong.likedAt ?: 0L
                }
                val remoteTimeMillis = if (song.dateAddedSec > 0L) song.dateAddedSec * 1000L else 0L

                // If local unlike is newer than remote like (or remote has no newer timestamp),
                // the local unlike wins and we do not re-like the song.
                if (localChangedAt > 0L && (remoteTimeMillis == 0L || localChangedAt >= remoteTimeMillis)) {
                    Log.d(TAG, "Zombie re-like skipped for ${song.videoId}: local=$localChangedAt, remote=$remoteTimeMillis")
                    continue
                }
            }

            // ensureLiked yalnız liked/likedAt'i açar; indirme/geçmiş korunur.
            localStore.ensureLiked(song.toSyncEntity(now = now, liked = true))
            imported++
        }

        var pushed = 0
        var skipped = 0
        for (local in localLiked) {
            if (local.videoId in remoteIds) continue
            // VK/yerel dosya kimlikleri YouTube video kimliği değildir;
            // bunları YouTube'a beğeni olarak göndermeye çalışmak 404 üretir.
            if (!isYouTubeVideoId(local.videoId)) {
                Log.d(TAG, "Yerel dosya beğenisi atlandı: ${local.videoId}")
                continue
            }
            // Beğeni kaldırma YOK — yalnız yerelde olup uzakta olmayanı beğen.
            // Silinmiş/erişilemeyen video (400/403/404) tek başına tüm bölümü
            // durdurmaz; diğer beğeniler gönderilmeye devam eder.
            try {
                if (api.likeSong(local.videoId)) pushed++ else skipped++
            } catch (error: YouTubeMusicHttpException) {
                if (error.statusCode == 400 || error.statusCode == 403 || error.statusCode == 404) {
                    Log.w(TAG, "Beğeni atlandı (${error.statusCode}): ${local.videoId}")
                    skipped++
                } else {
                    throw error
                }
            }
        }
        return LikedSync(imported = imported, pushed = pushed, skipped = skipped)
    }

    // ─────────────────────────── sanatçılar ───────────────────────────

    private suspend fun syncArtists(): ArtistSync {
        val remote = api.fetchFollowedArtists()
            .filter { it.artistId.startsWith("UC") && it.name.isNotBlank() }
            .distinctBy { it.artistId }
        val local = localStore.followedArtistsOnce()
        val localIds = local.mapTo(HashSet(local.size)) { it.artistId }
        val remoteIds = remote.mapTo(HashSet(remote.size)) { it.artistId }

        var imported = 0
        for (artist in remote) {
            if (artist.artistId in localIds) continue
            localStore.followArtist(artist.artistId, artist.name, artist.thumbnail)
            imported++
        }

        var pushed = 0
        var skipped = 0
        for (artist in local) {
            if (artist.artistId in remoteIds) continue
            if (!artist.artistId.startsWith("UC")) continue
            try {
                if (api.followArtist(artist.artistId)) pushed++ else skipped++
            } catch (error: YouTubeMusicHttpException) {
                if (error.statusCode == 400 || error.statusCode == 403 || error.statusCode == 404) {
                    Log.w(TAG, "Sanatçı atlandı (${error.statusCode}): ${artist.artistId}")
                    skipped++
                } else {
                    throw error
                }
            }
        }
        return ArtistSync(imported = imported, pushed = pushed, skipped = skipped)
    }

    // ─────────────────────────── çalma listeleri ───────────────────────────

    private suspend fun syncPlaylists(now: Long): PlaylistSync {
        val remote = api.fetchPlaylists()
        val localPlaylists = localStore.playlistsOnce().associateBy { it.id }
        var importedPlaylists = 0
        var importedSongs = 0

        for (playlist in remote) {
            if (playlist.playlistId.isBlank() || playlist.title.isBlank()) continue
            val mapped = playlistMappings.localIdFor(playlist.playlistId)
                ?.takeIf { it in localPlaylists }
            val isNewPlaylist = mapped == null
            val localId = mapped ?: localStore.createPlaylist(playlist.title).also { created ->
                if (created > 0L) {
                    playlistMappings.bind(playlist.playlistId, created)
                }
            }
            if (localId <= 0L) continue

            val added = localStore.appendPlaylistSongs(
                playlistId = localId,
                songs = playlist.songs
                    .filter { it.videoId.isNotBlank() }
                    .distinctBy { it.videoId }
                    .map { it.toSyncEntity(now = now, liked = false) },
            )
            importedSongs += added
            // Sayaç "işlenen" değil, GERÇEKTEN yeni oluşturulan liste sayısıdır.
            if (isNewPlaylist) importedPlaylists++
        }
        return PlaylistSync(playlists = importedPlaylists, songs = importedSongs)
    }

    // ─────────────────────────── yardımcılar ───────────────────────────

    /**
     * Tek bölümü çalıştırır; istisnayı YUTAR ama iptali yutmaz. Yerel yazımlar
     * zaten tamamlanmışsa geri alınmaz — fail-safe sözleşmesi.
     */
    private inline fun runSection(
        label: String,
        warnings: MutableList<String>,
        onPartial: () -> Unit,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onPartial()
            warnings += "$label: ${error.localizedMessage ?: "bağlantı hatası"}"
            Log.w(TAG, "Eşitleme bölümü başarısız: $label", error)
        }
    }

    private fun fatal(message: String?): SyncResult = SyncResult(
        completedAtMillis = System.currentTimeMillis(),
        scope = SyncScope.NONE,
        skipped = true,
        errorMessage = message ?: "Eşitleme başlatılamadı",
    )

    private fun Song.toSyncEntity(now: Long, liked: Boolean): SongEntity = SongEntity(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        albumId = albumId,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
        liked = liked,
        likedAt = if (liked) now else null,
        likedStateChangedAt = if (liked) now else 0L,
        syncPending = false,
    )

    /** YouTube video kimlikleri 11 karakterdir; yerel dosya kimlikleri değildir. */
    private fun isYouTubeVideoId(id: String): Boolean =
        id.length == 11 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    private data class LikedSync(val imported: Int, val pushed: Int, val skipped: Int = 0)

    private data class ArtistSync(val imported: Int, val pushed: Int, val skipped: Int = 0)

    private data class PlaylistSync(val playlists: Int, val songs: Int)

    private companion object {
        const val TAG = "YouTubeSyncEngine"
    }
}
