package com.ysiken.music.core.player

import androidx.media3.common.Player
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlaybackHelperTest {

    @Test
    fun `empty queue returns null`() {
        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 0,
            mediaItemCount = 0,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { true },
            getMediaIdAt = { "" },
        )
        assertNull(result)
    }

    @Test
    fun `single item cannot advance`() {
        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 0,
            mediaItemCount = 1,
            repeatMode = Player.REPEAT_MODE_ALL,
            isPlayableOffline = { true },
            getMediaIdAt = { "song1" },
        )
        assertNull(result)
    }

    @Test
    fun `advances to immediately next playable item`() {
        val queue = listOf("a", "b", "c")
        val playable = setOf("b", "c")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 0,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
        )
        assertEquals(1, result)
    }

    @Test
    fun `skips unplayable items to next playable item`() {
        val queue = listOf("a", "b_unplayable", "c_unplayable", "d_playable")
        val playable = setOf("a", "d_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 0,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
        )
        assertEquals(3, result)
    }

    @Test
    fun `returns null if no remaining items playable and repeat off`() {
        val queue = listOf("a_playable", "b_unplayable", "c_unplayable")
        val playable = setOf("a_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 0,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
        )
        assertNull(result)
    }

    @Test
    fun `wraps around to start of queue when repeatMode is REPEAT_MODE_ALL`() {
        val queue = listOf("a_playable", "b_unplayable", "c_current_unplayable")
        val playable = setOf("a_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 2,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_ALL,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
        )
        assertEquals(0, result)
    }

    @Test
    fun `does not wrap around when repeatMode is REPEAT_MODE_ONE`() {
        val queue = listOf("a_playable", "b_unplayable", "c_current_unplayable")
        val playable = setOf("a_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 2,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_ONE,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
        )
        assertNull(result)
    }

    // --- B7: Yön Duyarlı Atlama (forward = false) Testleri ---

    @Test
    fun `backward search finds previous playable item`() {
        val queue = listOf("0_playable", "1_unplayable", "2_unplayable", "3_current")
        val playable = setOf("0_playable", "3_current")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 2,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
            forward = false,
        )
        assertEquals(0, result)
    }

    @Test
    fun `backward search wraps to end when repeatMode is REPEAT_MODE_ALL`() {
        val queue = listOf("0_unplayable", "1_unplayable", "2_playable", "3_unplayable")
        val playable = setOf("2_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 1,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_ALL,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
            forward = false,
        )
        assertEquals(2, result)
    }

    @Test
    fun `backward search returns null when no previous playable and repeat off`() {
        val queue = listOf("0_unplayable", "1_unplayable", "2_playable")
        val playable = setOf("2_playable")

        val result = OfflinePlaybackHelper.findNextPlayableOfflineIndex(
            currentIndex = 1,
            mediaItemCount = queue.size,
            repeatMode = Player.REPEAT_MODE_OFF,
            isPlayableOffline = { it in playable },
            getMediaIdAt = { queue[it] },
            forward = false,
        )
        assertNull(result)
    }

    // --- D.15: filterPlayableQueue Testleri ---

    @Test
    fun `filterPlayableQueue maps startIndex to matching or next playable song`() {
        val songs = listOf(
            Song(videoId = "s0", title = "Song 0", artist = "A"),
            Song(videoId = "s1", title = "Song 1", artist = "A"),
            Song(videoId = "s2", title = "Song 2", artist = "A"),
            Song(videoId = "s3", title = "Song 3", artist = "A"),
        )
        val playable = setOf("s0", "s3")

        // Kullanıcı s1'e (indirilmemiş) tıkladığında s1 ve s2 elenir, s3 (filtrelenmiş listede index 1) başlar
        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 1,
            isPlayableOffline = { it in playable },
        )

        assertEquals(listOf("s0", "s3"), filtered.songs.map { it.videoId })
        assertEquals(1, filtered.startIndex)
    }

    @Test
    fun `filterPlayableQueue rejects a queue with no offline playable songs`() {
        val songs = listOf(
            Song(videoId = "unavailable-1", title = "Song 1", artist = "A"),
            Song(videoId = "unavailable-2", title = "Song 2", artist = "A"),
        )

        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 1,
            isPlayableOffline = { false },
        )

        assertTrue(filtered.songs.isEmpty())
        assertEquals(0, filtered.startIndex)
        assertEquals(2, filtered.totalOriginalCount)
        assertEquals(2, filtered.filteredOutCount)
    }

    @Test
    fun `filterPlayableQueue falls back to index 0 when startIndex is after last playable song`() {
        val songs = listOf(
            Song(videoId = "s0", title = "Song 0", artist = "A"),
            Song(videoId = "s1", title = "Song 1", artist = "A"),
        )
        val playable = setOf("s0")

        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 1,
            isPlayableOffline = { it in playable },
        )

        assertEquals(listOf("s0"), filtered.songs.map { it.videoId })
        assertEquals(0, filtered.startIndex)
        assertEquals(2, filtered.totalOriginalCount)
        assertEquals(1, filtered.filteredOutCount)
    }

    // --- P1-c (release-readiness): Playlist tam-kuyruk kontratı ---

    @Test
    fun `tam calinabilir kuyruk offline filtreden hic kuculmeden gecer`() {
        // PlayerConnection.playInternal tam listeyi setMediaItems'a verir
        // (kırpma yok); tek sessiz kırpma noktası offline filtredir. Tüm
        // parçalar çalınabilir olduğunda liste AYNI boyutta, AYNI sırada ve
        // tıklanan startIndex korunarak çıkar ("playlist 60/120 kaybı"
        // semptomunun core/player tarafı kontratı: kaynakta kırpma YOKTUR).
        val songs = (0 until 1000).map {
            Song(videoId = "vid$it", title = "Title $it", artist = "Artist $it", durationSec = it.toLong())
        }
        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 750,
            isPlayableOffline = { true },
        )

        assertEquals(1000, filtered.songs.size)
        assertEquals(0, filtered.filteredOutCount)
        assertEquals(1000, filtered.totalOriginalCount)
        assertEquals(750, filtered.startIndex)
        assertEquals(songs.map { it.videoId }, filtered.songs.map { it.videoId })
    }

    // --- B11: scoreOfflineCandidates (Yerel Radyo) Testleri ---

    private fun entity(
        id: String,
        artist: String,
        albumName: String? = null,
        liked: Boolean = false,
        playCount: Long = 0L,
        hidden: Boolean = false,
    ) = SongEntity(
        videoId = id,
        title = "Title $id",
        artist = artist,
        durationSec = 200L,
        thumbnail = "",
        albumName = albumName,
        liked = liked,
        downloaded = true,
        playCount = playCount,
        hidden = hidden,
    )

    @Test
    fun `scoreOfflineCandidates prioritizes same artist, co-occurring playlist, album and liked`() {
        val seed = entity(id = "seed", artist = "Tarkan", albumName = "Karma")
        val cSameArtistAndAlbum = entity(id = "c1", artist = "Tarkan", albumName = "Karma", liked = true, playCount = 10)
        val cCoOccurring = entity(id = "c2", artist = "Sezen Aksu", albumName = "Gülümse", liked = true, playCount = 5)
        val cUnrelated = entity(id = "c3", artist = "Diğer", albumName = "Başka", liked = false, playCount = 0)
        val cInQueue = entity(id = "c4", artist = "Tarkan", albumName = "Karma", liked = true, playCount = 50)
        val cBlacklisted = entity(id = "c5", artist = "Tarkan", albumName = "Karma", liked = true, playCount = 50)
        val cHidden = entity(id = "c6", artist = "Tarkan", albumName = "Karma", liked = true, hidden = true)

        val result = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(seed, cUnrelated, cCoOccurring, cSameArtistAndAlbum, cInQueue, cBlacklisted, cHidden),
            existingQueueIds = setOf("c4"),
            coOccurringIds = setOf("c2"),
            limit = 10,
            isExcludedByFeedback = { vid, _ -> vid == "c5" },
        )

        assertEquals(listOf("c1", "c2", "c3"), result.map { it.videoId })
    }

    @Test
    fun `scoreOfflineCandidates applies diversity to prevent consecutive same-artist clumping`() {
        val seed = entity(id = "seed", artist = "Sanatçı A")
        val a1 = entity(id = "a1", artist = "Sanatçı A", liked = true, playCount = 20)
        val a2 = entity(id = "a2", artist = "Sanatçı A", liked = false, playCount = 10)
        val b1 = entity(id = "b1", artist = "Sanatçı B", liked = true, playCount = 15)

        val result = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(a1, a2, b1),
            existingQueueIds = emptySet(),
            coOccurringIds = setOf("b1"),
            limit = 3,
        )

        assertEquals(3, result.size)
        // İlk sırada en yüksek puanlı a1, hemen ardından çeşitlilik için b1, sonra a2 gelmeli
        assertEquals(listOf("a1", "b1", "a2"), result.map { it.videoId })
        assertTrue(result[0].artist != result[1].artist)
    }

    // --- P1 (perf-audit): filterPlayableQueue O(N²) → O(N) harita ---

    @Test
    fun `localAudioUriByVideoId tek gecisde ilk kaydin yerel urisini korur`() {
        val songs = listOf(
            Song(videoId = "a", title = "A", artist = "X", localAudioUri = "file:///a.mp3"),
            Song(videoId = "b", title = "B", artist = "X"),
            Song(videoId = "a", title = "A tekrar", artist = "X", localAudioUri = "file:///a2.mp3"),
        )

        val localAudioUris = OfflinePlaybackHelper.localAudioUriByVideoId(songs)

        // Eski `songs.firstOrNull { it.videoId == id }` semantiği: İLK kayıt kazanır.
        assertEquals("file:///a.mp3", localAudioUris["a"])
        assertTrue(localAudioUris.containsKey("b"))
        assertNull(localAudioUris["b"])
        assertNull(localAudioUris["yok"])
        assertEquals(2, localAudioUris.size)
    }

    @Test
    fun `localAudioUriByVideoId haritasi filtreyi eski firstOrNull davranisiyla besler`() {
        // PlayerConnection.playInternal yeni callback'i:
        // localAudioUris[id] != null || playableIndex.isPlayable(id)
        val songs = (0 until 6).map { index ->
            Song(
                videoId = "v$index",
                title = "Title $index",
                artist = "Artist",
                localAudioUri = if (index == 2 || index == 4) "file:///v$index.mp3" else null,
            )
        }
        val cached = setOf("v3")

        val localAudioUris = OfflinePlaybackHelper.localAudioUriByVideoId(songs)
        val filtered = OfflinePlaybackHelper.filterPlayableQueue(
            songs = songs,
            startIndex = 1,
            isPlayableOffline = { id -> localAudioUris[id] != null || id in cached },
        )

        assertEquals(listOf("v2", "v3", "v4"), filtered.songs.map { it.videoId })
        // Kullanıcı v1'e tıkladı; sonraki ilk çalınabilir v2 → filtrelenmiş index 0.
        assertEquals(0, filtered.startIndex)
        assertEquals(6, filtered.totalOriginalCount)
        assertEquals(3, filtered.filteredOutCount)
    }

    @Test
    fun `localAudioUriByVideoId 5000 parcalik listede tum kimlikleri kapsar`() {
        val songs = (0 until 5000).map { index ->
            Song(
                videoId = "id$index",
                title = "Title $index",
                artist = "Artist",
                localAudioUri = if (index % 2 == 0) "file:///id$index.mp3" else null,
            )
        }

        val localAudioUris = OfflinePlaybackHelper.localAudioUriByVideoId(songs)

        assertEquals(5000, localAudioUris.size)
        assertEquals("file:///id0.mp3", localAudioUris["id0"])
        assertNull(localAudioUris["id4999"])
        assertEquals("file:///id4998.mp3", localAudioUris["id4998"])
    }
}
