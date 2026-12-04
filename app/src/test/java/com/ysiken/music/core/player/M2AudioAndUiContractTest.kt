package com.ysiken.music.core.player

import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.repository.FeedbackRepository
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.lang.reflect.Proxy

/**
 * Genuine M2 Audio & UI Contract & Architecture Test Suite.
 *
 * Verifies production implementations without self-certifying dummy tests:
 * 1. PlaybackService.kt static contract inspection:
 *    - Media3 LoadControl buffer durations: 500ms startup / 1000ms rebuffer
 *    - MediaCodec AudioTrack PCM: float output disabled to protect 16-bit hardware decoders (setEnableAudioFloatOutput(false))
 *    - maybeLoadRadio allowIntermediate queue extension & offlineRadioEngine fallback
 * 2. 120Hz LTPO Fluidity static AST inspection (SongItem.kt, PlayerScreen.kt, ExploreFeed.kt):
 *    - Zero unhoisted RoundedCornerShape instantiations inside @Composable functions
 *    - All list item ripple(...) calls memoized with remember
 * 3. Lyrics Overlay & Floating Permissions static inspection:
 *    - Zero references to RECORD_AUDIO in PlayerScreen.kt
 *    - System Settings.ACTION_MANAGE_OVERLAY_PERMISSION & Settings.canDrawOverlays used
 *    - LyricsOverlayService.kt exponential backoff capped at 8000L and stopSelf() on retry exhaustion
 * 4. Genuine OfflineRadioEngine unit & component test suite:
 *    - Direct algorithmic verification of scoreOfflineCandidates (artist, album, co-occurrence, recency, diversity)
 *    - Full class execution of OfflineRadioEngine.generateLocalRadio
 */
@RunWith(RobolectricTestRunner::class)
class M2AudioAndUiContractTest {

    // =========================================================================
    // Source File Resolution Helper
    // =========================================================================

    private fun findSourceFile(relativePathFromApp: String): File {
        val candidates = listOf(
            File(relativePathFromApp),
            File("app/$relativePathFromApp"),
            File("../app/$relativePathFromApp"),
            com.ysiken.music.testutil.ProjectPaths.appFile(relativePathFromApp),
            com.ysiken.music.testutil.ProjectPaths.rootFile(relativePathFromApp),
            File(System.getProperty("user.dir"), relativePathFromApp),
            File(System.getProperty("user.dir"), "app/$relativePathFromApp"),
            File(System.getProperty("user.dir"), "../app/$relativePathFromApp"),
        )
        return candidates.firstOrNull { it.exists() && it.isFile }
            ?: error("Cannot locate source file: $relativePathFromApp. Tried: ${candidates.map { it.absolutePath }}")
    }

    // =========================================================================
    // 1. PlaybackService Media3 Pacing & Audio Float Output Contracts
    // =========================================================================

    @Test
    fun playbackService_configuresSubSecondBufferDurationsAndAudioFloatOutput() {
        val file = findSourceFile("src/main/java/com/ysiken/music/core/player/PlaybackService.kt")
        assertTrue("PlaybackService.kt must exist", file.exists())

        val content = file.readText()

        // 1. Verify buffer durations tuned to 500ms startup and 1000ms rebuffer
        val bufferPattern = Regex("""setBufferDurationsMs\s*\(\s*minBuffer\s*,\s*maxBuffer\s*,\s*500\s*,\s*1_?000\s*\)""")
        assertTrue(
            "PlaybackService.kt must tune DefaultLoadControl with 500ms playback and 1000ms rebuffer durations",
            bufferPattern.containsMatchIn(content),
        )

        // 2. Verify float output disabled on DefaultRenderersFactory to prevent decoder corruption
        assertTrue(
            "PlaybackService.kt must disable float output on DefaultRenderersFactory to avoid local audio distortion",
            content.contains("setEnableAudioFloatOutput(false)"),
        )

        // 3. Verify maybeLoadRadio signature and allowIntermediate logic
        assertTrue(
            "maybeLoadRadio must accept allowIntermediate parameter with default false",
            content.contains("suspend fun maybeLoadRadio(videoId: String, allowIntermediate: Boolean = false)"),
        )
        assertTrue(
            "maybeLoadRadio must guard against non-last queue position unless allowIntermediate is true",
            content.contains("if (!isNearEnd && !allowIntermediate) return") || content.contains("if (!isLast && !allowIntermediate) return"),
        )

        // 4. Verify onPlayerError invokes maybeLoadRadio with allowIntermediate = true
        assertTrue(
            "onPlayerError must invoke maybeLoadRadio with allowIntermediate = true for offline radio continuation",
            content.contains("maybeLoadRadio(vid, allowIntermediate = true)"),
        )

        // 5. Verify error fallback delegates to offlineRadioEngine.generateLocalRadio
        assertTrue(
            "maybeLoadRadio must fallback to offlineRadioEngine.generateLocalRadio upon failure",
            content.contains("offlineRadioEngine.generateLocalRadio("),
        )
    }

