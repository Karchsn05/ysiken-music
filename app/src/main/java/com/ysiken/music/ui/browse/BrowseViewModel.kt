package com.ysiken.music.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.follow.FollowRepository
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import android.net.Uri

internal fun followableArtistId(result: BrowseResult?): String? =
    (result as? BrowseResult.ArtistDetail)?.artist?.browseId?.takeIf { it.isNotBlank() }

@HiltViewModel
class BrowseViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val followRepository: FollowRepository,
    val playerConnection: PlayerConnection,
    val downloadRepository: DownloadRepository,
    private val feedbackRepository: com.ysiken.music.data.repository.FeedbackRepository,
) : ViewModel() {

    // Feature 28: Uri.decode ensures artist names with slashes (e.g. AC/DC) are properly unescaped
    private val browseId: String = Uri.decode(savedStateHandle.get<String>("browseId").orEmpty())

    private val _result = MutableStateFlow<BrowseResult?>(null)
    val result: StateFlow<BrowseResult?> = _result.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    /** Görev F: sanatçı sayfası mı + takip ediliyor mu? Yalnız ArtistDetail'de
     *  anlamlıdır (albüm/çalma listesi sayfalarında akış false verir — tuş
     *  zaten UI'da yalnız sanatçı sayfasında çizilir). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val isFollowed: StateFlow<Boolean> = result
        .map(::followableArtistId)
        .flatMapLatest { artistId ->
            if (artistId == null) flowOf(false) else followRepository.isFollowed(artistId)
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, false)

    init {
        load()
    }

    fun load() {
        if (browseId.isBlank()) {
            _loading.value = false
            _error.value = "İçerik bulunamadı"
            return
        }
        _loading.value = true
        _error.value = null
        viewModelScope.launch {
            if (browseId.startsWith("artist:")) {
                val artistName = browseId.removePrefix("artist:").trim()
                val realId = runCatching {
                    musicRepository.searchFiltered(artistName, "EgWKAQIgAWoSEAUQCRADEAoQBBAQEA4QFRAR")
                        .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal fallback aramaya düşmez
                        .getOrNull()?.artists?.firstOrNull()?.browseId
                }.onFailure { if (it is CancellationException) throw it } // WP-09 S1
                    .getOrNull() ?: runCatching {
                    musicRepository.search(artistName)
                        .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal fallback aramaya düşmez
                        .getOrNull()?.shelves?.flatMap { it.artists }?.firstOrNull()?.browseId
                }.onFailure { if (it is CancellationException) throw it } // WP-09 S1
                    .getOrNull()

                if (!realId.isNullOrBlank()) {
                    musicRepository.browse(realId)
                        .onSuccess { _result.value = it }
                        .onFailure { t ->
                            if (t is CancellationException) throw t // WP-09 S1: iptal hata durumuna düşmez
                            _error.value = friendlyBrowseError(t)
                        }
                } else {
                    val songs = runCatching {
                        musicRepository.search(artistName)
                            .onFailure { if (it is CancellationException) throw it } // WP-09 S1: iptal boş listeye düşmez
                            .getOrNull()?.shelves?.flatMap { it.songs }.orEmpty()
                    }.onFailure { if (it is CancellationException) throw it } // WP-09 S1
                        .getOrDefault(emptyList())

                    if (songs.isNotEmpty()) {
                        _result.value = BrowseResult.ArtistDetail(
                            artist = com.ysiken.music.domain.model.Artist(
                                browseId = "",
                                name = artistName,
                                thumbnail = songs.firstOrNull()?.thumbnail.orEmpty(),
                            ),
                            songs = songs,
                            albums = emptyList(),
                        )
                    } else {
                        _error.value = "Sanatçı sayfası bulunamadı"
                    }
                }
            } else {
                musicRepository.browse(browseId)
                    .onSuccess { _result.value = it }
                    // E8 (REV9/P2-4): ham istisna metni UI'ya sızmez — Türkçe kısa mesaj;
                    // ham mesaj Log.w'ye.
                    .onFailure { t ->
                        if (t is CancellationException) throw t // WP-09 S1: iptal hata durumuna düşmez
                        _error.value = friendlyBrowseError(t)
                    }
            }
            _loading.value = false
        }
    }

    /** E8 (REV9/P2-4): sayfa yükleme hatası → Türkçe kısa mesaj; ham mesaj logda. */
    private fun friendlyBrowseError(t: Throwable): String {
        android.util.Log.w("BrowseViewModel", "sayfa yüklenemedi: ${t.message}")
        val root = generateSequence(t as Throwable?) { it.cause }.last()
        return when (root) {
            is java.net.UnknownHostException -> "İnternet yok — bağlantını kontrol et"
            is java.net.SocketTimeoutException,
            is java.net.ConnectException,
            is javax.net.ssl.SSLException,
            is java.io.IOException -> "Bağlantı kurulamadı — birazdan tekrar dene"
            else -> "Yüklenemedi — tekrar dene"
        }
    }

    fun songs(): List<Song> = when (val r = _result.value) {
        is BrowseResult.AlbumDetail ->
            // A4-6: şarkının kendi sanatçısı boşsa üst albümün sanatçısı devralınır
            r.songs.map { it.copy(artist = it.artist.ifBlank { r.album.artist }) }.distinctBy { it.videoId }
        is BrowseResult.ArtistDetail -> r.songs.distinctBy { it.videoId }
        is BrowseResult.PlaylistDetail -> r.songs.distinctBy { it.videoId }
        null -> emptyList()
    }

    fun playAll(songs: List<Song>, startIndex: Int = 0) {
        val title = when (val r = _result.value) {
            is BrowseResult.AlbumDetail -> r.album.title
            is BrowseResult.ArtistDetail -> r.artist.name
            is BrowseResult.PlaylistDetail -> r.playlist.title
            null -> "Liste"
        }
        playerConnection.play(songs, startIndex, title)
    }

    /** Görev F: sanatçı takibi aç/kapa. Yalnız ArtistDetail'de çalışır; depo
     *  REPLACE kullandığı için yeniden takip satırı tazeler (tekilleşme yok). */
    fun toggleFollow() {
        val artist = (_result.value as? BrowseResult.ArtistDetail)?.artist ?: return
        val artistId = followableArtistId(_result.value) ?: return
        viewModelScope.launch {
            if (isFollowed.value) {
                followRepository.unfollow(artistId)
            } else {
                followRepository.follow(artistId, artist.name, artist.thumbnail)
            }
        }
    }

    private val _isSaved = MutableStateFlow(false)
    val isSaved: StateFlow<Boolean> = _isSaved.asStateFlow()

    /** Albüm veya çalma listesini kitaplığa yerel çalma listesi olarak kaydeder. */
    fun saveToLibrary() {
        val r = _result.value ?: return
        val (title, songs) = when (r) {
            is BrowseResult.AlbumDetail -> r.album.title to r.songs
            is BrowseResult.PlaylistDetail -> r.playlist.title to r.songs
            else -> return
        }
        if (songs.isEmpty() || _isSaved.value) return
        viewModelScope.launch {
            val playlistId = libraryRepository.createPlaylist(title)
            for (song in songs) {
                libraryRepository.addToPlaylist(playlistId, song)
            }
            _isSaved.value = true
        }
    }

    fun downloadAllSongs() {
        val all = songs()
        if (all.isEmpty()) return
        viewModelScope.launch {
            for (song in all) {
                downloadRepository.enqueue(com.ysiken.music.domain.model.DownloadRequest(song))
            }
        }
    }

    fun addAllToQueue() {
        val all = songs()
        if (all.isEmpty()) return
        for (song in all) {
            playerConnection.addToQueue(song)
        }
    }

    fun playNextAll() {
        val all = songs()
        if (all.isEmpty()) return
        for (song in all.asReversed()) {
            playerConnection.playNext(song)
        }
    }

    fun startArtistRadio() {
        val all = songs()
        val artist = (_result.value as? BrowseResult.ArtistDetail)?.artist
        val title = (artist?.name?.let { "$it Radyosu" }) ?: "Sanatçı Radyosu"
        if (all.isNotEmpty()) {
            playerConnection.play(all, 0, title)
        }
    }

    fun shufflePlayAll() {
        val all = songs()
        val artist = (_result.value as? BrowseResult.ArtistDetail)?.artist
        val title = artist?.name ?: "Karışık Çalma"
        if (all.isNotEmpty()) {
            playerConnection.shufflePlay(all, title)
        }
    }

    fun dislikeArtist(artistName: String) {
        feedbackRepository.blacklistArtist(artistName)
    }
}
