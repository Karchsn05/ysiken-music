package com.ysiken.music.ui.library

import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * RR-UI-FIX1 — Playlist TAM-KUYRUK kontratı: playAll / shufflePlay /
 * addAllToQueue ([fullPlaylistQueue] uzantısı) kuyruğu DAİMA veritabanındaki
 * tam playlist listesinden çözer; 60'lık UI penceresi (PAGE_SIZE /
 * playlistSongWindow) yalnız ekrana aittir ve oynatma yolunda ASLA
 * kullanılmaz (explorer_ui_1 + SCORECARD P1 bulgusu: kontrat testi yoktu).
 *
 * Fake deseni: JDK Proxy ile LibraryRepository arayüzü (emsal:
 * M2AudioAndUiContractTest) — çağrı adları kaydedilir; beklenmedik hiçbir
 * metodun oynatma yolunda çağrılmadığı çağrı kaydıyla doğrulanır.
 */
class PlaylistFullQueueContractTest {

    @Test
    fun `full queue helper returns all 300 playlist songs from playlistSongs`() = runBlocking {
        val fullList = (1..300).map { song("v$it") }
        val calls = mutableListOf<String>()
        val repo = proxyLibraryRepository(fullList, calls)

        val result = repo.fullPlaylistQueue(playlistId = 7L)

        // TAM liste: 300 şarkı, DB sırasıyla, kimlikler birebir.
        assertEquals(300, result.size)
        assertEquals(fullList.map { it.videoId }, result.map { it.videoId })
        // Kontrat: kuyruk kaynağı playlistSongs; pencere metoduna DOKUNULMAZ.
        assertEquals(1, calls.count { it == "playlistSongs" })
        assertEquals(0, calls.count { it == "playlistSongWindow" })
    }

    @Test
    fun `ui window stays 60 rows while playback queue gets all 300`() = runBlocking {
        // Pencere invariant'ı değişmedi: ekranda hâlâ 60'lık pencere akışı var.
        assertEquals(60, PlaylistDetailViewModel.PAGE_SIZE)
        assertEquals(60, PlaylistDetailViewModel.PAGE_STEP)

        val fullList = (1..300).map { song("v$it") }
        val calls = mutableListOf<String>()
        val repo = proxyLibraryRepository(fullList, calls)

        val windowed = repo.playlistSongWindow(7L, PlaylistDetailViewModel.PAGE_SIZE).first()
        val queued = repo.fullPlaylistQueue(7L)

        // Pencere ekrana 60 satır verir; oynatma kontratı bunu AŞAR (300).
        assertEquals(60, windowed.size)
        assertEquals(300, queued.size)
        assertEquals(1, calls.count { it == "playlistSongWindow" })
        assertEquals(1, calls.count { it == "playlistSongs" })
    }

    @Test
    fun `playback entries keep song metadata when mapped to domain model`() = runBlocking {
        val entity = song("meta").copy(
            title = "Playlist Title",
            artist = "Playlist Artist",
        )
        val repo = proxyLibraryRepository(listOf(entity), mutableListOf())

        val queued = repo.fullPlaylistQueue(1L).single()

        assertEquals("meta", queued.videoId)
        assertEquals("Playlist Title", queued.title)
        assertEquals("Playlist Artist", queued.artist)
        assertEquals(180L, queued.durationSec)
        assertEquals("thumb-meta", queued.thumbnail)
    }

    @Test
    fun `empty playlist queues nothing without touching the window`() = runBlocking {
        val calls = mutableListOf<String>()
        val repo = proxyLibraryRepository(emptyList(), calls)

        val queued = repo.fullPlaylistQueue(9L)

        assertEquals(0, queued.size)
        assertEquals(1, calls.count { it == "playlistSongs" })
        assertEquals(0, calls.count { it == "playlistSongWindow" })
    }

    private fun proxyLibraryRepository(
        playlist: List<SongEntity>,
        calls: MutableList<String>,
    ): LibraryRepository = Proxy.newProxyInstance(
        LibraryRepository::class.java.classLoader,
        arrayOf(LibraryRepository::class.java),
    ) { _, method, args ->
        calls.add(method.name)
        when (method.name) {
            "playlistSongs" -> flowOf(playlist)
            "playlistSongWindow" -> {
                val limit = args?.get(1) as? Int ?: playlist.size
                flowOf(playlist.take(limit))
            }
            "toString" -> "FakeLibraryRepository(playlist=${playlist.size})"
            "hashCode" -> 42
            "equals" -> args?.get(0) === this
            else -> null
        }
    } as LibraryRepository

    private fun song(id: String) = SongEntity(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        durationSec = 180,
        thumbnail = "thumb-$id",
    )
}