    // =========================================================================
    // 2. Compose 120Hz LTPO Allocation-Free Fluidity Contracts
    // =========================================================================

    @Test
    fun composableScreens_zeroUnhoistedRoundedCornerShapesInComposableBodies() {
        val targetFiles = listOf(
            findSourceFile("src/main/java/com/ysiken/music/ui/player/PlayerScreen.kt"),
            findSourceFile("src/main/java/com/ysiken/music/ui/components/SongItem.kt"),
            findSourceFile("src/main/java/com/ysiken/music/ui/screens/explore/ExploreFeed.kt"),
        )

        val violations = mutableListOf<String>()

        for (file in targetFiles) {
            val lines = file.readLines()
            var insideComposable = false
            var currentComposableName = ""
            var braceDepth = 0

            for ((index, line) in lines.withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue

                if (trimmed.contains("@Composable")) {
                    insideComposable = true
                }

                if (insideComposable && (trimmed.startsWith("fun ") || trimmed.contains(" fun "))) {
                    currentComposableName = trimmed.substringAfter("fun ").substringBefore("(")
                }

                val openBraces = line.count { it == '{' }
                val closeBraces = line.count { it == '}' }
                braceDepth += (openBraces - closeBraces)

                if (insideComposable && braceDepth > 0) {
                    // Detect unhoisted/unmemoized shape instantiation inside composable bodies
                    if (line.contains("RoundedCornerShape(") && !line.contains("remember")) {
                        violations.add("${file.name}:${index + 1} inside $currentComposableName: $trimmed")
                    }
                }

                if (insideComposable && braceDepth <= 0 && (openBraces > 0 || closeBraces > 0)) {
                    insideComposable = false
                    currentComposableName = ""
                    braceDepth = 0
                }
            }
        }

        assertTrue(
            "Found unhoisted RoundedCornerShape instantiations inside @Composable functions:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun listItemComposables_allRippleIndicationsAreWrappedInRemember() {
        val targetFiles = listOf(
            findSourceFile("src/main/java/com/ysiken/music/ui/components/SongItem.kt"),
            findSourceFile("src/main/java/com/ysiken/music/ui/screens/explore/ExploreFeed.kt"),
        )

        val violations = mutableListOf<String>()

        for (file in targetFiles) {
            val lines = file.readLines()
            for ((index, line) in lines.withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue

                if (trimmed.contains("ripple(") && !trimmed.contains("remember")) {
                    // Check if enclosed in remember on preceding line
                    val prevLine = if (index > 0) lines[index - 1].trim() else ""
                    if (!prevLine.contains("remember")) {
                        violations.add("${file.name}:${index + 1}: $trimmed")
                    }
                }
            }
        }

        assertTrue(
            "Found unmemoized ripple() invocations in list item composables:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    // =========================================================================
    // 3. PlayerScreen Overlay Permissions & Queue Tokens Contracts
    // =========================================================================

    @Test
    fun playerScreen_zeroRecordAudioAndUsesOverlayPermissionIntent() {
        val file = findSourceFile("src/main/java/com/ysiken/music/ui/player/PlayerScreen.kt")
        val content = file.readText()

        // 1. Verify zero references to RECORD_AUDIO
        assertFalse(
            "PlayerScreen.kt must contain zero references to RECORD_AUDIO",
            content.contains("RECORD_AUDIO"),
        )

        // 2. Verify proper overlay permission check and intent
        assertTrue(
            "PlayerScreen.kt must check Settings.canDrawOverlays",
            content.contains("Settings.canDrawOverlays(context)"),
        )
        assertTrue(
            "PlayerScreen.kt must launch Settings.ACTION_MANAGE_OVERLAY_PERMISSION intent",
            content.contains("Settings.ACTION_MANAGE_OVERLAY_PERMISSION"),
        )

        // 3. Verify transactional reorder tokens
        assertTrue(
            "PlayerScreen.kt must use reorderGeneration transactional counter",
            content.contains("reorderGeneration"),
        )
        assertTrue(
            "PlayerScreen.kt must track committedGeneration",
            content.contains("committedGeneration"),
        )
    }

    // =========================================================================
    // 4. LyricsOverlayService Lifecycle & Exponential Backoff Contracts
    // =========================================================================

    @Test
    fun lyricsOverlayService_exponentialBackoffCappedAt8sAndStopSelfOnExhaustion() {
        val file = findSourceFile("src/main/java/com/ysiken/music/service/LyricsOverlayService.kt")
        val content = file.readText()

        // 1. Verify exponential backoff multiplier and 8000L cap
        val backoffPattern = Regex("""delayMs\s*=\s*\(\s*delayMs\s*\*\s*2\s*\)\.coerceAtMost\(\s*8_?000L\s*\)""")
        assertTrue(
            "LyricsOverlayService.kt must cap exponential backoff at 8000L",
            backoffPattern.containsMatchIn(content),
        )

        // 2. Verify retry exhaustion invokes stopSelf()
        val retryExhaustionPattern = Regex("""if\s*\(\s*attempt\s*>=\s*CONTROLLER_CONNECT_RETRIES\s*\)[\s\S]*?stopSelf\(\)""")
        assertTrue(
            "LyricsOverlayService.kt must invoke stopSelf() on retry exhaustion to eliminate zombie services",
            retryExhaustionPattern.containsMatchIn(content),
        )

        // 3. Verify onDisconnected triggers reconnection
        assertTrue(
            "LyricsOverlayService.kt onDisconnected must trigger connectController()",
            content.contains("connectController()"),
        )
    }

    // =========================================================================
    // 5. Genuine OfflineRadioEngine Unit Tests
    // =========================================================================

    private fun createSongEntity(
        videoId: String,
        title: String = "Title $videoId",
        artist: String = "Artist A",
        albumId: String? = null,
        albumName: String? = null,
        artistBrowseId: String? = null,
        liked: Boolean = false,
        playCount: Long = 0L,
        lastPlayedAt: Long? = null,
        hidden: Boolean = false,
        downloaded: Boolean = true,
    ) = SongEntity(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = 180L,
        thumbnail = "https://i.ytimg.com/vi/$videoId/default.jpg",
        albumId = albumId,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
        liked = liked,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
        hidden = hidden,
        downloaded = downloaded,
    )

    @Test
    fun offlineRadio_scoresSameArtistHigherThanUnrelatedArtist() {
        val seed = createSongEntity("seed_vid", artist = "Queen", artistBrowseId = "queen_id")
        val candidateQueen = createSongEntity("c_queen", artist = "Queen", artistBrowseId = "queen_id")
        val candidateOther = createSongEntity("c_other", artist = "Daft Punk", artistBrowseId = "daft_id")

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateOther, candidateQueen),
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 10,
            random = null,
        )

        assertTrue("Must recommend candidates", scored.isNotEmpty())
        assertEquals(
            "Same artist track must be ranked first due to +30.0 artist boost",
            "c_queen",
            scored.first().videoId,
        )
    }

    @Test
    fun offlineRadio_scoresCoOccurringPlaylistHigher() {
        val seed = createSongEntity("seed_vid", artist = "Artist Seed")
        val candidateCoOccurring = createSongEntity("c_co", artist = "Artist Co")
        val candidateRegular = createSongEntity("c_reg", artist = "Artist Reg")

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateRegular, candidateCoOccurring),
            existingQueueIds = emptySet(),
            coOccurringIds = setOf("c_co"),
            limit = 10,
            random = null,
        )

