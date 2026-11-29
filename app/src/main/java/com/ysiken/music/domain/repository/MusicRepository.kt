package com.ysiken.music.domain.repository

import com.ysiken.music.core.network.parser.NextParser
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.PlayerStream
import com.ysiken.music.domain.model.RadioMode
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import com.ysiken.music.domain.model.Song

interface MusicRepository {
    suspend fun search(query: String, params: String? = null): Result<SearchResult>
    suspend fun searchSuggestions(query: String): Result<List<String>>
    suspend fun searchFiltered(query: String, params: String): Result<Shelf?>
    suspend fun searchContinuation(continuation: String, params: String): Result<Shelf?>
    suspend fun resolveStream(videoId: String, wantVideo: Boolean = false, audioQuality: String? = null): Result<PlayerStream>
    /** Bu videonun GERÇEKTEN mevcut muxed klip çözünürlükleri (azalan; boşsa klip yok). */
    suspend fun videoQualities(videoId: String): List<Int>
    /** Şarkının YouTube dinlenme sayısı (player yanıtındaki viewCount); 0 = bilinmiyor. */
    suspend fun viewCount(videoId: String): Result<Long>
    suspend fun resolveSong(videoId: String): Song?
    suspend fun radio(videoId: String): List<Song>
    suspend fun radioPage(
        videoId: String,
        mode: RadioMode = RadioMode.STANDARD,
        continuation: String? = null,
    ): NextParser.QueuePage
    suspend fun artistRadio(artistBrowseId: String): NextParser.QueuePage
    suspend fun browse(browseId: String): Result<BrowseResult?>
}
