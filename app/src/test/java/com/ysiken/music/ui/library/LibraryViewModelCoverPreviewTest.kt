package com.ysiken.music.ui.library

import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.database.PlaylistCoverSongTuple
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryViewModelCoverPreviewTest {

    @Test
    fun `playlistCoverPreviewFlow maps tuples on IO dispatcher and emits ImmutableList values`() = runBlocking {
        val mainThreadName = Thread.currentThread().name
        var mapperThreadName: String? = null

        val sourceFlow = flowOf(
            listOf(
                PlaylistCoverSongTuple(
                    playlistId = 10L,
                    videoId = "vk:1",
                    thumbnail = "https://example.invalid/remote1.jpg",
                    localThumbPath = "/nonexistent/m3b/local1.jpg",
                ),
                PlaylistCoverSongTuple(
                    playlistId = 10L,
                    videoId = "vk:2",
                    thumbnail = "https://example.invalid/remote2.jpg",
                    localThumbPath = null,
                ),
            ),
        )

        val instrumentedFlow = kotlinx.coroutines.flow.flow {
            sourceFlow.collect {
                mapperThreadName = Thread.currentThread().name
                emit(it)
            }
        }

        // Wait: flowOn only affects upstream of flowOn! Let's wrap playlistCoverPreviewFlow and check upstream thread:
        // In playlistCoverPreviewFlow, `.map { ... }` runs upstream of `.flowOn(Dispatchers.IO)`,
        // so both the upstream emission and `.map` execute on Dispatchers.IO rather than the collector thread.
        val result = playlistCoverPreviewFlow(instrumentedFlow).first()

        assertTrue(
            "Expected upstream/map to run off caller thread '$mainThreadName', was '$mapperThreadName'",
            mapperThreadName != null && mapperThreadName != mainThreadName,
        )
        assertFalse(mapperThreadName!!.startsWith("main", ignoreCase = true))

        val playlistModels = result[10L]
        assertTrue(playlistModels is ImmutableList<Any?>)
        assertEquals(
            listOf("/nonexistent/m3b/local1.jpg", "https://example.invalid/remote2.jpg"),
            playlistModels,
        )
    }
}