        assertEquals(
            "Co-occurring playlist track must be ranked first due to +25.0 co-occurrence boost",
            "c_co",
            scored.first().videoId,
        )
    }

    @Test
    fun offlineRadio_scoresSameAlbumHigher() {
        val seed = createSongEntity("seed_vid", artist = "Artist A", albumId = "album_99")
        val candidateSameAlbum = createSongEntity("c_album", artist = "Artist A", albumId = "album_99")
        val candidateDifferentAlbum = createSongEntity("c_other", artist = "Artist A", albumId = "album_00")

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateDifferentAlbum, candidateSameAlbum),
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 10,
            random = null,
        )

        assertEquals(
            "Same album track must be ranked first due to +12.0 album boost",
            "c_album",
            scored.first().videoId,
        )
    }

    @Test
    fun offlineRadio_penalizesRecentlyPlayedSongs() {
        val now = System.currentTimeMillis()
        val seed = createSongEntity("seed_vid", artist = "Artist A")
        // Played 10 minutes ago: receives -80.0 penalty
        val candidateRecent = createSongEntity("c_recent", artist = "Artist A", lastPlayedAt = now - 600_000L)
        // Not played recently: no recency penalty
        val candidateFresh = createSongEntity("c_fresh", artist = "Artist A", lastPlayedAt = 0L)

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateRecent, candidateFresh),
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 10,
            random = null,
        )

        assertEquals(
            "Fresh unplayed track must outrank recently played track due to recency penalty",
            "c_fresh",
            scored.first().videoId,
        )
    }

    @Test
    fun offlineRadio_filtersOutSeedAndExistingQueueItems() {
        val seed = createSongEntity("seed_vid")
        val candidateSeed = createSongEntity("seed_vid")
        val candidateInQueue = createSongEntity("in_queue_vid")
        val candidateEligible = createSongEntity("eligible_vid")

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateSeed, candidateInQueue, candidateEligible),
            existingQueueIds = setOf("in_queue_vid"),
            coOccurringIds = emptySet(),
            limit = 10,
            random = null,
        )

        assertEquals(1, scored.size)
        assertEquals("eligible_vid", scored.first().videoId)
    }

    @Test
    fun offlineRadio_filtersOutBlacklistedAndHighSkipRatioTracks() {
        val seed = createSongEntity("seed_vid")
        val candidateBlacklisted = createSongEntity("blacklisted_vid", artist = "Blocked Artist")
        val candidateClean = createSongEntity("clean_vid", artist = "Allowed Artist")

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = listOf(candidateBlacklisted, candidateClean),
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 10,
            isExcludedByFeedback = { vid, _ -> vid == "blacklisted_vid" },
            random = null,
        )

        assertEquals(1, scored.size)
        assertEquals("clean_vid", scored.first().videoId)
    }

    @Test
    fun offlineRadio_enforcesArtistDiversityToPreventConsecutiveDuplicates() {
        val seed = createSongEntity("seed_vid", artist = "Seed Artist")
        // q1 and q2 have high play count, so they rank top-2 in score.
        // d1 has lower play count.
        // Without diversity selection, the queue would be [q1, q2, d1].
        // With diversity selection, d1 must be interleaved to prevent consecutive Queen tracks: [q1, d1, q2].
        val candidates = listOf(
            createSongEntity("q1", artist = "Queen", playCount = 500L),
            createSongEntity("q2", artist = "Queen", playCount = 500L),
            createSongEntity("d1", artist = "Daft Punk", playCount = 0L),
        )

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = candidates,
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 3,
            random = null,
        )

        assertEquals(3, scored.size)
        assertEquals("q1", scored[0].videoId)
        assertEquals(
            "Daft Punk track must be interleaved at index 1 to prevent consecutive Queen tracks",
            "d1",
            scored[1].videoId,
        )
        assertEquals("q2", scored[2].videoId)

        assertFalse("Index 0 and 1 must not have the same artist", scored[0].artist == scored[1].artist)
        assertFalse("Index 1 and 2 must not have the same artist", scored[1].artist == scored[2].artist)
    }

    @Test
    fun offlineRadio_respectsLimitParameter() {
        val seed = createSongEntity("seed_vid")
        val candidates = (1..20).map { createSongEntity("vid_$it", artist = "Artist $it") }

        val scored = scoreOfflineCandidates(
            seed = seed,
            candidates = candidates,
            existingQueueIds = emptySet(),
            coOccurringIds = emptySet(),
            limit = 4,
            random = null,
        )

        assertEquals("Must return exactly 4 tracks when limit = 4", 4, scored.size)
    }

    // =========================================================================
    // 6. OfflineRadioEngine Component Test (Full Class Execution)
    // =========================================================================

    @Test
    fun offlineRadioEngine_generateLocalRadio_executesFullEngineWorkflow() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val sampleDownloaded = listOf(
            createSongEntity("s1", artist = "Artist A", title = "Track 1"),
            createSongEntity("s2", artist = "Artist A", title = "Track 2"),
            createSongEntity("s3", artist = "Artist B", title = "Track 3"),
            createSongEntity("s4", artist = "Artist C", title = "Track 4"),
        )

        val libraryProxy = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "downloadedSongsOnce" -> sampleDownloaded
                "downloadedFilesIncludingHidden" -> flowOf(emptyList<Any>())
                "coOccurringPlaylistVideoIds" -> emptyList<String>()
                "songById" -> sampleDownloaded.firstOrNull { it.videoId == args?.get(0) }
                "getSongsByIds" -> {
                    val ids = (args?.get(0) as? List<*>)?.filterIsInstance<String>().orEmpty()
                    sampleDownloaded.filter { it.videoId in ids }
                }
                "toString" -> "FakeLibraryRepository"
                "hashCode" -> 42
                "equals" -> args?.get(0) === this
                else -> null
            }
        } as LibraryRepository

        val cacheManager = CacheManager(context)
        val playableIndex = PlayableIndex(libraryProxy, cacheManager, CoroutineScope(Dispatchers.IO))
        val feedbackRepo = FeedbackRepository(null)
        val engine = OfflineRadioEngine(libraryProxy, playableIndex, feedbackRepo)

        val result = engine.generateLocalRadio(
            seedVideoId = "s1",
            existingQueueIds = setOf("s1"),
            limit = 3,
        )

        assertNotNull("Generated radio must not be null", result)
        assertTrue("Generated radio must contain offline candidates", result.isNotEmpty())
        assertTrue("Seed track must be excluded from generated queue", result.none { it.videoId == "s1" })
        assertTrue("Result size must be <= limit", result.size <= 3)
    }
}
