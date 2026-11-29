package com.ysiken.music.data.repository

import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.SearchHistoryDao
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.downloader.AudioTagger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class DeleteDownloadCoverPathTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `deleting a download removes cover files and clears their persisted paths`() = runBlocking {
        val audio = tmp.newFile("song.m4a")
        val thumb = tmp.newFile("thumb.jpg")
        val cover = tmp.newFile("cover.jpg")
        var clearedVideoId: String? = null
        val song = SongEntity(
            videoId = "video",
            title = "title",
            artist = "artist",
            durationSec = 1L,
            thumbnail = "",
            localThumbPath = thumb.absolutePath,
            localCoverPath = cover.absolutePath,
            downloaded = true,
            filePath = audio.absolutePath,
        )
        val libraryDao = proxy<LibraryDao> { method, args ->
            when (method.name) {
                "songById" -> song
                "clearLocalCovers" -> {
                    clearedVideoId = args[0] as String?
                    Unit
                }
                else -> Unit
            }
        }
        val searchHistoryDao = proxy<SearchHistoryDao> { _, _ -> Unit }
        val repository = LibraryRepositoryImpl(
            libraryDao = libraryDao,
            searchHistoryDao = searchHistoryDao,
            audioTagger = AudioTagger(RuntimeEnvironment.getApplication(), InnertubeClient()),
        )

        assertTrue(repository.deleteDownloadedFiles("video"))
        assertFalse(audio.exists())
        assertFalse(thumb.exists())
        assertFalse(cover.exists())
        assertEquals("video", clearedVideoId)
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(
        crossinline handler: (java.lang.reflect.Method, Array<out Any?>) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args -> handler(method, args.orEmpty()) } as T
}
