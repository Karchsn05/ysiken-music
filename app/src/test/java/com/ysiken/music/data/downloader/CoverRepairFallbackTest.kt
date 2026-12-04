package com.ysiken.music.data.downloader

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.LocalCoverUpdate
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.PlaylistCoverSongTuple
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SearchHistoryEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.network.NetworkMonitor
import com.ysiken.music.data.local.LocalArtworkProbe
import com.ysiken.music.data.local.LocalAudioArtworkResolver
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CoverRepairFallbackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: MusicDatabase
    private lateinit var dao: LibraryDao
    private lateinit var coversDir: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("ysiken_cover_repair_neg_cache", Context.MODE_PRIVATE)
            .edit().clear().commit()
        coversDir = File(context.filesDir, "covers")
        coversDir.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, MusicDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.libraryDao()
    }

    @After
    fun tearDown() {
        database.close()
        coversDir.deleteRecursively()
    }

    @Test
    fun `downloadedSongsMissingCovers matches both NULL and empty string cover paths`() = runBlocking {
        dao.upsertSongs(
            listOf(
                downloadedSong("null-both", localThumbPath = null, localCoverPath = null),
                downloadedSong("empty-thumb", localThumbPath = "", localCoverPath = "/valid/cover.jpg"),
                downloadedSong("empty-cover", localThumbPath = "/valid/thumb.jpg", localCoverPath = ""),
                downloadedSong("valid-both", localThumbPath = "/valid/thumb.jpg", localCoverPath = "/valid/cover.jpg"),
                downloadedSong("hidden-empty", localThumbPath = "", localCoverPath = "", hidden = true),
            ),
        )

        val missingIds = dao.downloadedSongsMissingCovers().map { it.videoId }.toSet()

        assertEquals(setOf("null-both", "empty-thumb", "empty-cover"), missingIds)
    }

    @Test
    fun `repairMissingCovers extracts embedded artwork from downloaded file even while offline`() = runBlocking {
        val mp3File = createTaggedMp3WithArtwork("vk_track.mp3")
        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "vk:123_456",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = mp3File.absolutePath,
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
        )

        val repaired = manager.repairMissingCovers()

        assertEquals(1, repaired)
        val updated = fakeRepo.songs.single()
        assertNotNull(updated.localThumbPath)
        assertNotNull(updated.localCoverPath)
        assertTrue(File(updated.localThumbPath!!).exists())
        assertTrue(File(updated.localCoverPath!!).exists())
        assertTrue(File(updated.localThumbPath!!).length() > 0L)
    }

    @Test
    fun `repairMissingCovers keeps null when no artwork exists and never writes empty string`() = runBlocking {
        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "archive:missing_art_item",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = null,
                    thumbnail = "",
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = true,
        )

        val repaired = manager.repairMissingCovers()

        assertEquals(0, repaired)
        assertTrue(fakeRepo.updateCalls.isEmpty())
        assertNull(fakeRepo.songs.single().localThumbPath)
        assertNull(fakeRepo.songs.single().localCoverPath)
    }

    @Test
    fun `isYouTubeVideoId skips i_ytimg_com fallback for vk archive shazam and device-audio ids`() {
        assertFalse(CoverRepairManager.isYouTubeVideoId("vk:123_456"))
        assertFalse(CoverRepairManager.isYouTubeVideoId("archive:album/track"))
        assertFalse(CoverRepairManager.isYouTubeVideoId("shazam:9988"))
        assertFalse(CoverRepairManager.isYouTubeVideoId("device-audio:42"))
        assertFalse(CoverRepairManager.isYouTubeVideoId(""))
        assertTrue(CoverRepairManager.isYouTubeVideoId("dQw4w9WgXcQ"))
    }

    @Test
    fun `repairDeviceAudioCovers repairs missing local covers using LocalAudioArtworkResolver`() = runBlocking {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val fakeRepo = RecordingLibraryRepository(mutableListOf())
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = object : LocalArtworkProbe {
                override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap = bitmap
                override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
                override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
            },
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
            localArtworkResolver = resolver,
        )

        val repaired = manager.repairDeviceAudioCovers(
            listOf(
                Song(
                    videoId = "device-audio:77",
                    title = "Local Track",
                    artist = "Local Artist",
                    localThumbPath = null,
                    localCoverPath = null,
                ),
            ),
        )

        assertEquals(1, repaired)
        assertEquals(1, fakeRepo.updateCalls.size)
        val call = fakeRepo.updateCalls.single()
        assertEquals("device-audio:77", call.videoId)
        assertNotNull(call.localThumbPath)
        assertNotNull(call.localCoverPath)
        assertTrue(File(call.localThumbPath!!).exists())
    }

    @Test
    fun `PendingDownload retains thumbnail for restorePending while defaulting to empty string`() {
        val withThumb = PendingDownload(
            videoId = "vid1",
            title = "Song",
            artist = "Artist",
            origin = DownloadOrigin.NETWORK,
            thumbnail = "https://example.com/cover.jpg",
        )
        val withoutThumb = PendingDownload(
            videoId = "vid2",
            title = "Song 2",
        )

        assertEquals("https://example.com/cover.jpg", withThumb.thumbnail)
        assertEquals("", withoutThumb.thumbnail)
    }

    @Test
    fun `repairMissingCovers repairs 0-byte localThumbPath and localCoverPath files on disk`() = runBlocking {
        val mp3File = createTaggedMp3WithArtwork("vk_zero_byte.mp3")
        coversDir.mkdirs()
        val stem = AudioTagger(context, InnertubeClient(null)).safeCoverStem("vk:zero_byte_cover")
        val zeroThumb = File(coversDir, "${stem}_thumb.jpg").apply { writeBytes(ByteArray(0)) }
        val zeroCover = File(coversDir, "${stem}_cover.jpg").apply { writeBytes(ByteArray(0)) }
        assertTrue(zeroThumb.exists() && zeroThumb.length() == 0L)
        assertTrue(zeroCover.exists() && zeroCover.length() == 0L)

        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "vk:zero_byte_cover",
                    localThumbPath = zeroThumb.absolutePath,
                    localCoverPath = zeroCover.absolutePath,
                    filePath = mp3File.absolutePath,
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
        )

        val repaired = manager.repairMissingCovers()

        assertEquals(1, repaired)
        assertEquals(1, fakeRepo.updateCalls.size)
        val updated = fakeRepo.songs.single()
        assertNotNull(updated.localThumbPath)
        assertNotNull(updated.localCoverPath)
        val repairedThumb = File(updated.localThumbPath!!)
        val repairedCover = File(updated.localCoverPath!!)
        assertTrue(repairedThumb.exists() && repairedThumb.isFile && repairedThumb.length() > 0L)
        assertTrue(repairedCover.exists() && repairedCover.isFile && repairedCover.length() > 0L)
    }

    @Test
    fun `repairMissingCovers treats non-regular directory cover paths as missing and repairs them`() = runBlocking {
        val mp3File = createTaggedMp3WithArtwork("vk_dir_cover.mp3")
        val thumbDir = tmp.newFolder("not_a_thumb_file")
        val coverDir = tmp.newFolder("not_a_cover_file")

        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "vk:dir_cover",
                    localThumbPath = thumbDir.absolutePath,
                    localCoverPath = coverDir.absolutePath,
                    filePath = mp3File.absolutePath,
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
        )

        val repaired = manager.repairMissingCovers()

        assertEquals(1, repaired)
        val updated = fakeRepo.songs.single()
        val repairedThumb = File(updated.localThumbPath!!)
        val repairedCover = File(updated.localCoverPath!!)
        assertTrue(repairedThumb.exists() && repairedThumb.isFile && repairedThumb.length() > 0L)
        assertTrue(repairedCover.exists() && repairedCover.isFile && repairedCover.length() > 0L)
    }

    @Test
    fun `repairDeviceAudioCovers repairs 0-byte localThumbPath and localCoverPath files`() = runBlocking {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        coversDir.mkdirs()
        val zeroThumb = File(coversDir, "local_88_thumb.jpg").apply { writeBytes(ByteArray(0)) }
        val zeroCover = File(coversDir, "local_88_cover.jpg").apply { writeBytes(ByteArray(0)) }

        val fakeRepo = RecordingLibraryRepository(mutableListOf())
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = object : LocalArtworkProbe {
                override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap = bitmap
                override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
                override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
            },
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
            localArtworkResolver = resolver,
        )

        val repaired = manager.repairDeviceAudioCovers(
            listOf(
                Song(
                    videoId = "device-audio:88",
                    title = "Local Zero Byte",
                    artist = "Local Artist",
                    localThumbPath = zeroThumb.absolutePath,
                    localCoverPath = zeroCover.absolutePath,
                ),
            ),
        )

        assertEquals(1, repaired)
        assertEquals(1, fakeRepo.updateCalls.size)
        val call = fakeRepo.updateCalls.single()
        assertTrue(File(call.localThumbPath!!).let { it.exists() && it.isFile && it.length() > 0L })
        assertTrue(File(call.localCoverPath!!).let { it.exists() && it.isFile && it.length() > 0L })
    }

    @Test
    fun `repairMissingCovers persists multiple repaired covers in single batch update and single Room emission`() = runBlocking {
        val mp3One = createTaggedMp3WithArtwork("batch_one.mp3")
        val mp3Two = createTaggedMp3WithArtwork("batch_two.mp3")
        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "vk:batch_one",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = mp3One.absolutePath,
                ),
                downloadedSong(
                    videoId = "vk:batch_two",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = mp3Two.absolutePath,
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = false,
        )

        val repaired = manager.repairMissingCovers()

        assertEquals(2, repaired)
        assertEquals(1, fakeRepo.batchUpdateCalls.size)
        assertEquals(2, fakeRepo.batchUpdateCalls.single().size)

        // Also verify LibraryDao.updateLocalCoversBatch emits once for a multi-row transaction.
        dao.upsertSongs(
            listOf(
                downloadedSong("vk:dao_1", localThumbPath = null, localCoverPath = null),
                downloadedSong("vk:dao_2", localThumbPath = null, localCoverPath = null),
            ),
        )
        val emissions = mutableListOf<List<SongEntity>>()
        val collectJob = launch(Dispatchers.Unconfined) {
            dao.downloadedSongs().take(2).toList(emissions)
        }
        dao.updateLocalCoversBatch(
            listOf(
                LocalCoverUpdate("vk:dao_1", "/tmp/t1.jpg", "/tmp/c1.jpg", null),
                LocalCoverUpdate("vk:dao_2", "/tmp/t2.jpg", "/tmp/c2.jpg", null),
            ),
        )
        collectJob.join()
        assertEquals(2, emissions.size)
        assertEquals("/tmp/t1.jpg", emissions.last().first { it.videoId == "vk:dao_1" }.localThumbPath)
        assertEquals("/tmp/t2.jpg", emissions.last().first { it.videoId == "vk:dao_2" }.localThumbPath)
    }

    @Test
    fun `repairMissingCovers skips unresolvable tracks via negative cooldown while repairing 0-byte covers`() = runBlocking {
        var now = 10_000L
        var localProbeCalls = 0
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = object : LocalArtworkProbe {
                override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? {
                    localProbeCalls++
                    return null
                }

                override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
                override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
            },
            nowMs = { now },
        )

        val taggedMp3 = createTaggedMp3WithArtwork("zero_byte_batch.mp3")
        coversDir.mkdirs()
        val stem = AudioTagger(context, InnertubeClient(null)).safeCoverStem("vk:zero_byte_cooldown")
        val zeroThumb = File(coversDir, "${stem}_thumb.jpg").apply { writeBytes(ByteArray(0)) }
        val zeroCover = File(coversDir, "${stem}_cover.jpg").apply { writeBytes(ByteArray(0)) }

        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "device-audio:901",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = null,
                ),
                downloadedSong(
                    videoId = "vk:zero_byte_cooldown",
                    localThumbPath = zeroThumb.absolutePath,
                    localCoverPath = zeroCover.absolutePath,
                    filePath = taggedMp3.absolutePath,
                ),
            ),
        )
        val manager = createCoverRepairManager(
            repo = fakeRepo,
            isOnline = true,
            localArtworkResolver = resolver,
            nowMs = { now },
        )

        // First run: repairs the 0-byte cover track and negative-caches the unresolvable track.
        assertEquals(1, manager.repairMissingCovers())
        assertEquals(1, localProbeCalls)
        assertTrue(zeroThumb.length() > 0L)
        assertTrue(zeroCover.length() > 0L)

        // Truncate the cover back to 0 bytes -> still repaired on second run,
        // while the unresolvable track is skipped due to 24h negative cooldown.
        zeroThumb.writeBytes(ByteArray(0))
        zeroCover.writeBytes(ByteArray(0))
        now += 60_000L
        assertEquals(1, manager.repairMissingCovers())
        assertEquals(1, localProbeCalls)
        assertTrue(zeroThumb.length() > 0L)
        assertTrue(zeroCover.length() > 0L)

        // After 24h TTL expires, the unresolvable track is probed again.
        now += CoverRepairManager.DEFAULT_NEGATIVE_CACHE_TTL_MS
        assertEquals(0, manager.repairMissingCovers())
        assertEquals(2, localProbeCalls)
    }

    @Test
    fun `init connectivity collector delays startup repair and enforces cooldown across reconnect toggles`() = runBlocking {
        var now = 1_000L
        val onlineState = MutableStateFlow(true)
        val mp3File = createTaggedMp3WithArtwork("auto_throttle.mp3")
        val fakeRepo = RecordingLibraryRepository(
            songs = mutableListOf(
                downloadedSong(
                    videoId = "vk:auto_throttle",
                    localThumbPath = null,
                    localCoverPath = null,
                    filePath = mp3File.absolutePath,
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settings = SettingsRepository(context, scope)
        val monitor = object : NetworkMonitor {
            override val isOnline: StateFlow<Boolean> = onlineState
        }
        val policy = ConnectivityPolicy(monitor, settings)
        val client = InnertubeClient(policy)
        val tagger = AudioTagger(context, client)
        val manager = CoverRepairManager(
            context = context,
            libraryRepository = fakeRepo,
            innertubeClient = client,
            tagger = tagger,
            connectivityPolicy = policy,
            appScope = scope,
            localArtworkResolver = LocalAudioArtworkResolver(context),
            nowMs = { now },
            startupDelayMs = 120L,
            onlineDebounceMs = 40L,
            autoRepairCooldownMs = 5_000L,
        )

        // Immediately after construction, startup delay prevents eager repair.
        assertEquals(0, manager.repairedCount.value)
        assertTrue(fakeRepo.batchUpdateCalls.isEmpty())

        // After startupDelayMs + onlineDebounceMs, auto-repair runs once.
        // Duvarlar saati yerine koşul bekle: yüklü CI'da 300 ms yetmeyebilir.
        withTimeout(5_000L) {
            while (manager.repairedCount.value == 0) delay(20L)
        }
        assertEquals(1, manager.repairedCount.value)
        assertEquals(1, fakeRepo.batchUpdateCalls.size)

        // Simulate a new missing cover + rapid offline->online reconnect within cooldown.
        val mp3Two = createTaggedMp3WithArtwork("auto_throttle_2.mp3")
        fakeRepo.songs += downloadedSong(
            videoId = "vk:auto_throttle_2",
            localThumbPath = null,
            localCoverPath = null,
            filePath = mp3Two.absolutePath,
        )
        now += 1_000L // < autoRepairCooldownMs (5_000L)
        onlineState.value = false
        delay(60L)
        onlineState.value = true
        delay(120L)
        assertEquals(1, fakeRepo.batchUpdateCalls.size)

        // Once cooldown elapses, next online transition runs auto-repair.
        now += 5_000L
        onlineState.value = false
        delay(60L)
        onlineState.value = true
        withTimeout(5_000L) {
            while (manager.repairedCount.value < 2) delay(20L)
        }
        assertEquals(2, fakeRepo.batchUpdateCalls.size)
        assertEquals(2, manager.repairedCount.value)
    }

    private fun createCoverRepairManager(
        repo: LibraryRepository,
        isOnline: Boolean,
        localArtworkResolver: LocalAudioArtworkResolver = LocalAudioArtworkResolver(context),
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): CoverRepairManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settings = SettingsRepository(context, scope)
        val monitor = object : NetworkMonitor {
            override val isOnline: StateFlow<Boolean> = MutableStateFlow(isOnline)
        }
        val policy = ConnectivityPolicy(monitor, settings)
        val client = InnertubeClient(policy)
        val tagger = AudioTagger(context, client)
        return CoverRepairManager(
            context = context,
            libraryRepository = repo,
            innertubeClient = client,
            tagger = tagger,
            connectivityPolicy = policy,
            appScope = scope,
            localArtworkResolver = localArtworkResolver,
            nowMs = nowMs,
        )
    }

    private suspend fun createTaggedMp3WithArtwork(fileName: String): File {
        val file = tmp.newFile(fileName)
        // 4 consecutive MPEG-1 Layer 3 frames (sync 0xFF 0xFB, 128kbps 44.1kHz = 417 bytes each)
        val frameSize = 417
        val frames = ByteArray(frameSize * 4)
        for (i in 0 until 4) {
            val offset = i * frameSize
            frames[offset] = 0xFF.toByte()
            frames[offset + 1] = 0xFB.toByte()
            frames[offset + 2] = 0x90.toByte()
            frames[offset + 3] = 0x00.toByte()
        }
        file.writeBytes(frames)

        val jpegBytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val tagger = AudioTagger(context, InnertubeClient(null))
        tagger.tag(
            file = file,
            artist = "Test Artist",
            title = "Test Title",
            album = "Test Album",
            thumbnailUrl = null,
            artworkBytes = jpegBytes,
        )
        assertNotNull("Expected embedded artwork to be extractable from tagged MP3", tagger.extractEmbeddedArtwork(file))
        return file
    }

    private fun downloadedSong(
        videoId: String,
        localThumbPath: String?,
        localCoverPath: String?,
        filePath: String? = "/music/$videoId.mp3",
        thumbnail: String = "",
        hidden: Boolean = false,
    ) = SongEntity(
        videoId = videoId,
        title = "Title $videoId",
        artist = "Artist",
        durationSec = 180L,
        thumbnail = thumbnail,
        localThumbPath = localThumbPath,
        localCoverPath = localCoverPath,
        downloaded = true,
        filePath = filePath,
        hidden = hidden,
    )

    private data class CoverUpdateCall(
        val videoId: String,
        val localThumbPath: String?,
        val localCoverPath: String?,
        val thumbnailHigh: String?,
    )

    private class RecordingLibraryRepository(
        val songs: MutableList<SongEntity>,
    ) : LibraryRepository {
        val updateCalls = mutableListOf<CoverUpdateCall>()
        val batchUpdateCalls = mutableListOf<List<LocalCoverUpdate>>()

        override suspend fun downloadedSongsOnce(): List<SongEntity> = songs.toList()

        override suspend fun updateLocalCovers(
            videoId: String,
            localThumbPath: String?,
            localCoverPath: String?,
            thumbnailHigh: String?,
        ) {
            updateCalls += CoverUpdateCall(videoId, localThumbPath, localCoverPath, thumbnailHigh)
            val idx = songs.indexOfFirst { it.videoId == videoId }
            if (idx >= 0) {
                val cur = songs[idx]
                songs[idx] = cur.copy(
                    localThumbPath = localThumbPath ?: cur.localThumbPath,
                    localCoverPath = localCoverPath ?: cur.localCoverPath,
                    thumbnailHigh = thumbnailHigh ?: cur.thumbnailHigh,
                )
            }
        }

        override suspend fun updateLocalCoversBatch(updates: List<LocalCoverUpdate>) {
            batchUpdateCalls += updates
            for (u in updates) {
                updateLocalCovers(u.videoId, u.localThumbPath, u.localCoverPath, u.thumbnailHigh)
            }
        }

        override fun downloadedSongs(): Flow<List<SongEntity>> = emptyFlow()
        override fun likedSongs(): Flow<List<SongEntity>> = emptyFlow()
        override fun recentlyPlayed(limit: Int): Flow<List<SongEntity>> = emptyFlow()
        override fun playHistoryAll(): Flow<List<SongEntity>> = emptyFlow()
        override fun likedAll(): Flow<List<SongEntity>> = emptyFlow()
        override fun playHistoryWindow(limit: Int): Flow<List<SongEntity>> = emptyFlow()
        override fun playHistoryCount(): Flow<Int> = emptyFlow()
        override fun likedWindow(limit: Int): Flow<List<SongEntity>> = emptyFlow()
        override fun likedCount(): Flow<Int> = emptyFlow()
        override fun downloadedWindow(limit: Int): Flow<List<SongEntity>> = emptyFlow()
        override fun downloadedVisibleCount(): Flow<Int> = emptyFlow()
        override suspend fun removeFromHistory(videoId: String) {}
        override suspend fun clearHistory() {}
        override fun downloadedArtists(): Flow<List<String>> = emptyFlow()
        override fun downloadedSongsByArtist(artist: String): Flow<List<SongEntity>> = emptyFlow()
        override fun totalDownloadedBytes(): Flow<Long> = emptyFlow()
        override fun downloadedCount(): Flow<Int> = emptyFlow()
        override fun playlists(): Flow<List<PlaylistEntity>> = emptyFlow()
        override fun playlistSongs(playlistId: Long): Flow<List<SongEntity>> = emptyFlow()
        override fun playlistSongWindow(playlistId: Long, limit: Int): Flow<List<SongEntity>> = emptyFlow()
        override fun playlistSongCountFlow(playlistId: Long): Flow<Int> = emptyFlow()
        override fun playlistCoverSongTuples(): Flow<List<PlaylistCoverSongTuple>> = emptyFlow()
        override fun downloadedVideoIds(): Flow<List<String>> = emptyFlow()
        override fun likedVideoIds(): Flow<List<String>> = emptyFlow()
        override fun searchHistory(): Flow<List<SearchHistoryEntity>> = emptyFlow()
        override suspend fun songById(videoId: String): SongEntity? = songs.firstOrNull { it.videoId == videoId }
        override suspend fun getSongsByIds(videoIds: List<String>): List<SongEntity> = emptyList()
        override suspend fun recentlyDownloaded(limit: Int): List<SongEntity> = emptyList()
        override suspend fun reconcileDownloads(): Int = 0
        override suspend fun deleteDownloadedFiles(videoId: String): Boolean = false
        override suspend fun toggleLike(song: Song): Boolean = false
        override suspend fun setLiked(song: Song, liked: Boolean): Boolean = false
        override suspend fun recordPlay(song: Song, source: String?) {}
        override suspend fun addDownloaded(
            song: Song,
            filePath: String,
            sizeBytes: Long,
            localThumbPath: String?,
            localCoverPath: String?,
        ) {}
        override suspend fun removeDownload(videoId: String) {}
        override fun downloadedFilesIncludingHidden(): Flow<List<SongEntity>> = emptyFlow()
        override suspend fun setFileHidden(videoId: String, hidden: Boolean) {}
        override suspend fun createPlaylist(name: String): Long = 0L
        override suspend fun deletePlaylist(id: Long) {}
        override suspend fun renamePlaylist(id: Long, name: String) {}
        override suspend fun setPlaylistAutoDownload(id: Long, enabled: Boolean) {}
        override suspend fun updateCustomCover(playlistId: Long, path: String?) {}
        override suspend fun playlistById(id: Long): PlaylistEntity? = null
        override suspend fun addToPlaylist(playlistId: Long, song: Song) {}
        override suspend fun addToPlaylistBatch(playlistId: Long, songs: List<Song>) {}
        override suspend fun removeSongFromPlaylist(playlistId: Long, videoId: String) {}
        override suspend fun playlistCountOfSong(videoId: String, excludePlaylistId: Long): Int = 0
        override suspend fun addSearchHistory(query: String) {}
        override suspend fun deleteSearchHistory(query: String) {}
        override suspend fun clearSearchHistory() {}
    }
}
